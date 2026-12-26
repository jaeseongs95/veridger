// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;
import org.veridger.hook.resident.mcp.ServerConnections;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.OwnerOnlyFiles;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentProcess;
import org.veridger.hookclient.StateFolder;

/**
 * The life of the resident program: the instance lock, the address file, and the end. The web server is the one of Spring Boot,
 * which starts before the life begins and stops after it has ended.
 *
 * <p>The clients know the port only from the address file. It also holds the secret of this start, owner-only; a request that does
 * not know it gets 401 ({@link SecretFilter}). The address file is removed first when the program ends, also when the process is asked
 * to end and closes the application itself: a client sends the secret only while the file names the port ({@code ResidentClient}), so
 * the file must not outlive the web server, whose port another program can take.
 *
 * <p>The program is a server: it runs until a client asks it to end ({@code /stop}: the {@code stop} word, or the replacement by a
 * client of another build) or until its process ends (it is killed, the PC shuts down). Nothing ends it because it is not called.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public final class ResidentLife implements ApplicationListener<ContextClosedEvent> {

    private final ResidentSecret secret;
    private final ResidentAccountProperties account;
    private final ResidentProcess process;
    private final ServerConnections connections;
    private final TrayNotice notice;
    private final CountDownLatch endRequested = new CountDownLatch(1);
    /** The address file while it names this program. */
    private @Nullable AddressFile published;

    /**
     * Publishes the program for this state folder and waits until it is asked to end. Returns at once, with nothing published, if
     * another program already holds the state folder.
     *
     * @param state the state folder the client chose
     * @param build the build of the program file, written to the address file for the clients to compare
     * @param port  the port that the web server listens on
     */
    void run(StateFolder state, String build, int port) throws IOException, InterruptedException {
        long pid = ProcessHandle.current().pid();
        LOG.info("the resident hook program starts: pid {}, build {}", pid, build);
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(state.directory(), account.userName());
        files.createDirectories(state.directory());
        try (InstanceLock instance = InstanceLock.take(state.instanceLock(), files)) {
            if (!instance.held()) {
                LOG.info("another resident hook program holds the state folder");
                return;
            }
            // before a client can find the program, so that the saved connection is there when connect asks for another one
            boolean agentsAreCutOff = !connections.open(state, files);
            try (Closeable _ = this::withdraw) {
                publish(AddressFile.of(state.addressFile()),
                        new ResidentAddress(port, pid, process.startOfCurrent(), build, secret.value()), files);
                // after the address: a client that waits for this start does not wait for the desktop
                notice.show(agentsAreCutOff);
                endRequested.await();
            }
        }
    }

    /** Ends the program. */
    void end() {
        endRequested.countDown();
    }

    /** The application closes, and its web server stops after this: at the end of the life, or because the process is asked to end. */
    @Override
    public void onApplicationEvent(ContextClosedEvent closed) {
        end();
        try {
            withdraw();
        } catch (IOException failure) {
            LOG.warn("the address file could not be removed", failure);
        }
    }

    private synchronized void publish(AddressFile file, ResidentAddress address, OwnerOnlyFiles files) throws IOException {
        if (endRequested.getCount() > 0) {
            published = file;
            file.write(address, files);
        }
    }

    private synchronized void withdraw() throws IOException {
        if (published != null) {
            published.removeIfOwnedBy(ProcessHandle.current().pid());
            published = null;
        }
    }
}
