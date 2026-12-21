// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.deploy.HostCommands.CommandResult;
import org.veridger.cli.deploy.HostCommands.CommandSpec;
import org.veridger.testing.Waits;

class SystemHostCommandsTest {

    private final SystemHostCommands commands = new SystemHostCommands();

    private static String javaExecutable() {
        return ProcessHandle.current().info().command().orElseThrow();
    }

    private static List<String> childCommand(String mode, String... extra) {
        String classpath = System.getProperty("java.class.path");
        var args = new java.util.ArrayList<>(List.of(javaExecutable(), "-cp", classpath, SampleChild.class.getName(), mode));
        args.addAll(List.of(extra));
        return args;
    }

    @Test
    @DisplayName("captures stdout, stderr and exit code for normal and failing child processes")
    void capturesStreamsAndExitCodes(@TempDir Path temp) throws IOException, InterruptedException {
        CommandResult ok = commands.run(CommandSpec.forJava(
                childCommand("echo"), temp, Duration.ofSeconds(15), 4096));
        assertThat(ok.succeeded()).isTrue();
        assertThat(ok.timedOut()).isFalse();
        assertThat(ok.exitCode()).isZero();
        assertThat(ok.stdout()).isEqualTo("stdout-line");
        assertThat(ok.stderr()).isEqualTo("stderr-line");

        CommandResult fail = commands.run(CommandSpec.forJava(
                childCommand("fail"), temp, Duration.ofSeconds(15), 4096));
        assertThat(fail.succeeded()).isFalse();
        assertThat(fail.timedOut()).isFalse();
        assertThat(fail.exitCode()).isEqualTo(7);
    }

    @Test
    @DisplayName("truncates output strictly at maxOutputBytes while draining remaining bytes")
    void truncatesBoundedOutput(@TempDir Path temp) throws IOException, InterruptedException {
        CommandResult bounded = commands.run(CommandSpec.forJava(
                childCommand("flood"), temp, Duration.ofSeconds(15), 32));
        assertThat(bounded.succeeded()).isTrue();
        assertThat(bounded.stdout().getBytes(StandardCharsets.UTF_8)).hasSize(32);

        CommandResult discarded = commands.run(CommandSpec.forJava(
                childCommand("flood"), temp, Duration.ofSeconds(15), 0));
        assertThat(discarded.succeeded()).isTrue();
        assertThat(discarded.stdout()).isEmpty();
    }

    @Test
    @DisplayName("strips inherited environment prefixes case-insensitively and applies overrides")
    void sanitizesEnvironmentCaseInsensitively(@TempDir Path temp) throws IOException, InterruptedException {
        CommandSpec spec = new CommandSpec(
                childCommand("env", "VERIDGER_TEST_OVERRIDE"),
                temp,
                Map.of("VERIDGER_TEST_OVERRIDE", "override-value"),
                Set.of("path"),
                Duration.ofSeconds(15),
                4096,
                null,
                null);
        CommandResult result = commands.run(spec);
        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout()).isEqualTo("pathCount=0;override=override-value");
    }

    @Test
    @DisplayName("redirects merged output to logFile and reads standard input from stdinFile")
    void redirectsLogAndStdinFiles(@TempDir Path temp) throws IOException, InterruptedException {
        Path logFile = temp.resolve("child.log");
        Path stdinFile = Files.writeString(temp.resolve("input.txt"), "secret-input");
        CommandSpec spec = CommandSpec.forMigration(
                childCommand("stdin"), temp, stdinFile, Duration.ofSeconds(15), 4096, logFile);
        CommandResult result = commands.run(spec);
        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout()).isEmpty();
        assertThat(result.stderr()).isEmpty();
        assertThat(Files.readString(logFile, StandardCharsets.UTF_8)).contains("secret-input").contains("stderr-stdin");
    }

    @Test
    @DisplayName("terminates child and descendant processes when timeout expires")
    void terminatesProcessTreeOnTimeout(@TempDir Path temp) throws IOException, InterruptedException {
        Path grandchildPidFile = temp.resolve("grandchild.pid");
        SystemHostCommands timeoutCommands = new SystemHostCommands((running, limit) -> {
            Waits.untilOrFail("grandchild pid file", Duration.ofSeconds(15),
                    () -> Files.isRegularFile(grandchildPidFile) && Files.size(grandchildPidFile) > 0);
            return false;
        });
        CommandResult result = timeoutCommands.run(CommandSpec.forJava(
                childCommand("spawn-and-hang", grandchildPidFile.toString()), temp, Duration.ofSeconds(15), 4096));
        assertThat(result.timedOut()).isTrue();
        assertThat(result.succeeded()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(grandchildPidFile).isRegularFile();
        long pid = Long.parseLong(Files.readString(grandchildPidFile, StandardCharsets.UTF_8).strip());
        var grandchild = ProcessHandle.of(pid);
        if (grandchild.isPresent()) {
            CompletableFuture<ProcessHandle> exited = grandchild.orElseThrow().onExit();
            exited.orTimeout(5, TimeUnit.SECONDS).join();
            assertThat(grandchild.orElseThrow().isAlive()).isFalse();
        }
    }

    @Test
    @DisplayName("CommandSpec rejects invalid arguments, environment names, timeout and maxOutputBytes")
    void validatesCommandSpec(@TempDir Path temp) {
        assertThatThrownBy(() -> CommandSpec.forJava(List.of(), temp, Duration.ofSeconds(1), 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("   "), temp, Duration.ofSeconds(1), 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("java", "a\0b"), temp, Duration.ofSeconds(1), 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CommandSpec(List.of("java"), temp, Map.of("A=B", "1"), Set.of(),
                Duration.ofSeconds(1), 10, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("java"), temp, Duration.ZERO, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommandSpec.forJava(List.of("java"), temp, Duration.ofSeconds(1), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public static final class SampleChild {

        private SampleChild() {
        }

        public static void main(String[] args) throws IOException, InterruptedException {
            String mode = args[0];
            if ("echo".equals(mode)) {
                System.out.print("stdout-line");
                System.err.print("stderr-line");
            } else if ("fail".equals(mode)) {
                System.exit(7);
            } else if ("flood".equals(mode)) {
                String block = "X".repeat(1024);
                for (int i = 0; i < 128; i++) {
                    System.out.print(block);
                }
            } else if ("env".equals(mode)) {
                long pathCount = System.getenv().keySet().stream()
                        .filter(key -> key.toUpperCase(java.util.Locale.ROOT).startsWith("PATH"))
                        .count();
                System.out.print("pathCount=" + pathCount + ";override=" + System.getenv(args[1]));
            } else if ("stdin".equals(mode)) {
                StringBuilder buffer = new StringBuilder();
                try (var reader = new InputStreamReader(System.in, StandardCharsets.UTF_8)) {
                    char[] chunk = new char[1024];
                    int read;
                    while ((read = reader.read(chunk)) >= 0) {
                        buffer.append(chunk, 0, read);
                    }
                }
                String input = buffer.toString();
                System.out.println(input);
                System.err.println("stderr-stdin");
            } else if ("spawn-and-hang".equals(mode)) {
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
            } else if ("hang".equals(mode)) {
                new CountDownLatch(1).await();
            }
        }
    }
}
