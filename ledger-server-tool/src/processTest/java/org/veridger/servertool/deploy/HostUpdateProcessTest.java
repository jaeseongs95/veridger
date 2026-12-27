// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;

/** The child processes of the host updater run within a time limit; a child of the Java runtime stands in for pg_dump and migrate. */
@VeridgerKind("CLI")
class HostUpdateProcessTest {

    /**
     * The child: {@code ok} and {@code fail} end at once, {@code reads} ends with its standard input, {@code hang} waits,
     * {@code parent} starts a {@code hang} child of its own and waits, {@code stubborn} waits and, asked to end, takes long to do
     * so (its shutdown hook waits). Every child prints its mode and its pid first.
     */
    private static final String CHILD = """
            public class Child {
                public static void main(String[] args) throws Exception {
                    if (args[0].equals("stubborn")) {
                        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                            try {
                                Thread.sleep(600_000);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }));
                    }
                    System.out.println("child " + args[0] + " " + ProcessHandle.current().pid());
                    System.out.flush();
                    if (args[0].equals("parent")) {
                        new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-cp",
                                System.getProperty("java.class.path"), "Child", "hang").inheritIO().start();
                    }
                    if (args[0].equals("reads")) {
                        System.in.readAllBytes();
                        System.exit(0);
                    }
                    if (!args[0].equals("ok") && !args[0].equals("fail")) {
                        Thread.sleep(600_000);
                    }
                    System.exit(args[0].equals("fail") ? 3 : 0);
                }
            }
            """;
    private static final Pattern PID = Pattern.compile("child (\\w+) (\\d+)");

    @TempDir
    static Path classes;

    @TempDir
    Path dir;

    /**
     * The child is compiled here, once for the class: a launch of the source file would compile it inside the child, within the
     * limit of the test, and on a loaded machine the child could be ended before it printed a line.
     */
    @BeforeAll
    static void compileTheChild() throws IOException {
        Path source = Files.writeString(classes.resolve("Child.java"), CHILD, StandardCharsets.UTF_8);
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), source.toString());
        assertThat(compiled).as("the child compiles").isZero();
    }

    private static List<String> child(String mode) {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", classes.toString(), "Child", mode);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1519")
    @Test
    @DisplayName("a child that ends within its limit: success when it exits 0, a failure naming the log when it does not; its output is in the log")
    void aChildThatEnds() throws Exception {
        Path log = dir.resolve("backup.log");
        HostUpdateProcess.backup(child("ok"), Map.of(), log, Duration.ofMinutes(2));
        assertThat(Files.readString(log)).contains("child ok");

        Path failed = dir.resolve("migration.log");
        assertThatThrownBy(() -> HostUpdateProcess.migrate(child("fail"), dir, classes.resolve("Child.java"), failed,
                Duration.ofMinutes(2))).isInstanceOf(IOException.class).hasMessage("Database migration failed (see " + failed + ")");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1683")
    @Test
    @DisplayName("a backup program that asks for something finds the end of its standard input at once, instead of waiting for its limit")
    void aBackupHasNoStandardInput() throws Exception {
        Path log = dir.resolve("backup.log");
        HostUpdateProcess.backup(child("reads"), Map.of(), log, Duration.ofMinutes(1));
        assertThat(Files.readString(log)).contains("child reads");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1520")
    @Test
    @DisplayName("a child that outlives its limit is ended and reported as a failure naming the limit and the log, long before it would have ended itself")
    void aChildThatHangsIsEnded() {
        Path log = dir.resolve("backup.log");
        Duration limit = Duration.ofMillis(500);
        String failure = "PostgreSQL backup failed: it did not finish within 500 ms and was ended (see " + log + ")";
        long started = System.nanoTime();
        assertThatThrownBy(() -> HostUpdateProcess.backup(child("hang"), Map.of(), log, limit))
                .isInstanceOf(IOException.class).hasMessage(failure);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(60));
        // the child's output reaching the log is shown by the child that ends; one that is ended may not have printed yet on a
        // loaded machine, so here the log only has to be the file the child was given
        assertThat(log).isRegularFile();

        // the same wait once more, only to get hold of the child: not every system tells the command line of a process
        AtomicReference<@Nullable Process> child = new AtomicReference<>();
        assertThatThrownBy(() -> HostUpdateProcess.backup(child("hang"), Map.of(), log, limit, (running, time) -> {
            child.set(running);
            return running.waitFor(time);
        })).isInstanceOf(IOException.class).hasMessage(failure);
        assertThat(child.get()).as("the child is ended").isNotNull().returns(false, Process::isAlive);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1521")
    @Test
    @DisplayName("a child that outlives its limit is ended with the child it started: no process of the tree is left running")
    void theChildOfAChildThatHangsIsEnded() throws Exception {
        Path log = dir.resolve("backup.log");
        long parent = -1L;
        long grandchild = -1L;
        try {
            assertThatThrownBy(() -> HostUpdateProcess.backup(child("parent"), Map.of(), log, Duration.ofSeconds(8),
                    (running, ignored) -> {
                        Waits.untilOrFail("the child and its child", Duration.ofSeconds(30),
                                () -> !running.isAlive() || (hasPid("parent", log) && hasPid("hang", log)));
                        return !running.isAlive();
                    }))
                    .isInstanceOf(IOException.class)
                    .hasMessageStartingWith("PostgreSQL backup failed: it did not finish within 8000 ms");
            String content = Files.readString(log);
            parent = pidOf("parent", content);
            grandchild = pidOf("hang", content);
            long parentPid = parent;
            long grandchildPid = grandchild;
            assertThat(Waits.until(Duration.ofSeconds(30), () -> ended(parentPid) && ended(grandchildPid)))
                    .as("the child and its child are ended").isTrue();
        } finally {
            destroyIfAlive(grandchild);
            destroyIfAlive(parent);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1522")
    @Test
    @DisplayName("an interrupt while a child that was asked to end takes its grace does not hide the failure: the child is ended at once, the failure names the limit, and the interrupt is kept")
    void anInterruptDuringTheGraceKeepsTheFailure() throws Exception {
        assumeTrue(ProcessHandle.current().supportsNormalTermination(),
                "a child asked to end takes a grace only where it can be asked to end normally");
        Path log = dir.resolve("backup.log");
        List<String> command = child("stubborn");
        AtomicReference<@Nullable Exception> failure = new AtomicReference<>();
        AtomicBoolean limitOver = new AtomicBoolean();
        AtomicBoolean interruptKept = new AtomicBoolean();
        Thread updater = Thread.ofPlatform().start(() -> {
            try {
                HostUpdateProcess.backup(command, Map.of(), log, Duration.ofSeconds(6), (running, _) -> {
                    // the child holds its shutdown hook once it has printed; only then is its limit over
                    Waits.untilOrFail("the stubborn child", Duration.ofSeconds(30),
                            () -> !running.isAlive() || hasPid("stubborn", log));
                    limitOver.set(true);
                    return !running.isAlive();
                });
            } catch (IOException | InterruptedException e) {
                failure.set(e);
            }
            interruptKept.set(Thread.currentThread().isInterrupted());
        });
        // past the limit the child is asked to end, and the updater waits for it as long as the grace lasts
        Waits.untilOrFail("the updater in the grace of the child", Duration.ofSeconds(60),
                () -> limitOver.get() && updater.getState() == Thread.State.TIMED_WAITING);
        long child = pidOf("stubborn", Files.readString(log));
        assertThat(ended(child)).as("the child takes its grace").isFalse();
        long interruptedAt = System.nanoTime();
        updater.interrupt();

        assertThat(updater.join(Duration.ofSeconds(30))).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - interruptedAt)).as("ended at once, not after the grace")
                .isLessThan(Duration.ofSeconds(8));
        assertThat(failure.get()).isInstanceOf(IOException.class)
                .hasMessage("PostgreSQL backup failed: it did not finish within 6000 ms and was ended (see " + log + ")");
        assertThat(interruptKept).as("the interrupt is kept").isTrue();
        assertThat(Waits.until(Duration.ofSeconds(30), () -> ended(child))).as("the child is ended").isTrue();
    }

    private static long pidOf(String mode, String log) {
        Matcher matcher = PID.matcher(log);
        while (matcher.find()) {
            if (mode.equals(matcher.group(1))) {
                return Long.parseLong(matcher.group(2));
            }
        }
        throw new AssertionError("no child " + mode + " in the log: " + log);
    }

    private static boolean hasPid(String mode, Path log) throws IOException {
        if (!Files.isRegularFile(log)) {
            return false;
        }
        Matcher matcher = PID.matcher(Files.readString(log));
        while (matcher.find()) {
            if (mode.equals(matcher.group(1))) {
                return true;
            }
        }
        return false;
    }

    private static void destroyIfAlive(long pid) {
        if (pid > 0) {
            ProcessHandle.of(pid).filter(ProcessHandle::isAlive).ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    private static boolean ended(long pid) {
        return ProcessHandle.of(pid).map(process -> !process.isAlive()).orElse(true);
    }
}
