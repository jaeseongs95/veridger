// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A client over a temporary home whose time is a {@link FakeTicker} and whose resident programs are fakes: the starter of the
 * launcher records the command and makes a program that gets ready (writes its address file) when the clock says, never gets
 * ready, or ends; the processes are pids that live until they are ended. The program answers at a loopback server of the test
 * (the real protocol of {@link ResidentClient}): its answer is exit 0 with the input of the call as its standard output. No
 * process is started and nothing sleeps, so every wait of the launcher and of the budget of a host call is decided on the
 * clock of the test alone.
 */
final class TimingRig implements AutoCloseable {

    static final String SECRET = ClientSetup.SECRET;
    /** When a program of {@link #endsWhileStarting} ends after its start, in milliseconds, and its exit code. */
    private static final long END_MILLIS = 300;
    private static final int END_EXIT = 1;

    /** What a started program does. */
    interface Behaviour {
        ResidentLauncher.StartedResident start(TimingRig rig, long pid) throws IOException;
    }

    /** The processes of the rig: a pid lives from its start until it is ended. */
    static final class Processes implements ResidentLauncher.ProcessControl {

        private final Set<Long> live = ConcurrentHashMap.newKeySet();
        private final List<Long> destroyed = new CopyOnWriteArrayList<>();
        private final Set<Long> immortal = ConcurrentHashMap.newKeySet();
        private final Map<Long, AtomicInteger> deadForLooks = new ConcurrentHashMap<>();

        void live(long pid) {
            live.add(pid);
        }

        /** A pid that ending does not end. */
        void immortal(long pid) {
            live.add(pid);
            immortal.add(pid);
        }

        /** A pid that looks dead to the first two looks at it and lives from the third one on. */
        void liveFromTheThirdLook(long pid) {
            live.add(pid);
            deadForLooks.put(pid, new AtomicInteger(2));
        }

        void end(long pid) {
            live.remove(pid);
        }

        List<Long> destroyed() {
            return List.copyOf(destroyed);
        }

        @Override
        public boolean isLive(ResidentAddress address) {
            AtomicInteger dead = deadForLooks.get(address.pid());
            if (dead != null && dead.getAndDecrement() > 0) {
                return false;
            }
            return live.contains(address.pid());
        }

        @Override
        public void destroy(ResidentAddress address) {
            destroyed.add(address.pid());
            if (!immortal.contains(address.pid())) {
                live.remove(address.pid());
            }
        }
    }

    final FakeTicker ticker = new FakeTicker();
    final AgentProgram agentProgram;
    final StateFolder state;
    final ResidentJar jar;
    final AddressFile addressFile;
    final OwnerOnlyFiles files;
    final Processes processes = new Processes();
    final ResidentFinder finder;
    final ResidentClient client;
    final ResidentLauncher launcher;
    /** The commands that the launcher started programs with, in order. */
    final List<List<String>> starts = new CopyOnWriteArrayList<>();
    /** The calls that the program answered. */
    final AtomicInteger answered = new AtomicInteger();

    private final AtomicLong pids = new AtomicLong(900_000L);
    private final HttpServer program;
    private final ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
    /** The exit code of the answers of the program. */
    volatile int exit;
    private volatile Behaviour behaviour = readyAfter(0);

    TimingRig(Path dir) throws IOException {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        agentProgram = AgentProgram.of(setup.environment());
        state = setup.state();
        jar = setup.jar();
        addressFile = setup.addressFile();
        files = setup.files();
        finder = new ResidentFinder(addressFile, processes, false);
        client = new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS, finder);
        launcher = new ResidentLauncher(state, setup.environment(), jar, finder, client, new ResidentEnd(processes, ResidentLauncher.GONE_WAIT_MILLIS, ticker), addressFile, ticker, command -> {
                    starts.add(List.copyOf(command));
                    long pid = pids.incrementAndGet();
                    return behaviour.start(this, pid);
                });
        Wire wire = new Wire();
        program = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        program.createContext("/call", exchange -> {
            try (exchange) {
                HookCall call = wire.decodeCall(exchange.getRequestBody());
                byte[] body = wire.encode(new HookAnswer(exit, call.stdin(), new byte[0]));
                // counted before the answer leaves, so that a caller that has the answer sees the count
                answered.incrementAndGet();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        program.setExecutor(handlers);
        program.start();
    }

    /** The host call client, with the budget of a host call on the clock of the rig. */
    HookClient hook() {
        return new HookClient(jar, finder, client, launcher, HookClient.CALL_BUDGET_MILLIS, ticker);
    }

    /** What the programs that are started from now on do. */
    void programs(Behaviour next) {
        behaviour = next;
    }

    /** A program that gets ready {@code millis} after its start and then runs. */
    static Behaviour readyAfter(long millis) {
        return (rig, pid) -> {
            rig.processes.live(pid);
            rig.ticker.at(millis, () -> rig.publish(pid));
            return rig.handle(pid, 0);
        };
    }

    /** A program that runs and never gets ready. */
    static Behaviour neverReady() {
        return (rig, pid) -> {
            rig.processes.live(pid);
            return rig.handle(pid, 0);
        };
    }

    /** A program that ends 300 ms after its start with the exit code 1, before it is ready (a file that is no program). */
    static Behaviour endsWhileStarting() {
        return (rig, pid) -> {
            rig.processes.live(pid);
            rig.ticker.at(END_MILLIS, () -> rig.processes.end(pid));
            return rig.handle(pid, END_EXIT);
        };
    }

    /** Makes a program with this pid live and ready at the loopback server of the rig, written into the address file. */
    void publish(long pid) {
        processes.live(pid);
        write(new ResidentAddress(program.getAddress().getPort(), pid, 1L, jar.build(), SECRET));
    }

    /** Writes this address file. */
    ResidentAddress write(ResidentAddress address) {
        try {
            addressFile.write(address, files);
            return address;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** A fresh pid that no program of the rig has. */
    long newPid() {
        return pids.incrementAndGet();
    }

    /** The handle of the started program with this pid: alive while the pid lives, then ended with {@code exit}. */
    ResidentLauncher.StartedResident handle(long pid, int exit) {
        return new ResidentLauncher.StartedResident() {
            @Override
            public boolean isAlive() {
                return processes.live.contains(pid);
            }

            @Override
            public int exitValue() {
                return exit;
            }

            @Override
            public void close() {
                // a fake holds no handle
            }
        };
    }

    @Override
    public void close() {
        program.stop(0);
        handlers.shutdownNow();
    }

    /** A loopback server that answers every request with 401: a program that does not take the requests of this client. */
    static final class RefusingProgram implements AutoCloseable {

        private final HttpServer server;
        private final AtomicInteger requests = new AtomicInteger();

        RefusingProgram() throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    requests.incrementAndGet();
                    exchange.getRequestBody().readAllBytes();
                    exchange.sendResponseHeaders(401, -1);
                }
            });
            server.start();
        }

        int port() {
            return server.getAddress().getPort();
        }

        int requests() {
            return requests.get();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
