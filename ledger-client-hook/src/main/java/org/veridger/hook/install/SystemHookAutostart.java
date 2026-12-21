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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * {@link HookAutostart} boundary that detects an available user scheduler executable ({@code schtasks.exe},
 * {@code systemctl}, or {@code launchctl}) by capability probing and invokes it through {@link ProcessBuilder} with
 * list-only arguments, bounded output draining, and process-tree termination on timeout or interruption.
 */
public final class SystemHookAutostart implements HookAutostart {

    private static final String SCHTASKS_EXECUTABLE = "schtasks.exe";
    private static final String SYSTEMCTL_EXECUTABLE = "systemctl";
    private static final String LAUNCHCTL_EXECUTABLE = "launchctl";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration GRACE = Duration.ofSeconds(5);
    private static final int DRAIN_CHUNK_BYTES = 4096;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;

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
        if (!(scheduler instanceof Active active)) {
            return false;
        }
        Path exe = active.executable();
        List<String> args = switch (active.kind()) {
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
        return ProcessCommandRunner.run(command, timeout, stdinText, true);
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
            return run(command, timeout, null, true);
        }

        static CommandOutput run(List<String> command, Duration timeout, @Nullable String stdinText,
                boolean mergeStreams) throws IOException, InterruptedException {
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(mergeStreams);
            Process process = builder.start();
            writeStdinAndClose(process, stdinText);
            BoundedCollector collector = new BoundedCollector(process.getInputStream());
            Thread reader = Thread.ofVirtual().name("hook-autostart-output").start(collector);
            boolean timedOut = false;
            try {
                if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    timedOut = true;
                    endProcessTree(process);
                }
            } finally {
                if (process.isAlive()) {
                    endProcessTree(process);
                }
                joinBounded(reader);
            }
            IOException failure = collector.failure();
            if (!timedOut && failure != null) {
                throw failure;
            }
            return new CommandOutput(timedOut ? -1 : process.exitValue(), collector.text(), timedOut);
        }

        static HookInstallEnvironment.SmokeResult runSeparate(List<String> command, String stdinText, Duration timeout)
                throws IOException, InterruptedException {
            ProcessBuilder builder = new ProcessBuilder(command);
            Process process = builder.start();
            writeStdinAndClose(process, stdinText);
            BoundedCollector stdout = new BoundedCollector(process.getInputStream());
            BoundedCollector stderr = new BoundedCollector(process.getErrorStream());
            Thread outReader = Thread.ofVirtual().name("hook-smoke-stdout").start(stdout);
            Thread errReader = Thread.ofVirtual().name("hook-smoke-stderr").start(stderr);
            boolean timedOut = false;
            try {
                if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    timedOut = true;
                    endProcessTree(process);
                }
            } finally {
                if (process.isAlive()) {
                    endProcessTree(process);
                }
                joinBounded(outReader);
                joinBounded(errReader);
            }
            IOException failure = stdout.failure();
            if (failure == null) {
                failure = stderr.failure();
            }
            if (!timedOut && failure != null) {
                throw failure;
            }
            String errText = timedOut ? "smoke command timed out" : stderr.text();
            return new HookInstallEnvironment.SmokeResult(timedOut ? -1 : process.exitValue(), stdout.text(), errText);
        }

        private static void writeStdinAndClose(Process process, @Nullable String stdinText) throws IOException {
            try (var stdin = process.getOutputStream()) {
                if (stdinText != null) {
                    stdin.write(stdinText.getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        private static void endProcessTree(Process process) {
            Set<ProcessHandle> tree = new LinkedHashSet<>(process.descendants().toList());
            tree.forEach(ProcessHandle::destroy);
            process.destroy();
            boolean interrupted = false;
            try {
                if (!process.waitFor(GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                    tree.addAll(process.descendants().toList());
                    process.destroyForcibly();
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                interrupted = true;
                tree.addAll(process.descendants().toList());
                process.destroyForcibly();
            }
            tree.addAll(process.descendants().toList());
            tree.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            if (!interrupted) {
                try {
                    process.waitFor(GRACE.toMillis(), TimeUnit.MILLISECONDS);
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
    }

    private static final class BoundedCollector implements Runnable {

        private final InputStream source;
        private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        private final AtomicReference<@Nullable IOException> failure = new AtomicReference<>();

        BoundedCollector(InputStream source) {
            this.source = source;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[DRAIN_CHUNK_BYTES];
            int retained = 0;
            try (InputStream in = source) {
                while (true) {
                    int read = in.read(buffer);
                    if (read < 0) {
                        break;
                    }
                    if (read == 0) {
                        continue;
                    }
                    if (retained < MAX_OUTPUT_BYTES) {
                        int keep = Math.min(read, MAX_OUTPUT_BYTES - retained);
                        captured.write(buffer, 0, keep);
                        retained += keep;
                    }
                }
            } catch (IOException readError) {
                failure.set(readError);
            }
        }

        @Nullable IOException failure() {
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
