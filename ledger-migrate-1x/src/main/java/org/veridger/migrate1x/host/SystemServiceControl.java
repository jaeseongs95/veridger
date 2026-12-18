// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.host;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.cli.FailureException;
import org.veridger.migrate1x.tool.MigrationError;

/**
 * Runs a program of the host with {@link ProcessBuilder}. <b>Why a process and no Java API:</b> the JDK has no API to stop,
 * disable or query a service of the operating system (not a systemd unit), and the service manager of the host is not Java's to
 * talk to; the only way to stop a 1.x service (1.x had Linux installations with systemd units only) is its own tool,
 * {@code systemctl}. This is the one class of the tool that starts a process, the arguments are fixed words of
 * {@link org.veridger.migrate1x.command.Stop1xCommand} and the validated name of the instance (no shell, no argument from the operator that is not
 * validated), and the tests of the tool never reach it (they record the calls through {@link ServiceControl}).
 *
 * <p>The combined output stream is drained concurrently on a daemon reader thread while waiting for process exit so a
 * verbose child cannot block on a full OS pipe buffer; at most {@value #MAX_OUTPUT} bytes are retained in memory.
 */
@Component
class SystemServiceControl implements ServiceControl {

    /** A service manager answers in seconds; a program that has not ended after this is stopped and reported. */
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    static final int MAX_OUTPUT = 64 * 1024;
    private static final int DRAIN_BUFFER_SIZE = 4096;
    private static final long READER_JOIN_MS = 5000;

    @FunctionalInterface
    interface ProcessStarter {
        Process start() throws IOException;
    }

    @Override
    public Result run(List<String> command) {
        String shown = String.join(" ", command);
        return execute(() -> new ProcessBuilder(command).redirectErrorStream(true).start(), shown);
    }

    Result execute(ProcessStarter starter, String shown) {
        try {
            Process process = starter.start();
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            AtomicReference<@Nullable IOException> readFailure = new AtomicReference<>();
            // a virtual thread: it only waits on the output of the command (a virtual thread is always a daemon)
            Thread drainer = Thread.ofVirtual().name("service-control-output-drainer")
                    .start(() -> drain(process.getInputStream(), captured, readFailure));
            boolean finished;
            try {
                finished = process.waitFor(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new FailureException(MigrationError.SERVICE_COMMAND_FAILED, e, shown, "interrupted");
            }
            if (!finished) {
                process.destroyForcibly();
                joinQuietly(drainer);
                throw new FailureException(MigrationError.SERVICE_COMMAND_FAILED, shown, "timeout");
            }
            drainer.join(READER_JOIN_MS);
            IOException failure = readFailure.get();
            if (failure != null) {
                throw failure;
            }
            return new Result(process.exitValue(), captured.toString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // only the kind of the failure: the text of an exception may hold more than the operator needs
            throw new FailureException(MigrationError.SERVICE_COMMAND_FAILED, e, shown, e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FailureException(MigrationError.SERVICE_COMMAND_FAILED, e, shown, "interrupted");
        }
    }

    private static void drain(InputStream output, ByteArrayOutputStream captured,
            AtomicReference<@Nullable IOException> readFailure) {
        try (InputStream stream = output) {
            byte[] buffer = new byte[DRAIN_BUFFER_SIZE];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                int remaining = MAX_OUTPUT - captured.size();
                if (remaining > 0) {
                    captured.write(buffer, 0, Math.min(read, remaining));
                }
            }
        } catch (IOException e) {
            readFailure.set(e);
        }
    }

    private static void joinQuietly(Thread drainer) {
        try {
            drainer.join(READER_JOIN_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
