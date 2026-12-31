// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.PrivateTemp;
import org.veridger.hook.install.HookInstallEnvironment.SmokeResult;
import org.veridger.hook.install.SystemHookAutostart.CommandOutput;
import org.veridger.hook.install.SystemHookAutostart.RunResources;
import org.veridger.testing.ChildJvm;
import org.veridger.testing.Waits;

/** The process boundary of the installer against real child processes. */
@VeridgerKind("CLI")
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class SystemHookAutostartProcessTest {

    private static final Duration LONG = Duration.ofSeconds(60);

    private static final ThreadFactory READERS = Thread.ofPlatform().daemon().factory();

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1473")
    @Test
    @DisplayName("a command that fails without reading its input is reported with its exit code and its error output")
    void failureIsNotHiddenByTheUnreadInput() throws Exception {
        SmokeResult result = SystemHookAutostart.runSmokeCommand(
                child(FailsUnread.class), "x".repeat(4 * 1024 * 1024), LONG, READERS);

        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.stderr()).contains("no key folder");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1474")
    @Test
    @DisplayName("a command that ends without reading a large input is reported with its success")
    void unreadInputIsNotWaitedFor() throws Exception {
        List<Path> folders = new ArrayList<>();

        SmokeResult result = SystemHookAutostart.runSmokeCommand(
                child(SucceedsUnread.class), "x".repeat(4 * 1024 * 1024), LONG, recording(folders));

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEmpty();
        assertThat(folders).singleElement().satisfies(folder -> assertThat(folder).doesNotExist());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1699")
    @Test
    @DisplayName("a reader of the output that cannot be started ends the command with its descendants and deletes its input")
    void failedReaderLeavesNothingBehind() throws Exception {
        Path pidFile = temp.resolve("pid");
        List<Path> folders = new ArrayList<>();
        List<Thread> readers = new ArrayList<>();
        ThreadFactory secondFails = task -> {
            Thread reader = readers.isEmpty() ? new Thread(task) : new Thread(task) {
                @Override
                public void start() {
                    // the command has its descendant by now
                    awaitContent(pidFile);
                    throw new OutOfMemoryError("unable to create native thread");
                }
            };
            reader.setDaemon(true);
            readers.add(reader);
            return reader;
        };
        List<String> command = child(LeavesDescendant.class, pidFile.toString(), "wait");

        try {
            assertThatThrownBy(() -> SystemHookAutostart.runSmokeCommand(command, "input", LONG,
                    new RunResources(recording(folders).inputFolder(), secondFails)))
                    .isInstanceOf(OutOfMemoryError.class).hasMessage("unable to create native thread");

            assertThat(alive(pidFile)).isFalse();
            assertThat(readers).hasSize(2).noneMatch(Thread::isAlive);
            assertThat(folders).singleElement().satisfies(folder -> assertThat(folder).doesNotExist());
        } finally {
            end(pidFile);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1700")
    @Test
    @DisplayName("a descendant that keeps the input open does not fail the command; an input that cannot be deleted then "
            + "is left with a warning")
    void openInputDoesNotFailTheCommand() throws Exception {
        Path pidFile = temp.resolve("pid");
        List<Path> folders = new ArrayList<>();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        Logger logger = (Logger) LoggerFactory.getLogger(SystemHookAutostart.class);
        log.start();
        logger.addAppender(log);
        try {
            SmokeResult result = SystemHookAutostart.runSmokeCommand(
                    child(LeavesDescendant.class, pidFile.toString(), "leave"), "input", LONG, recording(folders));

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).contains("started");
            assertThat(alive(pidFile)).as("the call returned before the descendant ended").isTrue();
            assertThat(folders).hasSize(1);
            Path input = folders.getFirst().resolve("stdin");
            if (deletesOpenFiles()) {
                assertThat(folders.getFirst()).doesNotExist();
            } else {
                // the input was emptied when the command ended, so only an empty file is left
                assertThat(input).isEmptyFile();
                assertThat(log.list).filteredOn(event -> event.getLevel() == Level.WARN)
                        .extracting(ILoggingEvent::getFormattedMessage).anyMatch(message -> message.endsWith(input.toString()));
            }
        } finally {
            logger.detachAppender(log);
            end(pidFile);
            for (Path folder : folders) {
                deleteOnceReleased(folder.resolve("stdin"));
                deleteOnceReleased(folder);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1701")
    @Test
    @DisplayName("the input of a command is emptied when it ends, also while a descendant keeps the file open")
    void theInputDoesNotOutliveTheCommand() throws Exception {
        Path inputs = Files.createDirectory(temp.resolve("inputs"));
        Path go = temp.resolve("go");
        Path read = temp.resolve("read");
        Path pidFile = temp.resolve("pid");
        try {
            SmokeResult result = SystemHookAutostart.runSmokeCommand(
                    child(LeavesReader.class, pidFile.toString(),
                            go.toString(), read.toString()), "secret", LONG, inputsIn(inputs));
            assertThat(result.exitCode()).isZero();

            Files.createFile(go);
            ProcessHandle.of(pid(pidFile)).ifPresent(SystemHookAutostartProcessTest::awaitRelease);

            assertThat(read).hasContent("0");
            // Windows keeps the file that the descendant held; no other system keeps one
            try (Stream<Path> left = Files.walk(inputs)) {
                assertThat(left.filter(Files::isRegularFile)).allSatisfy(file -> assertThat(file).isEmptyFile());
            }
        } finally {
            end(pidFile);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1475")
    @Test
    @DisplayName("a command gets the whole input and then its end")
    void givesTheWholeInput() throws Exception {
        SmokeResult result = SystemHookAutostart.runSmokeCommand(child(Counts.class), "é".repeat(1024 * 1024), LONG, READERS);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEqualTo("2097152");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1476")
    @Test
    @DisplayName("both outputs are read to the end and kept up to the limit")
    void largeOutputsAreBounded() throws Exception {
        SmokeResult result = SystemHookAutostart.runSmokeCommand(child(Floods.class), "", LONG, READERS);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).hasSize(64 * 1024).containsOnlyOnce("begin");
        assertThat(result.stderr()).hasSize(64 * 1024);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1621")
    @Test
    @DisplayName("a message in the encoding of the system, as the tools of Windows write it, is readable in the warning of the installer")
    void messageInTheEncodingOfTheSystem() throws Exception {
        CommandOutput output = SystemHookAutostart.runCommand(child(RefusesInTheSystemEncoding.class), LONG, null, READERS);

        assertThat(output.exitCode()).isEqualTo(1);
        assertThat(output.output()).isEqualTo(RefusesInTheSystemEncoding.message());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1477")
    @Tag("timed")
    @Test
    @DisplayName("a command that neither reads a large input nor ends is ended at its time limit")
    void unreadInputDoesNotDelayTheTimeLimit() throws Exception {
        // the child outlasts any limit that the test could give, so a short one shows the same
        CommandOutput output = SystemHookAutostart.runCommand(
                child(Sleeps.class), Duration.ofMillis(500), "x".repeat(4 * 1024 * 1024), READERS);

        assertThat(output.timedOut()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1478")
    @Tag("timed")
    @Test
    @DisplayName("a command over its time limit is gone with its descendants when the call returns")
    void timeLimitEndsTheWholeTree() throws Exception {
        Path pidFile = temp.resolve("pid");

        // the command only ends with its limit, so a limit that has let it start its descendant is long enough: the first ones are
        // short, and a busy machine gets a longer one
        CommandOutput output;
        Duration limit = Duration.ofSeconds(1);
        do {
            limit = limit.multipliedBy(2);
            output = SystemHookAutostart.runCommand(child(LeavesDescendant.class, pidFile.toString(), "wait"),
                    limit, null, READERS);
        } while (!output.output().contains("started") && limit.compareTo(LONG) < 0);

        assertThat(output.timedOut()).isTrue();
        assertThat(output.output()).contains("started");
        assertThat(alive(pidFile)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1479")
    @Test
    @DisplayName("a descendant that keeps the output open does not hold the call, and the output read so far is returned")
    void openOutputDoesNotHoldTheCall() throws Exception {
        Path pidFile = temp.resolve("pid");
        try {
            CommandOutput output = SystemHookAutostart.runCommand(
                    child(LeavesDescendant.class, pidFile.toString(), "leave"), LONG, null, READERS);

            assertThat(output.timedOut()).isFalse();
            assertThat(output.exitCode()).isZero();
            assertThat(output.output()).contains("started");
            assertThat(alive(pidFile)).as("the call returned before the descendant ended").isTrue();
        } finally {
            end(pidFile);
        }
    }

    /** Ends the descendant that a command has left, and waits until it has gone and holds no file any more. */
    private static void end(Path pidFile) throws IOException {
        if (Files.exists(pidFile)) {
            ProcessHandle.of(pid(pidFile)).ifPresent(descendant -> {
                descendant.destroyForcibly();
                awaitRelease(descendant);
            });
        }
    }

    /** Deletes the path once no ended process holds it any more: on Windows a process lets its files go after its exit code. */
    private static void deleteOnceReleased(Path path) throws IOException, InterruptedException {
        Waits.untilOrFail("the deletion of " + path, LONG, () -> {
            try {
                Files.deleteIfExists(path);
                return true;
            } catch (FileSystemException held) {
                return false;
            }
        });
    }

    /** Waits until the process has ended; a test that deletes a file it held waits for the deletion itself. */
    private static void awaitRelease(ProcessHandle process) {
        try {
            assertThat(process.onExit().get(LONG.toSeconds(), TimeUnit.SECONDS).isAlive()).as("the process ended").isFalse();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } catch (ExecutionException | TimeoutException failed) {
            throw new IllegalStateException(failed);
        }
    }

    /** The resources of the program, with every folder of an input noted in {@code folders}. */
    private static RunResources recording(List<Path> folders) {
        return new RunResources(() -> {
            Path folder = RunResources.of(READERS).inputFolder().create();
            folders.add(folder);
            return folder;
        }, RunResources.of(READERS).readers());
    }

    /** Whether the file system of the temporary folders lets a file go that is open for reading. */
    private boolean deletesOpenFiles() throws IOException {
        Path probe = Files.writeString(temp.resolve("probe"), "probe");
        try (InputStream open = new FileInputStream(probe.toFile())) {
            // the stream reads, so the file is open when it is deleted
            assertThat(open.read()).isEqualTo('p');
            Files.delete(probe);
            return true;
        } catch (FileSystemException inUse) {
            return false;
        }
    }

    private static void awaitContent(Path file) {
        try {
            Waits.untilOrFail("the command has noted its descendant", LONG, () -> Files.exists(file) && Files.size(file) > 0);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** The boundary of the system, but with the input folders below {@code folder}. */
    private static RunResources inputsIn(Path folder) {
        return new RunResources(() -> PrivateTemp.directory(folder.toRealPath(), "veridger-hook-"),
                RunResources.of(READERS).readers());
    }

    private List<String> child(Class<?> main, String... arguments) throws IOException {
        return ChildJvm.of(temp, main, List.of(), arguments).command();
    }

    private static boolean alive(Path pidFile) throws IOException {
        return ProcessHandle.of(pid(pidFile)).map(ProcessHandle::isAlive).orElse(false);
    }

    private static long pid(Path pidFile) throws IOException {
        return Long.parseLong(Files.readString(pidFile, StandardCharsets.UTF_8));
    }

    static final class FailsUnread {
        static void main() throws IOException {
            System.in.close();
            System.err.println("no key folder");
            System.exit(3);
        }
    }

    static final class RefusesInTheSystemEncoding {
        static void main() {
            byte[] message = message().getBytes(encoding());
            System.err.write(message, 0, message.length);
            System.err.flush();
            System.exit(1);
        }

        private static Charset encoding() {
            return Charset.forName(System.getProperty("native.encoding"));
        }

        /** The refusal of a Korean Windows where the encoding has these letters. */
        static String message() {
            String korean = "액세스가 거부되었습니다.";
            return encoding().newEncoder().canEncode(korean) ? korean : "Access is denied.";
        }
    }

    static final class SucceedsUnread {
        static void main() throws IOException {
            System.in.close();
        }
    }

    static final class Counts {
        static void main() throws IOException {
            System.out.print(System.in.readAllBytes().length);
        }
    }

    static final class Floods {
        static void main() {
            System.out.print("begin");
            System.out.print("o".repeat(1024 * 1024));
            System.err.print("e".repeat(1024 * 1024));
        }
    }

    /** Starts a process that inherits the output and sleeps, and then waits for it or leaves it running. */
    static final class LeavesDescendant {
        static void main(String[] args) throws IOException, InterruptedException {
            Process descendant = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    System.getProperty("java.class.path"), Sleeps.class.getName()).inheritIO().start();
            Files.writeString(Path.of(args[0]), Long.toString(descendant.pid()), StandardCharsets.UTF_8);
            System.out.println("started");
            if ("wait".equals(args[1])) {
                descendant.waitFor();
            }
        }
    }

    /** Starts a process that inherits the input alone, and ends without waiting for it. */
    static final class LeavesReader {
        static void main(String[] args) throws IOException {
            Process reader = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    System.getProperty("java.class.path"), ReadsLater.class.getName(), args[1], args[2])
                    .redirectInput(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Files.writeString(Path.of(args[0]), Long.toString(reader.pid()), StandardCharsets.UTF_8);
        }
    }

    /** Reads its input only once it is told to, and writes down how much there was. */
    static final class ReadsLater {
        static void main(String[] args) throws IOException, InterruptedException {
            Path go = Path.of(args[0]);
            CountDownLatch never = new CountDownLatch(1);
            while (!Files.exists(go)) {
                if (never.await(10, TimeUnit.MILLISECONDS)) {
                    throw new IllegalStateException("nothing opens this latch");
                }
            }
            Files.writeString(Path.of(args[1]), Integer.toString(System.in.readAllBytes().length), StandardCharsets.UTF_8);
        }
    }

    static final class Sleeps {
        static void main() throws InterruptedException {
            if (new CountDownLatch(1).await(90, TimeUnit.SECONDS)) {
                throw new IllegalStateException("nothing opens this latch");
            }
        }
    }
}
