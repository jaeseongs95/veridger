// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link HookAutostart} boundary that detects an available user scheduler executable ({@code schtasks.exe},
 * {@code systemctl}, or {@code launchctl}) by capability probing and invokes it through {@link ProcessBuilder} with
 * list-only arguments, bounded output draining, and process-tree termination on timeout or interruption.
 */
public final class SystemHookAutostart implements HookAutostart {

    private static final Logger LOG = LoggerFactory.getLogger(SystemHookAutostart.class);
    private static final String SCHTASKS_EXECUTABLE = "schtasks.exe";
    private static final String SYSTEMCTL_EXECUTABLE = "systemctl";
    private static final String LAUNCHCTL_EXECUTABLE = "launchctl";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration GRACE = Duration.ofSeconds(5);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(10);
    private static final int DRAIN_CHUNK_BYTES = 4096;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    /** More than a pipe of any supported system holds. */
    private static final long MAX_PIPE_BYTES = 4L * 1024 * 1024;

    private final ResolvedScheduler scheduler;
    private final CommandRunner runner;

    /** Probes the given directories for scheduler executables and executes commands via {@link ProcessBuilder}. */
    public SystemHookAutostart(List<Path> searchDirectories) {
        this(directoryLocator(searchDirectories), new ProcessCommandRunner());
    }

    /** Uses injected executable lookup and command execution seams for deterministic verification. */
    public SystemHookAutostart(ExecutableLocator locator, CommandRunner runner) {
        Objects.requireNonNull(locator, "locator");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.scheduler = probe(locator);
    }

    @Override
    public SchedulerKind kind() {
        return switch (scheduler) {
            case Active active -> active.kind();
            case Absent ignored -> SchedulerKind.NONE;
        };
    }

    @Override
    public void register(AutostartEntry entry) throws IOException, InterruptedException {
        Objects.requireNonNull(entry, "entry");
        Active active = requireActive();
        Path exe = active.executable();
        List<String> command = switch (active.kind()) {
            case SCHTASKS -> List.of(
                    exe.toString(), "/Create", "/F", "/TN", entry.name(),
                    "/SC", "ONLOGON", "/TR", formatCommandLine(entry.command()));
            case SYSTEMD_USER -> {
                CommandOutput reload = runner.run(
                        List.of(exe.toString(), "--user", "daemon-reload"), DEFAULT_TIMEOUT);
                requireSucceeded(reload, "autostart daemon-reload");
                yield List.of(exe.toString(), "--user", "enable", "--now", serviceUnit(entry.name()));
            }
            case LAUNCHD -> {
                Path definitionFile = entry.definitionFile();
                if (definitionFile == null) {
                    throw new IllegalArgumentException("launchd registration requires a definitionFile");
                }
                yield List.of(exe.toString(), "load", "-w", definitionFile.toString());
            }
            case NONE -> throw unsupported();
        };
        CommandOutput output = runner.run(command, DEFAULT_TIMEOUT);
        requireSucceeded(output, "autostart register");
    }

    @Override
    public void remove(String name) throws IOException, InterruptedException {
        HookAutostart.validateName(name);
        Active active = requireActive();
        Path exe = active.executable();
        List<String> command = switch (active.kind()) {
            case SCHTASKS -> List.of(exe.toString(), "/Delete", "/F", "/TN", name);
            case SYSTEMD_USER -> List.of(exe.toString(), "--user", "disable", "--now", serviceUnit(name));
            case LAUNCHD -> List.of(exe.toString(), "remove", name);
            case NONE -> throw unsupported();
        };
        CommandOutput output = runner.run(command, DEFAULT_TIMEOUT);
        requireSucceeded(output, "autostart remove");
    }

    @Override
    public boolean isRegistered(String name) throws IOException, InterruptedException {
        HookAutostart.validateName(name);
        if (!(scheduler instanceof Active(SchedulerKind kind, Path exe))) {
            return false;
        }
        List<String> args = switch (kind) {
            case SCHTASKS -> List.of(exe.toString(), "/Query", "/TN", name);
            case SYSTEMD_USER -> List.of(exe.toString(), "--user", "is-enabled", serviceUnit(name));
            case LAUNCHD -> List.of(exe.toString(), "list", name);
            case NONE -> throw unsupported();
        };
        CommandOutput output = runner.run(args, DEFAULT_TIMEOUT);
        if (output.timedOut()) {
            throw new IOException("autostart status check timed out");
        }
        return output.exitCode() == 0;
    }

    /** Formats command arguments according to CRT {@code CommandLineToArgvW} quoting rules. */
    static String formatCommandLine(List<String> command) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < command.size(); i++) {
            if (i > 0) {
                out.append(' ');
            }
            appendQuotedArgument(out, command.get(i));
        }
        return out.toString();
    }

    private static void appendQuotedArgument(StringBuilder out, String arg) {
        if (!needsQuoting(arg)) {
            out.append(arg);
            return;
        }
        out.append('"');
        int backslashes = 0;
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\\') {
                backslashes++;
            } else if (c == '"') {
                out.repeat("\\", backslashes * 2 + 1);
                out.append('"');
                backslashes = 0;
            } else {
                out.repeat("\\", backslashes);
                out.append(c);
                backslashes = 0;
            }
        }
        out.repeat("\\", backslashes * 2);
        out.append('"');
    }

    private static boolean needsQuoting(String arg) {
        if (arg.isEmpty()) {
            return true;
        }
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == ' ' || c == '\t' || c == '"') {
                return true;
            }
        }
        return false;
    }

    private static String serviceUnit(String name) {
        return name + ".service";
    }

    private Active requireActive() {
        return switch (scheduler) {
            case Active active when active.kind() != SchedulerKind.NONE -> active;
            case Active ignored -> throw unsupported();
            case Absent ignored -> throw unsupported();
        };
    }

    private static UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException("No supported user autostart scheduler is available");
    }

    private static void requireSucceeded(CommandOutput output, String operation) throws IOException {
        if (output.timedOut()) {
            throw new IOException(operation + " timed out");
        }
        if (output.exitCode() != 0) {
            throw new IOException(operation + " failed with exit code " + output.exitCode()
                    + (output.output().isBlank() ? "" : ": " + output.output().strip()));
        }
    }

    private static ResolvedScheduler probe(ExecutableLocator locator) {
        return locator.find(SCHTASKS_EXECUTABLE)
                .map(path -> (ResolvedScheduler) new Active(SchedulerKind.SCHTASKS, path))
                .or(() -> locator.find(SYSTEMCTL_EXECUTABLE)
                        .map(path -> (ResolvedScheduler) new Active(SchedulerKind.SYSTEMD_USER, path)))
                .or(() -> locator.find(LAUNCHCTL_EXECUTABLE)
                        .map(path -> (ResolvedScheduler) new Active(SchedulerKind.LAUNCHD, path)))
                .orElse(Absent.INSTANCE);
    }

    private static ExecutableLocator directoryLocator(List<Path> searchDirectories) {
        Objects.requireNonNull(searchDirectories, "searchDirectories");
        List<Path> directories = List.copyOf(searchDirectories);
        return executableName -> {
            for (Path directory : directories) {
                Path candidate = directory.resolve(executableName);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        };
    }

    private sealed interface ResolvedScheduler permits Active, Absent {
    }

    private record Active(SchedulerKind kind, Path executable) implements ResolvedScheduler {
    }

    private enum Absent implements ResolvedScheduler {
        INSTANCE
    }

    /** Looks up a scheduler executable by file name. */
    @FunctionalInterface
    public interface ExecutableLocator {
        Optional<Path> find(String executableName);
    }

    /** Executes a scheduler command with a time limit and returns its bounded combined output. */
    @FunctionalInterface
    public interface CommandRunner {
        CommandOutput run(List<String> command, Duration timeout) throws IOException, InterruptedException;
    }

    /** Bounded result of executing a scheduler command. */
    public record CommandOutput(int exitCode, String output, boolean timedOut) {

        public CommandOutput {
            Objects.requireNonNull(output, "output");
        }
    }

    /** Runs a command through this boundary with optional UTF-8 standard input and bounded combined output. */
    public static CommandOutput runCommand(List<String> command, Duration timeout, @Nullable String stdinText)
            throws IOException, InterruptedException {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(timeout, "timeout");
        return ProcessCommandRunner.run(command, timeout, stdinText);
    }

    /** Runs a command through this boundary capturing stdout and stderr separately for smoke verification. */
    public static HookInstallEnvironment.SmokeResult runSmokeCommand(List<String> command, String eventJson,
            Duration timeout) throws IOException, InterruptedException {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(eventJson, "eventJson");
        Objects.requireNonNull(timeout, "timeout");
        return ProcessCommandRunner.runSeparate(command, eventJson, timeout);
    }

    private static final class ProcessCommandRunner implements CommandRunner {

        @Override
        public CommandOutput run(List<String> command, Duration timeout) throws IOException, InterruptedException {
            return run(command, timeout, null);
        }

        static CommandOutput run(List<String> command, Duration timeout, @Nullable String stdinText)
                throws IOException, InterruptedException {
            Captured captured = capture(new ProcessBuilder(command).redirectErrorStream(true), timeout, stdinText);
            return new CommandOutput(captured.exitCode(), captured.stdout(), captured.timedOut());
        }

        static HookInstallEnvironment.SmokeResult runSeparate(List<String> command, String stdinText, Duration timeout)
                throws IOException, InterruptedException {
            Captured captured = capture(new ProcessBuilder(command), timeout, stdinText);
            String errText = captured.timedOut() ? "smoke command timed out" : captured.stderr();
            return new HookInstallEnvironment.SmokeResult(captured.exitCode(), captured.stdout(), errText);
        }

        private record Captured(int exitCode, String stdout, String stderr, boolean timedOut) {
        }

        /** Runs one process to its end or to the time limit; nothing of it, and no reader of its output, is left behind. */
        private static Captured capture(ProcessBuilder builder, Duration timeout, @Nullable String stdinText)
                throws IOException, InterruptedException {
            Process process = builder.start();
            BoundedCollector stdout = BoundedCollector.start("hook-command-stdout", process.getInputStream());
            BoundedCollector stderr = BoundedCollector.start("hook-command-stderr", process.getErrorStream());
            CompletableFuture<@Nullable IOException> stdin = new CompletableFuture<>();
            Thread.ofVirtual().name("hook-command-stdin").start(() -> stdin.complete(sendStdin(process, stdinText)));
            boolean exited = false;
            try {
                exited = process.waitFor(timeout);
            } finally {
                if (!exited) {
                    endProcessTree(process);
                }
                stdout.finish();
                stderr.finish();
            }
            if (!exited) {
                return new Captured(-1, stdout.text(), stderr.text(), true);
            }
            // A process that failed says more with its exit code and its output than the pipe it left unread.
            if (process.exitValue() == 0) {
                requireSent(stdin);
            }
            stdout.requireRead();
            stderr.requireRead();
            return new Captured(process.exitValue(), stdout.text(), stderr.text(), false);
        }

        /** Writes the input and closes it; returns the failure when the process ended without reading all of it. */
        private static @Nullable IOException sendStdin(Process process, @Nullable String stdinText) {
            try (var input = process.getOutputStream()) {
                if (stdinText != null) {
                    input.write(stdinText.getBytes(StandardCharsets.UTF_8));
                }
                return null;
            } catch (IOException unread) {
                return unread;
            }
        }

        /** Fails when the ended process did not read all of its input; a descendant can keep the pipe open, so the wait has an end. */
        private static void requireSent(CompletableFuture<@Nullable IOException> stdin) throws IOException, InterruptedException {
            try {
                IOException unsent = stdin.get(GRACE.toNanos(), TimeUnit.NANOSECONDS);
                if (unsent != null) {
                    throw unsent;
                }
            } catch (ExecutionException | TimeoutException unread) {
                throw new IOException("the command ended without reading its input", unread);
            }
        }

        /** Ends the process and its descendants, by force after {@link #GRACE} or an interrupt, and waits until they are gone. */
        private static void endProcessTree(Process process) {
            Set<ProcessHandle> tree = new LinkedHashSet<>();
            tree.add(process.toHandle());
            addDescendants(tree);
            tree.forEach(ProcessHandle::destroy);
            if (outlivesGrace(tree)) {
                addDescendants(tree);
                tree.forEach(ProcessHandle::destroyForcibly);
                if (outlivesGrace(tree)) {
                    LOG.warn("a process of an ended command is still running: {}",
                            tree.stream().filter(ProcessHandle::isAlive).map(ProcessHandle::pid).toList());
                }
            }
        }

        private static void addDescendants(Set<ProcessHandle> tree) {
            List.copyOf(tree).forEach(member -> member.descendants().forEach(tree::add));
        }

        /** Whether a process still runs after {@link #GRACE}; an interrupt ends the wait and stays set for the caller. */
        private static boolean outlivesGrace(Set<ProcessHandle> tree) {
            CompletableFuture<?>[] exits = tree.stream().map(ProcessHandle::onExit).toArray(CompletableFuture<?>[]::new);
            try {
                CompletableFuture.allOf(exits).get(GRACE.toNanos(), TimeUnit.NANOSECONDS);
                return false;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return true;
            } catch (ExecutionException | TimeoutException stillRunning) {
                return true;
            }
        }
    }

    /**
     * Reads one output of a process on a thread of its own and keeps its first {@link #MAX_OUTPUT_BYTES}. It reads only what is
     * there and never waits in a read: a process that outlives the command may keep the output open, and neither the read nor,
     * on Windows, the close of a stream that is being read would then return.
     */
    private static final class BoundedCollector implements Runnable {

        private final InputStream source;
        private final Thread reader;
        private final Object lock = new Object();
        private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        private final CountDownLatch commandEnded = new CountDownLatch(1);
        private @Nullable IOException failure;

        private BoundedCollector(String name, InputStream source) {
            this.source = source;
            this.reader = Thread.ofVirtual().name(name).unstarted(this);
        }

        static BoundedCollector start(String name, InputStream source) {
            BoundedCollector collector = new BoundedCollector(name, source);
            collector.reader.start();
            return collector;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[DRAIN_CHUNK_BYTES];
            try (InputStream in = source) {
                boolean ended = false;
                while (!ended) {
                    boolean waiting = !drain(in, buffer);
                    ended = commandEnded.await(waiting ? POLL_INTERVAL.toNanos() : 0L, TimeUnit.NANOSECONDS);
                }
                // What the command wrote before its end is in the pipe by now.
                drain(in, buffer);
            } catch (IOException readError) {
                synchronized (lock) {
                    failure = readError;
                }
            } catch (InterruptedException impossible) {
                throw new IllegalStateException("nothing interrupts " + reader.getName(), impossible);
            }
        }

        /** Reads what is there, but not without end from a process that goes on writing; returns whether there was anything. */
        private boolean drain(InputStream in, byte[] buffer) throws IOException {
            long total = 0;
            for (int ready = in.available(); ready > 0 && total < MAX_PIPE_BYTES; ready = in.available()) {
                int read = in.read(buffer, 0, Math.min(ready, buffer.length));
                if (read < 0) {
                    break;
                }
                total += read;
                synchronized (lock) {
                    captured.write(buffer, 0, Math.min(read, MAX_OUTPUT_BYTES - captured.size()));
                }
            }
            return total > 0;
        }

        /** Tells the reader that the command ended and waits for the rest of its output; an interrupt ends the wait and stays set. */
        void finish() {
            commandEnded.countDown();
            try {
                if (!reader.join(GRACE)) {
                    LOG.warn("the reader {} of an ended command is still running", reader.getName());
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        }

        void requireRead() throws IOException {
            synchronized (lock) {
                if (failure != null) {
                    throw failure;
                }
            }
        }

        String text() {
            byte[] bytes;
            synchronized (lock) {
                bytes = captured.toByteArray();
            }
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
