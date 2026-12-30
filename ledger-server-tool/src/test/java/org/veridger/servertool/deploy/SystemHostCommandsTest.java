// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

@VeridgerKind("UNIT")
class SystemHostCommandsTest {

    private final SystemHostCommands commands = new SystemHostCommands(new HostCommandThreads().hostCommandExecutor());

    private static String javaExecutable() {
        return ProcessHandle.current().info().command().orElseThrow();
    }

    private static List<String> childCommand(String mode, String... extra) {
        String classpath = System.getProperty("java.class.path");
        var args = new java.util.ArrayList<>(List.of(javaExecutable(), "-cp", classpath, SampleChild.class.getName(), mode));
        args.addAll(List.of(extra));
        return args;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7417")
    @Test
    @DisplayName("captures stdout, stderr and exit code for normal and failing child processes")
    void capturesStreamsAndExitCodes(@TempDir Path temp) throws IOException, InterruptedException {
        CommandResult ok = commands.run(CommandSpec.forJava(
                childCommand("echo"), temp, Waits.STUCK, 4096));
        assertThat(ok.succeeded()).isTrue();
        assertThat(ok.timedOut()).isFalse();
        assertThat(ok.exitCode()).isZero();
        assertThat(ok.stdout()).isEqualTo("stdout-line");
        assertThat(ok.stderr()).isEqualTo("stderr-line");

        CommandResult fail = commands.run(CommandSpec.forJava(
                childCommand("fail"), temp, Waits.STUCK, 4096));
        assertThat(fail.succeeded()).isFalse();
        assertThat(fail.timedOut()).isFalse();
        assertThat(fail.exitCode()).isEqualTo(7);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7418")
    @Test
    @DisplayName("truncates output strictly at maxOutputBytes while draining remaining bytes")
    void truncatesBoundedOutput(@TempDir Path temp) throws IOException, InterruptedException {
        CommandResult bounded = commands.run(CommandSpec.forJava(
                childCommand("flood"), temp, Waits.STUCK, 32));
        assertThat(bounded.succeeded()).isTrue();
        assertThat(bounded.stdout().getBytes(StandardCharsets.UTF_8)).hasSize(32);

        CommandResult discarded = commands.run(CommandSpec.forJava(
                childCommand("flood"), temp, Waits.STUCK, 0));
        assertThat(discarded.succeeded()).isTrue();
        assertThat(discarded.stdout()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7419")
    @Test
    @DisplayName("captures large concurrent stdout and stderr floods without corruption or race")
    void handlesConcurrentLargeStdoutAndStderrFlood(@TempDir Path temp) throws IOException, InterruptedException {
        CommandResult result = commands.run(CommandSpec.forJava(
                childCommand("flood-both"), temp, Duration.ofSeconds(60), 65_536));
        assertThat(result.succeeded())
                .as("exitCode=%d timedOut=%s", result.exitCode(), result.timedOut())
                .isTrue();
        assertThat(result.stdout()).hasSize(65_536).isEqualTo("O".repeat(65_536));
        assertThat(result.stderr()).hasSize(65_536).isEqualTo("E".repeat(65_536));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7421")
    @Test
    @DisplayName("cancels and closes stuck drainers after grace while preserving primary exception and isolating buffers")
    void cancelsAndClosesStuckStreamsAfterGraceWithoutRace() {
        BlockingInputStream stdoutStream = new BlockingInputStream();
        BlockingInputStream stderrStream = new BlockingInputStream();
        IOException primary = new IOException("primary failure");
        SystemHostCommands.DrainTask stdout = commands.startDrainer("test-stdout", stdoutStream, 4096);
        SystemHostCommands.DrainTask stderr = commands.startDrainer("test-stderr", stderrStream, 4096);

        SystemHostCommands.finishDrainers(stdout, stderr, Duration.ofMillis(50), primary);

        assertThat(stdoutStream.closed.get()).isTrue();
        assertThat(stderrStream.closed.get()).isTrue();
        assertThat(stdout.output().isCancelled()).isTrue();
        assertThat(stderr.output().isCancelled()).isTrue();
        assertThat(SystemHostCommands.decodeDone(stdout.output())).isEmpty();
        assertThat(SystemHostCommands.decodeDone(stderr.output())).isEmpty();
        assertThat(primary.getSuppressed()).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7422")
    @Test
    @DisplayName("strips inherited environment prefixes case-insensitively and applies overrides")
    void sanitizesEnvironmentCaseInsensitively(@TempDir Path temp) throws IOException, InterruptedException {
        CommandSpec spec = new CommandSpec(
                childCommand("env", "VERIDGER_TEST_OVERRIDE"),
                temp,
                Map.of("VERIDGER_TEST_OVERRIDE", "override-value"),
                Set.of("path"),
                Waits.STUCK,
                4096,
                null,
                null);
        CommandResult result = commands.run(spec);
        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout()).isEqualTo("pathCount=0;override=override-value");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7423")
    @Test
    @DisplayName("redirects merged output to logFile and reads standard input from stdinFile")
    void redirectsLogAndStdinFiles(@TempDir Path temp) throws IOException, InterruptedException {
        Path logFile = temp.resolve("child.log");
        Path stdinFile = Files.writeString(temp.resolve("input.txt"), "secret-input");
        CommandSpec spec = CommandSpec.forMigration(
                childCommand("stdin"), temp, stdinFile, Waits.STUCK, 4096, logFile);
        CommandResult result = commands.run(spec);
        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout()).isEmpty();
        assertThat(result.stderr()).isEmpty();
        assertThat(Files.readString(logFile, StandardCharsets.UTF_8)).contains("secret-input").contains("stderr-stdin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7424")
    @Test
    @DisplayName("terminates child and descendant processes when timeout expires")
    void terminatesProcessTreeOnTimeout(@TempDir Path temp) throws IOException, InterruptedException {
        Path grandchildPidFile = temp.resolve("grandchild.pid");
        CommandResult result = commands.run(
                CommandSpec.forJava(childCommand("spawn-and-hang", grandchildPidFile.toString()), temp,
                        Waits.STUCK, 4096),
                (_, _) -> {
                    Waits.untilOrFail("grandchild pid file", Waits.STUCK,
                            () -> Files.isRegularFile(grandchildPidFile) && Files.size(grandchildPidFile) > 0);
                    return false;
                });
        assertThat(result.timedOut()).isTrue();
        assertThat(result.succeeded()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(grandchildPidFile).isRegularFile();
        long pid = Long.parseLong(Files.readString(grandchildPidFile, StandardCharsets.UTF_8).strip());
        var grandchild = ProcessHandle.of(pid);
        if (grandchild.isPresent()) {
            CompletableFuture<ProcessHandle> exited = grandchild.orElseThrow().onExit();
            exited.orTimeout(Waits.STUCK.toSeconds(), TimeUnit.SECONDS).join();
            assertThat(grandchild.orElseThrow().isAlive()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7425")
    @Test
    @DisplayName("CommandSpec rejects invalid arguments, environment names, timeout and maxOutputBytes")
    void validatesCommandSpec(@TempDir Path temp) {
        assertThatThrownBy(() -> CommandSpec.forJava(List.of(), temp, Duration.ofSeconds(1), 10))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("arguments must not be empty");
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("   "), temp, Duration.ofSeconds(1), 10))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("executable argument must not be blank");
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("java", "a\0b"), temp, Duration.ofSeconds(1), 10))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("command argument must not contain NUL");
        assertThatThrownBy(() -> new CommandSpec(List.of("java"), temp, Map.of("A=B", "1"), Set.of(),
                Duration.ofSeconds(1), 10, null, null)).isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("environment variable name is invalid");
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("java"), temp, Duration.ZERO, 10))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("timeout");
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("java"), temp, Duration.ofSeconds(1), -1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxOutputBytes");
        assertThatThrownBy(() -> new CommandSpec(List.of("java"), temp, Map.of("Mode", "1", "MODE", "2"), Set.of(),
                Duration.ofSeconds(1), 10, null, null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("environment variable is given twice in different case: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7426")
    @Test
    @DisplayName("a standard input that cannot be closed fails the run with that failure, and the child is ended")
    void aStandardInputThatCannotBeClosedEndsTheChild(@TempDir Path temp) throws IOException {
        try (ChildProcesses children = new ChildProcesses()) {
            Process child = children.start(new ProcessBuilder(childCommand("hang")).directory(temp.toFile()));
            IOException closeFailure = new IOException("close failure");
            assertThatThrownBy(() -> SystemHostCommands.awaitExit(new UnclosableInput(child, closeFailure),
                    Duration.ofSeconds(30), true, Process::waitFor)).isSameAs(closeFailure);
            assertThat(child.isAlive()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7427")
    @Test
    @DisplayName("a failure of the wait that is no I/O failure ends the child as well and stays the failure")
    void anUncheckedFailureOfTheWaitEndsTheChild(@TempDir Path temp) throws IOException {
        try (ChildProcesses children = new ChildProcesses()) {
            Process child = children.start(new ProcessBuilder(childCommand("hang")).directory(temp.toFile()));
            IllegalStateException waitFailure = new IllegalStateException("wait failure");
            assertThatThrownBy(() -> SystemHostCommands.awaitExit(child, Duration.ofSeconds(30), true, (_, _) -> {
                throw waitFailure;
            })).isSameAs(waitFailure);
            assertThat(child.isAlive()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8355")
    @Test
    @DisplayName("an Error of the wait ends the child as well and stays the failure")
    void anErrorOfTheWaitEndsTheChild(@TempDir Path temp) throws IOException {
        try (ChildProcesses children = new ChildProcesses()) {
            Process child = children.start(new ProcessBuilder(childCommand("hang")).directory(temp.toFile()));
            LinkageError waitFailure = new LinkageError("wait failure");
            assertThatThrownBy(() -> SystemHostCommands.awaitExit(child, Duration.ofSeconds(30), true, (_, _) -> {
                throw waitFailure;
            })).isSameAs(waitFailure);
            assertThat(child.isAlive()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8356")
    @Test
    @DisplayName("a child without a standard input file finds its standard input at its end and finishes, captured and logged")
    void aChildWithoutAnInputFileReadsTheEnd(@TempDir Path temp) throws IOException, InterruptedException {
        CommandResult captured = commands.run(CommandSpec.forJava(childCommand("stdin"), temp, Duration.ofSeconds(30), 4096));
        assertThat(captured.succeeded()).isTrue();
        assertThat(captured.stdout()).isEmpty();
        assertThat(captured.stderr()).isEqualTo("stderr-stdin");

        Path logFile = temp.resolve("child.log");
        CommandResult logged = commands.run(new CommandSpec(childCommand("stdin"), temp, Map.of(),
                CommandSpec.JAVA_OPTION_PREFIXES, Duration.ofSeconds(30), 4096, logFile, null));
        assertThat(logged.succeeded()).isTrue();
        assertThat(Files.readString(logFile, StandardCharsets.UTF_8)).isEqualTo("stderr-stdin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7428")
    @Test
    @DisplayName("when both streams of a child cannot be read, the failure of the standard output carries the one of the error output")
    void bothDrainFailuresAreReported() {
        IOException stdout = new IOException("stdout failure");
        IOException stderr = new IOException("stderr failure");
        assertThat(SystemHostCommands.drainFailure(stdout, stderr)).isSameAs(stdout);
        assertThat(stdout.getSuppressed()).containsExactly(stderr);
        assertThat(SystemHostCommands.drainFailure(null, stderr)).isSameAs(stderr);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD01")
    @Test
    @DisplayName("an interrupt while an ended command takes its grace kills it at once, without a second wait for the grace, and is kept")
    void anInterruptEndsTheGraceAtOnce() throws InterruptedException {
        List<String> calls = new ArrayList<>();
        Process process = mock(Process.class);
        ProcessHandle handle = running(1);
        when(process.toHandle()).thenReturn(handle);
        when(process.waitFor(anyLong(), any())).thenAnswer(_ -> {
            calls.add("wait");
            if (calls.size() == 2) {
                throw new InterruptedException("asked to stop");
            }
            return true;
        });
        doAnswer(_ -> {
            calls.add("ask");
            return null;
        }).when(process).destroy();
        when(process.destroyForcibly()).thenAnswer(_ -> {
            calls.add("kill");
            handle.destroyForcibly();
            return process;
        });

        SystemHostCommands.endProcessTree(process);

        assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
        assertThat(calls).as("asked, the wait that is interrupted, killed, and waited for until it is gone")
                .containsExactly("ask", "wait", "kill", "wait");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD02")
    @Test
    @DisplayName("a process that a child starts while it is ended is ended too, although the command no longer leads to it")
    void aProcessStartedWhileItsParentIsEndedIsEnded() throws InterruptedException {
        ProcessHandle root = running(1);
        ProcessHandle child = running(2);
        ProcessHandle late = running(3);
        AtomicBoolean started = new AtomicBoolean();
        // as the system lists them: an ended process no longer leads to what its own child started, its own parent id does
        when(root.descendants()).thenAnswer(_ -> Stream.of(child).filter(ProcessHandle::isAlive));
        when(child.descendants()).thenAnswer(_ -> Stream.of(late).filter(_ -> started.get()).filter(ProcessHandle::isAlive));
        when(child.destroy()).thenAnswer(_ -> {
            started.set(true);
            return child.destroyForcibly();
        });
        Process process = mock(Process.class);
        when(process.toHandle()).thenReturn(root);
        when(process.descendants()).thenAnswer(_ -> root.descendants());
        when(process.waitFor(any(Duration.class))).thenReturn(true);
        when(process.waitFor(anyLong(), any())).thenReturn(true);
        doAnswer(_ -> root.destroyForcibly()).when(process).destroy();
        when(process.destroyForcibly()).thenAnswer(_ -> {
            root.destroyForcibly();
            return process;
        });

        SystemHostCommands.endProcessTree(process);

        assertThat(started).isTrue();
        assertThat(late.isAlive()).as("started while its parent was ended").isFalse();
    }

    /** A process that runs until it is killed; all of them started at the same moment. */
    private static ProcessHandle running(long number) {
        ProcessHandle handle = mock(ProcessHandle.class);
        ProcessHandle.Info info = mock(ProcessHandle.Info.class);
        CompletableFuture<ProcessHandle> exit = new CompletableFuture<>();
        when(info.startInstant()).thenReturn(Optional.of(Instant.parse("2000-01-01T00:00:00Z")));
        when(info.command()).thenReturn(Optional.empty());
        when(handle.info()).thenReturn(info);
        // ids above any that a system gives, so that no real process is meant
        when(handle.pid()).thenReturn(Long.MAX_VALUE - number);
        when(handle.parent()).thenReturn(Optional.empty());
        when(handle.descendants()).thenAnswer(_ -> Stream.empty());
        when(handle.onExit()).thenAnswer(_ -> exit.thenApply(ended -> ended));
        when(handle.isAlive()).thenAnswer(_ -> !exit.isDone());
        when(handle.destroyForcibly()).thenAnswer(_ -> exit.complete(handle));
        return handle;
    }

    /** The child, except that its standard input fails to close. */
    @RequiredArgsConstructor
    private static final class UnclosableInput extends Process {

        private final Process child;
        private final IOException closeFailure;

        @Override
        public OutputStream getOutputStream() {
            return new FilterOutputStream(child.getOutputStream()) {
                @Override
                public void close() throws IOException {
                    throw closeFailure;
                }
            };
        }

        @Override
        public InputStream getInputStream() {
            return child.getInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return child.getErrorStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            return child.waitFor();
        }

        /** The wait of the process itself: the inherited one asks for the exit code, which is there before the process ended. */
        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            return child.waitFor(timeout, unit);
        }

        @Override
        public int exitValue() {
            return child.exitValue();
        }

        @Override
        public void destroy() {
            child.destroy();
        }

        @Override
        public ProcessHandle toHandle() {
            return child.toHandle();
        }
    }

    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class SampleChild {

        @FunctionalInterface
        private interface ChildMode {
            void run(String[] args) throws IOException, InterruptedException;
        }

        private static final Map<String, ChildMode> MODES = Map.of(
                "echo", ignored -> {
                    System.out.print("stdout-line");
                    System.err.print("stderr-line");
                },
                "fail", ignored -> System.exit(7),
                "flood", ignored -> {
                    String block = "X".repeat(1024);
                    for (int i = 0; i < 128; i++) {
                        System.out.print(block);
                    }
                    // a reader that has gone away is an error for a program that checks its output
                    if (System.out.checkError()) {
                        System.exit(3);
                    }
                },
                "flood-both", ignored -> {
                    Thread stderrWriter = Thread.ofPlatform().start(() -> {
                        String errBlock = "E".repeat(1024);
                        for (int i = 0; i < 256; i++) {
                            System.err.print(errBlock);
                        }
                        System.err.flush();
                    });
                    String outBlock = "O".repeat(1024);
                    for (int i = 0; i < 256; i++) {
                        System.out.print(outBlock);
                    }
                    System.out.flush();
                    stderrWriter.join();
                },
                "env", args -> {
                    long pathCount = System.getenv().keySet().stream()
                            .filter(key -> key.toUpperCase(java.util.Locale.ROOT).startsWith("PATH"))
                            .count();
                    System.out.print("pathCount=" + pathCount + ";override=" + System.getenv(args[1]));
                },
                "stdin", ignored -> {
                    StringBuilder buffer = new StringBuilder();
                    try (var reader = new InputStreamReader(System.in, StandardCharsets.UTF_8)) {
                        char[] chunk = new char[1024];
                        int read;
                        while ((read = reader.read(chunk)) >= 0) {
                            buffer.append(chunk, 0, read);
                        }
                    }
                    String input = buffer.toString();
                    System.out.print(input);
                    System.err.print("stderr-stdin");
                },
                "spawn-and-hang", args -> {
                    Path pidFile = Path.of(args[1]);
                    Process grandchild = new ProcessBuilder(
                            ProcessHandle.current().info().command().orElseThrow(),
                            "-cp", System.getProperty("java.class.path"),
                            SampleChild.class.getName(), "hang")
                            .start();
                    Path tmpPid = pidFile.resolveSibling(pidFile.getFileName() + ".tmp");
                    Files.writeString(tmpPid, Long.toString(grandchild.pid()), StandardCharsets.UTF_8);
                    Files.move(tmpPid, pidFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    new CountDownLatch(1).await();
                },
                "hang", ignored -> new CountDownLatch(1).await());

        static void main(String[] args) throws IOException, InterruptedException {
            ChildMode mode = MODES.get(args[0]);
            if (mode != null) {
                mode.run(args);
            }
        }
    }

    private static final class BlockingInputStream extends InputStream {

        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public int read() {
            return read(new byte[1], 0, 1);
        }

        @Override
        public int read(byte[] b, int off, int len) {
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return -1;
            }
            b[off] = 'Z';
            return 1;
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            release.countDown();
            throw new IOException("close failure");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8103")
    @Test
    @DisplayName("a program of the updater gets no variable that puts code into it, in any case of its name; the library path of the operator stays, and a value that is given stands for the one of the caller")
    void variablesThatInjectCodeAreTakenOut() {
        Map<String, String> caller = Map.of("LD_PRELOAD", "a.so", "ld_audit", "b.so", "DYLD_INSERT_LIBRARIES", "c.dylib",
                "ClassPath", "d.jar", "JAVA_TOOL_OPTIONS", "-javaagent:e.jar", "LEDGER_X", "f", "Path", "/bin",
                "LD_LIBRARY_PATH", "/pg/lib");
        Map<String, String> migration = new HashMap<>(caller);
        Map<String, String> program = new HashMap<>(caller);

        SystemHostCommands.sanitizeEnvironment(migration, CommandSpec.MIGRATION_STRIPPED_PREFIXES, Map.of("PATH", "/usr/bin"));
        SystemHostCommands.sanitizeEnvironment(program, CommandSpec.INJECTION_PREFIXES, Map.of());

        assertThat(migration).containsOnly(Map.entry("PATH", "/usr/bin"), Map.entry("LD_LIBRARY_PATH", "/pg/lib"));
        assertThat(program).containsOnlyKeys("ClassPath", "JAVA_TOOL_OPTIONS", "LEDGER_X", "Path", "LD_LIBRARY_PATH");
    }
}
