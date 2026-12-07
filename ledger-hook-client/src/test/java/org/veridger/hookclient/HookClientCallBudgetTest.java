// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/**
 * The budget of a whole host call: the wait for a start, the wait for the answer and the waits of the retry end together within
 * {@link HookClient#CALL_BUDGET_MILLIS}, below the 10 s that the hosts allow a hook.
 */
class HookClientCallBudgetTest {

    private static final String SECRET = ResidentAddress.newSecret();
    private static final HookCall CALL = new HookCall(List.of("codex"), "{}".getBytes(StandardCharsets.UTF_8));

    /** The parts of a client over a temporary home whose resident program file is the class given. */
    private record Parts(Path home, ClientEnvironment environment, StateFolder state, ResidentJar jar, ResidentProcess processes, AddressFile addressFile,
            ResidentFinder finder, ResidentClient client, ResidentLauncher launcher, OwnerOnlyFiles files) {

        static Parts in(Path dir, Class<?> program) throws IOException {
            Path home = Files.createDirectories(dir.resolve("home"));
            Path tmp = Files.createDirectories(dir.resolve("tmp"));
            Path keyDir = Files.createDirectories(dir.resolve("keys"));
            Path clientJar = ResidentLauncherLifecycleTest.createStubJar(dir, program);
            ClientEnvironment environment = new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                    keyDir.toString(), Path.of(ProcessHandle.current().info().command().orElseThrow()), tmp, clientJar);
            StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
            ResidentJar jar = ResidentJar.besideClient(clientJar);
            ResidentProcess processes = new ResidentProcess();
            AddressFile addressFile = new AddressFile(state.addressFile());
            ResidentFinder finder = new ResidentFinder(addressFile, processes);
            ResidentClient client = new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS);
            ResidentLauncher launcher = new ResidentLauncher(state, environment, jar, finder, client, processes, addressFile);
            OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
            files.createDirectories(state.directory());
            return new Parts(home, environment, state, jar, processes, addressFile, finder, client, launcher, files);
        }

        HookClient hook(long budgetMillis) {
            return new HookClient(jar, finder, client, launcher, processes, budgetMillis);
        }
    }

    /** The input of the host calls: not blank, so the call needs the program (a blank one is answered without it). */
    private static final byte[] CALL_INPUT = "{}".getBytes(StandardCharsets.UTF_8);

    private static Process sleeper() throws IOException {
        return new ProcessBuilder(Path.of(ProcessHandle.current().info().command().orElseThrow()).toString(), "-XX:+UseSerialGC",
                "-Xmx64m", "-cp", System.getProperty("java.class.path"), ResidentLauncherLifecycleTest.SleepingTarget.class.getName(),
                "60000").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static int unusedLoopbackPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    /** An address file of this build that names a live process (the sleeper) at a port where nothing listens. */
    private static void aProgramThatTakesNoCall(Parts parts, Process sleeper) throws IOException {
        long start = sleeper.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
        parts.addressFile().write(new ResidentAddress(unusedLoopbackPort(), sleeper.pid(), start, parts.jar().build(), SECRET),
                parts.files());
    }

    @Test
    @DisplayName("RHS-18 the budget of a host call counts the start of the JVM of the client: a client whose process started 8.7 s before its first line has 0.3 s left, and a call that finds a program that takes no call ends at 0.3 s on the clock of the test with the message of a call out of time, ending and starting nothing")
    void theStartOfTheProcessIsPartOfTheBudget(@TempDir Path dir) throws Exception {
        try (TimingRig rig = new TimingRig(dir); TimingRig.RefusingProgram refusing = new TimingRig.RefusingProgram()) {
            long brokenPid = rig.newPid();
            rig.processes.live(brokenPid);
            rig.write(new ResidentAddress(refusing.port(), brokenPid, 1L, rig.jar.build(), SECRET));
            ByteArrayOutputStream err = new ByteArrayOutputStream();

            int exit = new ClientCommand(rig.hook(), ClientCommand.MAX_STDIN_BYTES,
                    () -> rig.ticker.nanoTime() - TimeUnit.MILLISECONDS.toNanos(8_700)).run(new String[] {"codex"},
                    new ByteArrayInputStream(CALL_INPUT), new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));

            assertThat(exit).isEqualTo(2);
            assertThat(err.toString(StandardCharsets.UTF_8)).contains("the hook call ran out of its time (9 s");
            assertThat(rig.ticker.elapsedMillis()).as("only what was left of the budget after the start of the process").isEqualTo(300);
            assertThat(rig.processes.destroyed()).isEmpty();
            assertThat(rig.starts).isEmpty();
        }
    }

    @Test
    @DisplayName("RHS-22 the start of the process is read off the wall clock and counted from 0 (a start after now is a step of the clock) to 5 s (so that a step of the clock cannot spend the budget alone); a platform that does not tell it counts from now; this JVM counts the time since its start")
    void theStartOfTheProcessIsBoundedAndKnown() {
        long now = Instant.parse("2026-12-06T10:00:00Z").toEpochMilli();
        long nowNanos = 1_000_000_000_000L;
        assertThat(ClientCommand.startedNanos(now - 700, now, nowNanos)).isEqualTo(nowNanos - 700_000_000L);
        assertThat(ClientCommand.startedNanos(now + 3_000, now, nowNanos)).isEqualTo(nowNanos);
        assertThat(ClientCommand.startedNanos(now - 60_000, now, nowNanos)).isEqualTo(nowNanos - 5_000_000_000L);
        assertThat(ClientCommand.startedNanos(now, now, nowNanos)).as("an unknown start is now").isEqualTo(nowNanos);

        // this JVM: the start is read between two looks at the clock, so the bounds hold whatever the machine does meanwhile
        long upMillis = ProcessHandle.current().info().startInstant().map(start -> Duration.between(start, Instant.now()).toMillis())
                .orElseThrow();
        long before = System.nanoTime();
        long started = ClientCommand.processStarted();
        long after = System.nanoTime();
        assertThat(started).as("never more than 5 s before now").isGreaterThanOrEqualTo(before - TimeUnit.MILLISECONDS.toNanos(
                ClientCommand.BEFORE_MAIN_CAP_MILLIS));
        assertThat(started).as("at least the time since the start of this JVM, up to 5 s, before now").isLessThanOrEqualTo(after
                - TimeUnit.MILLISECONDS.toNanos(Math.min(upMillis, ClientCommand.BEFORE_MAIN_CAP_MILLIS)));
    }

    @Test
    @DisplayName("RHS-10 when the budget is spent while the program that took no call is still alive, the call fails with the message of a call out of time and the program is not ended for want of time")
    void aProgramIsNotEndedForWantOfTime(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir, HookClientStartDeadlineTest.LateResidentStub.class);
        Process sleeper = sleeper();
        try {
            aProgramThatTakesNoCall(parts, sleeper);
            HookClient hook = parts.hook(1_500);

            assertThatThrownBy(() -> hook.call(CALL)).isInstanceOf(ResidentException.class)
                    .hasMessage("the hook call ran out of its time (1 s, below the 10 s that the hosts allow a hook); try the call "
                            + "again in a few seconds (the log of the resident hook program is " + parts.state().logFile() + ")");
            // a forced end is asynchronous on Windows (the process can still look alive just after it, and on a loaded PC
            // for more than a second), so the program is given the 5 s that the other tests allow an end: one that was
            // ended is gone by then, one that was not sleeps on
            assertThat(sleeper.waitFor(5, TimeUnit.SECONDS)).as("the program was not ended").isFalse();
        } finally {
            sleeper.destroyForcibly();
        }
    }

    @Test
    @DisplayName("RES-03 when the wait for a program that took no call is cut by the budget, the call fails as out of time and the program is not ended for want of time, even with half a millisecond of the budget left after the wait")
    void aWaitCutByTheBudgetEndsNothing(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir, HookClientStartDeadlineTest.LateResidentStub.class);
        Process sleeper = sleeper();
        try {
            aProgramThatTakesNoCall(parts, sleeper);
            HookClient hook = parts.hook(1_500);

            assertThatThrownBy(() -> hook.call(CALL, DeadlineTest.stopsHalfAMilliShort(300)))
                    .isInstanceOf(ResidentException.class)
                    .hasMessage("the hook call ran out of its time (1 s, below the 10 s that the hosts allow a hook); try the call "
                            + "again in a few seconds (the log of the resident hook program is " + parts.state().logFile() + ")");
            // a forced end is asynchronous on Windows (the process can still look alive just after it, and on a loaded PC
            // for more than a second), so the program is given the 5 s that the other tests allow an end: one that was
            // ended is gone by then, one that was not sleeps on
            assertThat(sleeper.waitFor(5, TimeUnit.SECONDS)).as("the program was not ended").isFalse();
            assertThat(parts.state().logFile()).as("no program was started in its place").doesNotExist();
        } finally {
            sleeper.destroyForcibly();
        }
    }

    @Test
    @DisplayName("RHS-11 a call whose budget is spent before it finds a program starts none and asks nothing: the message of a call out of time")
    void aSpentBudgetStartsNothing(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir, HookClientStartDeadlineTest.LateResidentStub.class);

        assertThatThrownBy(() -> parts.hook(HookClient.CALL_BUDGET_MILLIS).call(CALL, Deadline.after(0)))
                .isInstanceOf(ResidentException.class).hasMessageStartingWith("the hook call ran out of its time (9 s, below");
        assertThat(parts.state().logFile()).as("no program was started").doesNotExist();
    }

    @Test
    @DisplayName("RHS-12 the request to the program waits for its answer only as long as the budget lasts, and a spent budget makes no request at all: with no answer timeout of its own, a client whose budget has 500 ms left gives up with the message of a late answer (only the budget can end that wait; the bound of 60 s only keeps a wait without end from hanging the build)")
    void theAnswerIsWaitedForWithinTheBudget() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        HttpServer slow = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        slow.createContext("/call", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                // it never answers: the request waits until the test ends
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
        slow.setExecutor(handlers);
        slow.start();
        try {
            ResidentAddress address = new ResidentAddress(slow.getAddress().getPort(), ProcessHandle.current().pid(), 0L, "b",
                    SECRET);
            ResidentClient client = new ResidentClient(new Wire(), Integer.MAX_VALUE);

            assertThatThrownBy(() -> client.call(address, CALL, Deadline.after(0))).isInstanceOf(ResidentException.class)
                    .hasMessage("the hook call ran out of its time before the resident hook program was asked");
            assertThat(requests.get()).as("no request was made").isZero();

            // a budget with 500 ms left on a clock that stands still: the wait is the budget, whatever time passes meanwhile
            Deadline halfASecond = Deadline.from(0L, 500, () -> 0L);
            assertTimeoutPreemptively(Duration.ofSeconds(60), () -> assertThatThrownBy(() -> client.call(address, CALL, halfASecond))
                    .isInstanceOf(ResidentException.class).hasMessage("the resident hook program did not answer in time"));
            assertThat(requests.get()).as("the request was made").isEqualTo(1);
        } finally {
            release.countDown();
            slow.stop(0);
            handlers.shutdownNow();
        }
    }

    @Test
    @DisplayName("RHS-13 the replacement of a program of another build that does not end stops when the deadline of the start does: a message that names its pid and what to do, also when the deadline is spent before the replacement begins")
    void theReplacementOfAnotherBuildEndsWithTheDeadline(@TempDir Path dir) throws Exception {
        try (TimingRig rig = new TimingRig(dir); TimingRig.RefusingProgram refusing = new TimingRig.RefusingProgram()) {
            // an old program that never ends, whatever is done to it, and takes no request
            long oldPid = rig.newPid();
            rig.processes.immortal(oldPid);
            ResidentAddress old = rig.write(new ResidentAddress(refusing.port(), oldPid, 1L, "another-build", SECRET));
            String expected = "the resident hook program of another build (pid " + old.pid() + ") did not end in time; try the "
                    + "call again in a few seconds (the log of the resident hook program is " + rig.state.logFile() + ")";

            assertThatThrownBy(() -> rig.launcher.ensureRunning(400)).isInstanceOf(ResidentException.class).hasMessage(expected);
            assertThat(rig.ticker.elapsedMillis()).as("the deadline of the start, not the 2 x 5 s of a replacement without one")
                    .isEqualTo(400);
            assertThat(refusing.requests()).as("it was asked to stop").isEqualTo(1);
            assertThat(rig.processes.destroyed()).as("then ended by force, twice").containsExactly(oldPid, oldPid);
            assertThatThrownBy(() -> rig.launcher.ensureRunning(0)).isInstanceOf(ResidentException.class).hasMessage(expected);
            assertThat(rig.ticker.elapsedMillis()).isEqualTo(400);
            assertThat(rig.starts).as("no program was started beside it").isEmpty();
        }
    }

    @Test
    @DisplayName("RHS-14 a host call that finds no program starts one and is answered within its budget: the exit code and the streams of the answer are the program's (exit 3 here), whatever the words of the call")
    void aCallThatStartsTheProgramIsAnswered(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir, ServingStub.class);
        Wire wire = new Wire();
        HttpServer program = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        program.createContext("/call", exchange -> {
            try (exchange) {
                HookCall call = wire.decodeCall(exchange.getRequestBody());
                byte[] body = wire.encode(new HookAnswer(3, ("words " + call.arguments()).getBytes(StandardCharsets.UTF_8),
                        "refused\n".getBytes(StandardCharsets.UTF_8)));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        program.start();
        try {
            Files.writeString(parts.state().directory().resolve("stub-port"), Integer.toString(program.getAddress().getPort()));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();

            int exit = new ClientCommand(parts.hook(HookClient.CALL_BUDGET_MILLIS)).run(new String[] {"claude", "extra"},
                    new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)), new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));

            assertThat(exit).isEqualTo(3);
            assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("words [claude, extra]");
            assertThat(err.toString(StandardCharsets.UTF_8)).isEqualTo("refused\n");
            assertThat(parts.state().logFile()).as("the call started the program").exists();
        } finally {
            program.stop(0);
            HookClientStartDeadlineTest.endStubs(parts.state());
            ResidentLauncherLifecycleTest.awaitRuntimeCleanup(parts.home());
        }
    }

    @Test
    @DisplayName("RHS-15 a program that closes the connection without an answer has taken the call: it fails with the name of the failure, and the call is not asked again")
    void aConnectionClosedWithoutAnAnswerFails() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                ExecutorService acceptor = Executors.newSingleThreadExecutor()) {
            Future<Integer> first = acceptor.submit(() -> {
                try (Socket socket = server.accept()) {
                    return socket.getInputStream().read(new byte[64]);
                }
            });
            ResidentAddress address = new ResidentAddress(server.getLocalPort(), ProcessHandle.current().pid(), 0L, "b", SECRET);
            ResidentClient client = new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS);

            assertThatThrownBy(() -> client.call(address, CALL, Deadline.after(HookClient.CALL_BUDGET_MILLIS)))
                    .isInstanceOf(ResidentException.class).isNotInstanceOf(ResidentUnreachableException.class)
                    .hasMessageStartingWith("the call to the resident hook program failed: ");
            assertThat(first.get(5, TimeUnit.SECONDS)).as("the request reached the program").isPositive();
            server.setSoTimeout(500);
            assertThatThrownBy(server::accept).as("the call was not asked again").isInstanceOf(SocketTimeoutException.class);
        }
    }

    /**
     * A program that names itself in the state folder and gets ready at once at the port that the test wrote into the file
     * {@code stub-port} of the state folder (a server of the test answers there), then stays.
     */
    public static final class ServingStub {

        public static void main(String[] args) throws IOException, InterruptedException {
            Path stateDir = Path.of(args[1]);
            long pid = ProcessHandle.current().pid();
            Files.writeString(stateDir.resolve("stub-" + pid), Long.toString(pid));
            long start = ProcessHandle.current().info().startInstant().map(Instant::toEpochMilli).orElse(0L);
            String port = Files.readString(stateDir.resolve("stub-port")).strip();
            String body = "port=" + port + "\npid=" + pid + "\nprocessStart=" + start + "\nbuild=" + args[2]
                    + "\nsecret=" + secret() + "\n";
            Path partial = stateDir.resolve("address.tmp-" + pid);
            Files.writeString(partial, body);
            Files.move(partial, stateDir.resolve("address"), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Thread.sleep(30_000L);
        }

        /** A secret of the form of the address file (32 random bytes in base64url): the jar of the stub holds this class only. */
        private static String secret() {
            byte[] bytes = new byte[32];
            new java.security.SecureRandom().nextBytes(bytes);
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }
    }
}
