// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.util.backoff.FixedBackOff;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PrivateTemp;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ProgramOutput;

/**
 * {@link HookAutostart} boundary that detects an available user scheduler executable ({@code schtasks.exe},
 * {@code systemctl}, or {@code launchctl}) by capability probing and invokes it through {@link ProcessBuilder} with
 * list-only arguments, bounded output draining, and process-tree termination on timeout or interruption.
 */
@Slf4j
public final class SystemHookAutostart implements HookAutostart {
    private static final String SCHTASKS_EXECUTABLE = "schtasks.exe";
    private static final String SYSTEMCTL_EXECUTABLE = "systemctl";
    private static final String LAUNCHCTL_EXECUTABLE = "launchctl";
    private static final char BYTE_ORDER_MARK = '\uFEFF';
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration GRACE = Duration.ofSeconds(5);

    /** How often the input of an ended command is tried again while a descendant still closes it. */
    private static final Duration RELEASE_POLL = Duration.ofMillis(50);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(10);
    private static final int DRAIN_CHUNK_BYTES = 4096;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    /** More than a pipe of any supported system holds. */
    private static final long MAX_PIPE_BYTES = 4L * 1024 * 1024;

    private final ResolvedScheduler scheduler;
    private final CommandRunner runner;

    /** Probes the given directories for scheduler executables and executes commands via {@link ProcessBuilder}. */
    public static SystemHookAutostart create(List<Path> searchDirectories) {
        return new SystemHookAutostart(directoryLocator(searchDirectories), new ProcessCommandRunner());
    }

    /** Probes with {@code locator} for a scheduler executable, whose commands {@code runner} executes. */
    SystemHookAutostart(ExecutableLocator locator, CommandRunner runner) {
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
        if (active.kind() == SchedulerKind.SCHTASKS) {
            registerWindowsTask(exe, entry);
            return;
        }
        List<String> command = switch (active.kind()) {
            case SYSTEMD_USER -> {
                CommandOutput reload = runner.run(
                        List.of(exe.toString(), "--user", "daemon-reload"), DEFAULT_TIMEOUT);
                requireSucceeded(reload, "autostart daemon-reload");
                yield List.of(exe.toString(), "--user", "enable", "--now", serviceUnit(entry.name()));
            }
            case LAUNCHD -> List.of(exe.toString(), "load", "-w", launchdFile(entry).toString());
            case SCHTASKS, NONE -> throw unsupported();
        };
        CommandOutput output = runner.run(command, DEFAULT_TIMEOUT);
        requireSucceeded(output, "autostart register");
    }

    /** Registers the task from a file: only there the logon can be that of one user, which a user may register without elevation. */
    private void registerWindowsTask(Path exe, AutostartEntry entry) throws IOException, InterruptedException {
        String user = ProcessAccount.name()
                .orElseThrow(() -> new IOException("the account of this process is not known"));
        Path folder = PrivateTemp.directory("veridger-hook-");
        Path definition = folder.resolve("task.xml");
        try {
            Files.writeString(definition, BYTE_ORDER_MARK + HookAutostartFiles.renderWindowsTask(entry, user),
                    StandardCharsets.UTF_16LE, StandardOpenOption.CREATE_NEW);
            CommandOutput output = runner.run(List.of(exe.toString(), "/Create", "/F", "/TN", entry.name(),
                    "/XML", definition.toString()), DEFAULT_TIMEOUT);
            requireSucceeded(output, "autostart register");
        } finally {
            ProcessCommandRunner.delete(definition, folder);
        }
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

    private static String serviceUnit(String name) {
        return name + ".service";
    }

    /** The file of a launchd entry. launchctl knows no "--", so a relative name with a dash in front would be read as an option. */
    private static Path launchdFile(AutostartEntry entry) {
        Path file = entry.definitionFile();
        if (file == null || !file.isAbsolute()) {
            throw new IllegalArgumentException("launchd registration requires an absolute definitionFile");
        }
        return file;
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
        return runSmokeCommand(command, eventJson, timeout, RunResources.OF_THE_PROGRAM);
    }

    /** As {@link #runSmokeCommand(List, String, Duration)}, with what the run takes of this program. */
    static HookInstallEnvironment.SmokeResult runSmokeCommand(List<String> command, String eventJson, Duration timeout,
            RunResources resources) throws IOException, InterruptedException {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(eventJson, "eventJson");
        Objects.requireNonNull(timeout, "timeout");
        return ProcessCommandRunner.runSeparate(command, eventJson, timeout, resources);
    }

    /** What a run of a command takes of this program: the folder that holds its input, and the threads that read its outputs. */
    record RunResources(InputFolder inputFolder, ThreadFactory readers) {

        static final RunResources OF_THE_PROGRAM = new RunResources(() -> PrivateTemp.directory("veridger-hook-"),
                Thread.ofPlatform().daemon().factory());
    }

    /** Makes the private folder of one input. */
    @FunctionalInterface
    interface InputFolder {
        Path create() throws IOException;
    }

    private static final class ProcessCommandRunner implements CommandRunner {

        @Override
        public CommandOutput run(List<String> command, Duration timeout) throws IOException, InterruptedException {
            return run(command, timeout, null);
        }

        static CommandOutput run(List<String> command, Duration timeout, @Nullable String stdinText)
                throws IOException, InterruptedException {
            Captured captured = capture(new ProcessBuilder(command).redirectErrorStream(true), timeout, stdinText,
                    RunResources.OF_THE_PROGRAM);
            return new CommandOutput(captured.exitCode(), captured.stdout(), captured.timedOut());
        }

        static HookInstallEnvironment.SmokeResult runSeparate(List<String> command, String stdinText, Duration timeout,
                RunResources resources) throws IOException, InterruptedException {
            Captured captured = capture(new ProcessBuilder(command), timeout, stdinText, resources);
            String errText = captured.timedOut() ? "smoke command timed out" : captured.stderr();
            return new HookInstallEnvironment.SmokeResult(captured.exitCode(), captured.stdout(), errText);
        }

        private record Captured(int exitCode, String stdout, String stderr, boolean timedOut) {
        }

        /**
         * Runs one process with its input from a file. A pipe would need a thread that fills it, and nothing can end that thread
         * while a process that outlives the command keeps the pipe open without reading it.
         */
        private static Captured capture(ProcessBuilder builder, Duration timeout, @Nullable String stdinText,
                RunResources resources) throws IOException, InterruptedException {
            if (stdinText == null) {
                return capture(builder, timeout, resources.readers());
            }
            Path folder = resources.inputFolder().create();
            Path input = folder.resolve("stdin");
            try {
                Files.writeString(input, stdinText, StandardOpenOption.CREATE_NEW);
                return capture(builder.redirectInput(input.toFile()), timeout, resources.readers(), input);
            } finally {
                delete(input, folder);
            }
        }

        /**
         * Lets go of the input of a command that is over: empties it, and when the command and its descendants were ended, waits
         * until it can be deleted, at most {@link #GRACE}. A descendant counts as ended once it has its exit code, but on Windows
         * that code is set while the process still closes its handles, before the process is signaled ({@code ProcessHandle.onExit}
         * returns as soon as the code is there, where {@link Process#waitFor} waits for the signal), so the input it inherited may
         * stay open a little longer. A command that ended by itself is not waited for: what outlives it keeps the input open.
         */
        private static void release(Path input, boolean ended) {
            empty(input);
            if (!ended) {
                return;
            }
            RetryTemplate discards = new RetryTemplate(RetryPolicy.builder()
                    .backOff(new FixedBackOff(RELEASE_POLL.toMillis(), GRACE.dividedBy(RELEASE_POLL) - 1))
                    .includes(IOException.class)
                    .build());
            try {
                discards.execute(() -> {
                    PinnedDirectory.discard(input);
                    return input;
                });
            } catch (RetryException stillOpen) {
                // the input stays behind, emptied; an interrupt ends the tries too and stays set
                LOG.debug("the input of an ended command is still open: {}", input, stillOpen);
            }
        }

        /**
         * Empties the input of an ended command. A process that outlives the command may keep the file open, so that Windows
         * does not let it be deleted: it then stays behind without the text.
         */
        private static void empty(Path input) {
            try {
                Files.write(input, new byte[0], StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException neverWritten) {
                LOG.debug("there is no input of a command to empty: {}", input, neverWritten);
            } catch (IOException refused) {
                LOG.warn("the input of an ended command cannot be emptied: {}", input, refused);
            }
        }

        /** Deletes the paths; one that is still in use is only told, because the outcome of the command counts. */
        private static void delete(Path... paths) {
            for (Path path : paths) {
                try {
                    PinnedDirectory.discard(path);
                } catch (IOException inUse) {
                    LOG.warn("a temporary path of an ended command is left behind: {}", path, inUse);
                }
            }
        }

        /** Runs one process to its end or to the time limit; nothing of it, and no reader of its output, is left behind. */
        private static Captured capture(ProcessBuilder builder, Duration timeout, ThreadFactory readers)
                throws IOException, InterruptedException {
            return capture(builder, timeout, readers, null);
        }

        /** As {@link #capture(ProcessBuilder, Duration, ThreadFactory)}; {@code input} is the file of its input, if any. */
        private static Captured capture(ProcessBuilder builder, Duration timeout, ThreadFactory readers, @Nullable Path input)
                throws IOException, InterruptedException {
            Process process = builder.start();
            BoundedCollector stdout = new BoundedCollector("hook-command-stdout", process.getInputStream(), readers);
            BoundedCollector stderr = new BoundedCollector("hook-command-stderr", process.getErrorStream(), readers);
            boolean exited = false;
            try {
                // a thread that the machine cannot give ends the command like every other failure
                stdout.start();
                stderr.start();
                process.getOutputStream().close();
                // the wait of a Process ends when the process is gone with its handles, on Windows too, so its input can go then
                exited = process.waitFor(timeout);
            } finally {
                if (!exited) {
                    endProcessTree(process);
                }
                stdout.finish();
                stderr.finish();
                if (input != null) {
                    release(input, !exited);
                }
            }
            if (!exited) {
                return new Captured(-1, stdout.text(), stderr.text(), true);
            }
            stdout.requireRead();
            stderr.requireRead();
            return new Captured(process.exitValue(), stdout.text(), stderr.text(), false);
        }

        /**
         * Ends the process and its descendants, by force after {@link #GRACE} or an interrupt, and waits until they are gone and
         * have closed their files.
         */
        private static void endProcessTree(Process process) {
            Set<ProcessHandle> tree = new LinkedHashSet<>();
            tree.add(process.toHandle());
            addDescendants(tree);
            tree.forEach(ProcessHandle::destroy);
            if (outlivesGrace(process, tree)) {
                addDescendants(tree);
                tree.forEach(ProcessHandle::destroyForcibly);
                if (outlivesGrace(process, tree)) {
                    LOG.warn("the processes of an ended command have not all ended and closed their files: {}",
                            tree.stream().map(ProcessHandle::pid).toList());
                }
            }
        }

        private static void addDescendants(Set<ProcessHandle> tree) {
            List.copyOf(tree).forEach(member -> member.descendants().forEach(tree::add));
        }

        /**
         * Whether a process of the tree still runs: the command after {@link #GRACE}, a descendant {@link #GRACE} after the command
         * has ended. The command is waited for until it is gone with its handles; a descendant, which has no {@link Process}, until
         * it has its exit code. An interrupt ends the wait and stays set for the caller.
         */
        private static boolean outlivesGrace(Process command, Set<ProcessHandle> tree) {
            try {
                if (!command.waitFor(GRACE)) {
                    return true;
                }
                CompletableFuture<?>[] exits = tree.stream().filter(member -> member.pid() != command.pid())
                        .map(ProcessHandle::onExit).toArray(CompletableFuture<?>[]::new);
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

        private BoundedCollector(String name, InputStream source, ThreadFactory readers) {
            this.source = source;
            this.reader = readers.newThread(this);
            reader.setName(name);
        }

        void start() {
            reader.start();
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
                Thread.currentThread().interrupt();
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

        /**
         * Tells the reader that the command ended and waits for the rest of its output; an interrupt ends the wait and stays set.
         * The output of a reader that was never started is closed here.
         */
        void finish() {
            if (reader.getState() == Thread.State.NEW) {
                close();
                return;
            }
            commandEnded.countDown();
            try {
                if (!reader.join(GRACE)) {
                    LOG.warn("the reader {} of an ended command is still running", reader.getName());
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        }

        private void close() {
            try {
                source.close();
            } catch (IOException notClosed) {
                LOG.warn("an output of an ended command could not be closed: {}", reader.getName(), notClosed);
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
            synchronized (lock) {
                return ProgramOutput.text(captured.toByteArray());
            }
        }
    }
}
