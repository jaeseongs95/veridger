// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * {@link HostCommands} boundary backed by {@link ProcessBuilder} with list-only arguments, case-insensitive
 * environment sanitization, virtual-thread bounded stream draining, and process-tree termination on timeout or
 * interruption.
 */
@Component
public final class SystemHostCommands implements HostCommands {

    private static final Duration GRACE = Duration.ofSeconds(10);
    private static final int DRAIN_CHUNK_BYTES = 8192;
    private static final int MAX_ARRAY_BYTES = Integer.MAX_VALUE - 8;

    /** Waits for a running child up to {@code limit}; returns {@code false} when the limit expires. */
    @FunctionalInterface
    interface Waiter {
        boolean await(Process running, Duration limit) throws IOException, InterruptedException;
    }

    private final Waiter waiter;

    public SystemHostCommands() {
        this((running, limit) -> running.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS));
    }

    SystemHostCommands(Waiter waiter) {
        this.waiter = Objects.requireNonNull(waiter, "waiter");
    }

    @Override
    public CommandResult run(CommandSpec spec) throws IOException, InterruptedException {
        Objects.requireNonNull(spec, "spec");
        ProcessBuilder builder = new ProcessBuilder(spec.arguments());
        builder.directory(spec.workingDirectory().toFile());
        sanitizeEnvironment(builder.environment(), spec.strippedEnvPrefixes(), spec.environmentOverrides());

        Path stdinFile = spec.stdinFile();
        if (stdinFile != null) {
            builder.redirectInput(stdinFile.toFile());
        }
        Path logFile = spec.logFile();
        if (logFile != null) {
            return runWithLogFile(builder, logFile, spec.timeout(), stdinFile == null, waiter);
        }
        return runCaptured(builder, spec.timeout(), spec.maxOutputBytes(), stdinFile == null, waiter);
    }

    private static CommandResult runWithLogFile(ProcessBuilder builder, Path logFile, Duration timeout,
            boolean closeStdin, Waiter waiter) throws IOException, InterruptedException {
        Process running = builder.redirectErrorStream(true).redirectOutput(logFile.toFile()).start();
        if (closeStdin) {
            running.getOutputStream().close();
        }
        try {
            if (!waiter.await(running, timeout)) {
                endProcessTree(running);
                return new CommandResult(-1, "", "", true);
            }
            return new CommandResult(running.exitValue(), "", "", false);
        } finally {
            if (running.isAlive()) {
                endProcessTree(running);
            }
        }
    }

    private static CommandResult runCaptured(ProcessBuilder builder, Duration timeout, long maxOutputBytes,
            boolean closeStdin, Waiter waiter) throws IOException, InterruptedException {
        Process running = builder.start();
        if (closeStdin) {
            running.getOutputStream().close();
        }
        StreamCollector stdout = new StreamCollector(running.getInputStream(), maxOutputBytes);
        StreamCollector stderr = new StreamCollector(running.getErrorStream(), maxOutputBytes);
        Thread stdoutThread = Thread.ofVirtual().name("host-cmd-stdout").start(stdout);
        Thread stderrThread = Thread.ofVirtual().name("host-cmd-stderr").start(stderr);
        boolean timedOut = false;
        try {
            if (!waiter.await(running, timeout)) {
                timedOut = true;
                endProcessTree(running);
            }
        } finally {
            if (running.isAlive()) {
                endProcessTree(running);
            }
            joinBounded(stdoutThread);
            joinBounded(stderrThread);
        }
        IOException failure = stdout.failure();
        if (failure == null) {
            failure = stderr.failure();
        }
        if (!timedOut && failure != null) {
            throw failure;
        }
        int exitCode = timedOut ? -1 : running.exitValue();
        return new CommandResult(exitCode, stdout.text(), stderr.text(), timedOut);
    }

    private static void sanitizeEnvironment(Map<String, String> environment, Set<String> strippedPrefixes,
            Map<String, String> overrides) {
        if (!strippedPrefixes.isEmpty()) {
            environment.keySet().removeIf(key -> matchesAnyPrefix(key, strippedPrefixes));
        }
        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            String key = entry.getKey();
            environment.keySet().removeIf(key::equalsIgnoreCase);
            environment.put(key, entry.getValue());
        }
    }

    private static boolean matchesAnyPrefix(String key, Set<String> uppercasePrefixes) {
        String upper = key.toUpperCase(Locale.ROOT);
        for (String prefix : uppercasePrefixes) {
            if (upper.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Requests graceful termination of the child and its descendants, then forcibly terminates any survivors after
     * {@link #GRACE}. If the calling thread is interrupted, survivors are terminated immediately and the interrupt flag
     * is restored so the caller observes the original interruption or failure.
     */
    private static void endProcessTree(Process running) {
        Set<ProcessHandle> tree = new LinkedHashSet<>(running.descendants().toList());
        tree.forEach(ProcessHandle::destroy);
        running.destroy();
        boolean interrupted = false;
        try {
            if (!running.waitFor(GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                tree.addAll(running.descendants().toList());
                running.destroyForcibly();
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            interrupted = true;
            tree.addAll(running.descendants().toList());
            running.destroyForcibly();
        }
        tree.addAll(running.descendants().toList());
        tree.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        if (!interrupted) {
            try {
                running.waitFor(GRACE.toMillis(), TimeUnit.MILLISECONDS);
                long deadlineNanos = System.nanoTime() + GRACE.toNanos();
                for (ProcessHandle descendant : tree) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        break;
                    }
                    if (descendant.isAlive()) {
                        try {
                            descendant.onExit().get(remainingNanos, TimeUnit.NANOSECONDS);
                        } catch (ExecutionException failed) {
                            throw new IllegalStateException("Failed waiting for terminated child process", failed);
                        } catch (TimeoutException stillExiting) {
                            descendant.destroyForcibly();
                            break;
                        }
                    }
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void joinBounded(Thread thread) {
        try {
            thread.join(GRACE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class StreamCollector implements Runnable {

        private final InputStream source;
        private final long maxBytes;
        private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        private final AtomicReference<IOException> failure = new AtomicReference<>();

        StreamCollector(InputStream source, long maxBytes) {
            this.source = source;
            this.maxBytes = Math.min(maxOutputBytesCap(maxBytes), MAX_ARRAY_BYTES);
        }

        private static long maxOutputBytesCap(long maxBytes) {
            return Math.max(0L, maxBytes);
        }

        @Override
        public void run() {
            byte[] buffer = new byte[DRAIN_CHUNK_BYTES];
            long retained = 0;
            try (InputStream in = source) {
                while (true) {
                    int read = in.read(buffer);
                    if (read < 0) {
                        break;
                    }
                    if (read == 0) {
                        continue;
                    }
                    if (retained < maxBytes) {
                        int keep = (int) Math.min(read, maxBytes - retained);
                        captured.write(buffer, 0, keep);
                        retained += keep;
                    }
                }
            } catch (IOException readError) {
                failure.set(readError);
            }
        }

        IOException failure() {
            return failure.get();
        }

        String text() {
            byte[] bytes = captured.toByteArray();
            if (bytes.length == 0) {
                return "";
            }
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        .decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException impossible) {
                throw new UncheckedIOException(impossible);
            }
        }
    }
}
