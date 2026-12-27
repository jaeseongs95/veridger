// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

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
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

/**
 * {@link HostCommands} boundary backed by {@link ProcessBuilder} with list-only arguments, case-insensitive
 * environment sanitization, bounded stream draining on threads of its own, and process-tree termination on timeout or
 * interruption.
 */
@Slf4j
@NoArgsConstructor
public final class SystemHostCommands implements HostCommands {
    private static final Duration DEFAULT_GRACE = Duration.ofSeconds(10);
    private static final Waiter DEFAULT_WAITER = Process::waitFor;
    private static final int DRAIN_CHUNK_BYTES = 8192;
    private static final int MAX_ARRAY_BYTES = Integer.MAX_VALUE - 8;

    /** Running drainer paired with its isolated output future and parent-side pipe stream. */
    record DrainTask(Thread thread, CompletableFuture<byte[]> output, InputStream source) {
    }

    /** Waits for a running child up to {@code limit}; returns {@code false} when the limit expires. */
    @FunctionalInterface
    interface Waiter {
        boolean await(Process running, Duration limit) throws IOException, InterruptedException;
    }

    @Override
    public CommandResult run(CommandSpec spec) throws IOException, InterruptedException {
        return run(spec, DEFAULT_WAITER);
    }

    CommandResult run(CommandSpec spec, Waiter waiter) throws IOException, InterruptedException {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(waiter, "waiter");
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
        return awaitExit(running, timeout, closeStdin, waiter)
                ? new CommandResult(running.exitValue(), "", "", false)
                : new CommandResult(-1, "", "", true);
    }

    /**
     * Closes the standard input of {@code running} when it reads none and waits for its end up to {@code timeout}. Whatever
     * happens, the process tree is over when this returns or throws: a failure on the way (the standard input that cannot be
     * closed, an interruption) ends the tree and stays the failure that is thrown, one of the ending added to it as suppressed.
     *
     * @return whether the child ended by itself in time
     */
    static boolean awaitExit(Process running, Duration timeout, boolean closeStdin, Waiter waiter)
            throws IOException, InterruptedException {
        // a resource, so the tree is ended after anything that is thrown, an Error too, and a failure of the ending is suppressed
        try (TreeEnd end = new TreeEnd(running)) {
            if (closeStdin) {
                running.getOutputStream().close();
            }
            boolean exited = waiter.await(running, timeout);
            end.exited = exited;
            return exited;
        }
    }

    /** Ends the process tree of {@code running} when it is closed, unless the child ended by itself. */
    @RequiredArgsConstructor
    private static final class TreeEnd implements AutoCloseable {

        private final Process running;
        private boolean exited;

        @Override
        public void close() {
            if (!exited) {
                endProcessTree(running);
            }
        }
    }

    private static CommandResult runCaptured(ProcessBuilder builder, Duration timeout, long maxOutputBytes,
            boolean closeStdin, Waiter waiter) throws IOException, InterruptedException {
        Process running = builder.start();
        DrainTask stdout = startDrainer("host-cmd-stdout", running.getInputStream(), maxOutputBytes);
        DrainTask stderr = startDrainer("host-cmd-stderr", running.getErrorStream(), maxOutputBytes);
        boolean finished;
        // after an Error the drainers end by themselves: awaitExit ended the tree, which closed the pipes
        try {
            finished = awaitExit(running, timeout, closeStdin, waiter);
        } catch (IOException | InterruptedException | RuntimeException failure) {
            finishDrainers(stdout, stderr, DEFAULT_GRACE, failure);
            throw failure;
        }
        finishDrainers(stdout, stderr, DEFAULT_GRACE, null);
        if (finished) {
            IOException failure = drainFailure(ioFailure(stdout.output()), ioFailure(stderr.output()));
            if (failure != null) {
                throw failure;
            }
        }
        int exitCode = finished ? running.exitValue() : -1;
        return new CommandResult(exitCode, decodeDone(stdout.output()), decodeDone(stderr.output()), !finished);
    }

    /** The failure of reading a stream of the child, the one of the other stream added to it when both failed, or null. */
    static @Nullable IOException drainFailure(@Nullable IOException stdout, @Nullable IOException stderr) {
        if (stdout == null) {
            return stderr;
        }
        if (stderr != null) {
            stdout.addSuppressed(stderr);
        }
        return stdout;
    }

    static DrainTask startDrainer(String name, InputStream source, long maxOutputBytes) {
        CompletableFuture<byte[]> output = new CompletableFuture<>();
        long maxBytes = Math.clamp(maxOutputBytes, 0L, MAX_ARRAY_BYTES);
        Thread thread = Thread.ofPlatform().daemon().name(name).start(() -> {
            byte[] buffer = new byte[DRAIN_CHUNK_BYTES];
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            long retained = 0L;
            try (InputStream in = source) {
                while (!Thread.currentThread().isInterrupted()) {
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
                output.complete(captured.toByteArray());
            } catch (IOException | RuntimeException readError) {
                output.completeExceptionally(readError);
            }
        });
        return new DrainTask(thread, output, source);
    }

    static void finishDrainers(DrainTask stdout, DrainTask stderr, Duration grace, @Nullable Throwable primary) {
        long deadlineNanos = System.nanoTime() + grace.toNanos();
        boolean stdoutDone = awaitUntil(stdout.output(), deadlineNanos);
        boolean stderrDone = awaitUntil(stderr.output(), deadlineNanos);
        if (!stdoutDone) {
            cancelAndClose(stdout, primary);
        }
        if (!stderrDone) {
            cancelAndClose(stderr, primary);
        }
    }

    private static void cancelAndClose(DrainTask task, @Nullable Throwable primary) {
        task.output().cancel(false);
        task.thread().interrupt();
        try {
            task.source().close();
        } catch (IOException closeFailure) {
            if (primary != null) {
                primary.addSuppressed(closeFailure);
            } else {
                LOG.warn("could not close timed-out process stream {}", task.thread().getName(), closeFailure);
            }
        }
    }

    static void sanitizeEnvironment(Map<String, String> environment, Set<String> strippedPrefixes,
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
     * {@link #DEFAULT_GRACE}. If the calling thread is interrupted, survivors are terminated immediately and the interrupt flag
     * is restored so the caller observes the original interruption or failure.
     */
    static void endProcessTree(Process running) {
        Map<ProcessHandle, CompletableFuture<ProcessHandle>> exits = new LinkedHashMap<>();
        trackDescendants(running, exits);
        exits.keySet().forEach(ProcessHandle::destroy);
        running.destroy();
        boolean interrupted = false;
        try {
            if (!running.waitFor(DEFAULT_GRACE)) {
                trackDescendants(running, exits);
                running.destroyForcibly();
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            interrupted = true;
            trackDescendants(running, exits);
            running.destroyForcibly();
        }
        trackDescendants(running, exits);
        exits.keySet().stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        if (!interrupted) {
            try {
                running.waitFor(DEFAULT_GRACE);
                long deadlineNanos = System.nanoTime() + DEFAULT_GRACE.toNanos();
                for (Map.Entry<ProcessHandle, CompletableFuture<ProcessHandle>> entry : exits.entrySet()) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        break;
                    }
                    try {
                        entry.getValue().get(remainingNanos, TimeUnit.NANOSECONDS);
                    } catch (ExecutionException failed) {
                        throw new IllegalStateException("Failed waiting for terminated child process", failed);
                    } catch (TimeoutException stillExiting) {
                        entry.getKey().destroyForcibly();
                        break;
                    }
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void trackDescendants(Process running, Map<ProcessHandle, CompletableFuture<ProcessHandle>> exits) {
        running.descendants().forEach(descendant -> exits.computeIfAbsent(descendant, ProcessHandle::onExit));
    }

    private static boolean awaitUntil(CompletableFuture<byte[]> future, long deadlineNanos) {
        if (future.isDone()) {
            return true;
        }
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0L) {
            return false;
        }
        try {
            future.get(remainingNanos, TimeUnit.NANOSECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return future.isDone();
        } catch (ExecutionException | CancellationException finished) {
            return true;
        } catch (TimeoutException stillRunning) {
            return false;
        }
    }

    private static @Nullable IOException ioFailure(CompletableFuture<byte[]> future) {
        if (!future.isDone() || future.isCancelled() || !future.isCompletedExceptionally()) {
            return null;
        }
        Throwable cause = future.exceptionNow();
        return cause instanceof IOException io ? io : new IOException("Failed draining process stream", cause);
    }

    static String decodeDone(CompletableFuture<byte[]> future) {
        if (!future.isDone() || future.isCancelled() || future.isCompletedExceptionally()) {
            return "";
        }
        byte[] bytes = future.resultNow();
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
