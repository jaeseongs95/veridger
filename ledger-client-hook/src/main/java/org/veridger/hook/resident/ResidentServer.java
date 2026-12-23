// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.OwnerOnlyFiles;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentProcess;
import org.veridger.hookclient.StateFolder;
import org.veridger.hookclient.Wire;

/**
 * The life of the resident program: the instance lock, the server on the loopback, the address file, and the end.
 *
 * <p>The server listens on {@code 127.0.0.1} at a port that the operating system picks (port 0): nothing fixed to collide with,
 * and the port is known only from the address file. A new random secret for every start is written to that file, owner-only,
 * after the server is ready; a request that does not know it gets 401. The address file is removed when the program ends.
 * The program is a server: it runs until a client asks it to end ({@code /stop}: the {@code stop} word, or the replacement by a
 * client of another build) or until its process ends (it is killed, the PC shuts down). Nothing ends it because it is not called;
 * a call that is being answered when it is asked to end is finished first.
 */
@Component
public final class ResidentServer {

    private static final Logger LOG = LoggerFactory.getLogger(ResidentServer.class);
    private static final byte[] LOOPBACK = {127, 0, 0, 1};
    private static final int FINISH_CALLS_SECONDS = 2;

    private final HookService service;
    private final ResidentAccountProperties account;

    ResidentServer(HookService service, ResidentAccountProperties account) {
        this.service = service;
        this.account = account;
    }

    /**
     * Runs the program for this state folder until it is asked to stop. Returns at once, with nothing started, if another
     * program already holds the state folder.
     *
     * @param state the state folder the client chose
     * @param build the build of the program file, written to the address file for the clients to compare
     */
    public void run(StateFolder state, String build) throws IOException, InterruptedException {
        LOG.info("the resident hook program starts: pid {}, build {}", ProcessHandle.current().pid(), build);
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(state.directory(), account.userName());
        files.createDirectories(state.directory());
        try (InstanceLock instance = InstanceLock.take(state.instanceLock(), files)) {
            if (!instance.held()) {
                LOG.info("another resident hook program holds the state folder");
                return;
            }
            serve(state, build, files);
        }
    }

    private void serve(StateFolder state, String build, OwnerOnlyFiles files) throws IOException, InterruptedException {
        CountDownLatch stopRequested = new CountDownLatch(1);
        String secret = ResidentAddress.newSecret();
        SecretAuthenticator authenticator = new SecretAuthenticator(secret);
        AddressFile addressFile = new AddressFile(state.addressFile());
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(LOOPBACK), 0), 0);
        CallMemory memory = new CallMemory(largestHeap());
        HttpContext call = server.createContext("/call", new CallHandler(service, new Wire(), memory, CallHandler.MEMORY_WAIT));
        call.setAuthenticator(authenticator);
        HttpContext stop = server.createContext("/stop", new StopHandler(stopRequested));
        stop.setAuthenticator(authenticator);
        server.setExecutor(executor);
        server.start();
        ResidentProcess processes = new ResidentProcess();
        long pid = ProcessHandle.current().pid();
        try (Serving serving = new Serving(addressFile, pid, server, executor)) {
            serving.publish(
                    new ResidentAddress(server.getAddress().getPort(), pid, processes.startOfCurrent(), build, secret),
                    files);
            stopRequested.await();
        }
    }

    /**
     * The server while it is published in the address file, and its end. The end removes the address first, so that no client is
     * sent to a server that is closing, and then stops the server (the calls in flight are finished) and its threads. The server is
     * stopped even when the address cannot be removed; that failure is then the failure of the end, or is added to the failure
     * that ended the serving, which it never hides.
     */
    private record Serving(AddressFile addressFile, long pid, HttpServer server, ExecutorService executor)
            implements AutoCloseable {

        void publish(ResidentAddress address, OwnerOnlyFiles files) throws IOException {
            addressFile.write(address, files);
        }

        @Override
        public void close() throws IOException {
            try {
                addressFile.removeIfOwnedBy(pid);
            } finally {
                server.stop(FINISH_CALLS_SECONDS);
                executor.shutdown();
            }
        }
    }

    /**
     * The largest heap of the program, from the memory system of the JVM ({@link java.lang.management.MemoryUsage#getMax}, which is
     * -1 when the JVM sets no largest heap): the budget of the calls cannot be made without it.
     */
    private static long largestHeap() {
        long largest = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getMax();
        if (largest < 0) {
            throw new IllegalStateException("the JVM sets no largest heap, which the budget of the calls is made from");
        }
        return largest;
    }
}
