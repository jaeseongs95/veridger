// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.DirectoryLinks;

/**
 * {@link FileLocks} against the lock of another process and against a second name of the same file. The other process is a
 * child JVM that holds the file lock until told to let go. The second name leads through a folder link, or through a junction,
 * which cmd.exe makes where symbolic links are not allowed.
 */
@VeridgerKind("CLI")
class FileLocksProcessTest {

    @TempDir
    Path dir;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1574")
    @Test
    @DisplayName("against another process the wait blocks until that process lets go, and is Busy while it keeps the lock")
    void anotherProcessIsWaitedFor() throws Exception {
        Path file = Files.createFile(dir.resolve("c.lck"));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(new ProcessBuilder(java.toString(), "-XX:+UseSerialGC", "-Xmx32m", "-cp",
                    System.getProperty("java.class.path"), Holder.class.getName(), file.toString()).redirectErrorStream(true));
            try (BufferedReader out = process.inputReader(StandardCharsets.UTF_8);
                    Writer in = process.outputWriter(StandardCharsets.UTF_8)) {
                assertThat(out.readLine()).isEqualTo("HELD");

                long started = System.nanoTime();
                assertThatThrownBy(() -> FileLocks.lock(file, Duration.ofMillis(300)).close()).isInstanceOf(FileLocks.Busy.class);
                assertThat(Duration.ofNanos(System.nanoTime() - started)).as("the wait for another process ends at its limit")
                        .isLessThan(Duration.ofSeconds(20));

                try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                    Future<Boolean> waiter = pool.submit(() -> {
                        try (FileLocks.Held mine = FileLocks.lock(file, Duration.ofSeconds(60))) {
                            return mine.lock().isValid();
                        }
                    });
                    assertThat(waiter.isDone()).isFalse();
                    in.write("\n");
                    in.flush();
                    assertThat(waiter.get(30, TimeUnit.SECONDS)).as("the lock came when the other process let go").isTrue();
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1575")
    @Test
    @DisplayName("two names of one lock file share one turn: a thread that comes through a folder link waits, and is Busy at its limit")
    void twoNamesOfOneFileShareATurn() throws Exception {
        Path real = Files.createDirectory(dir.resolve("real"));
        Path file = Files.createFile(real.resolve("dup.lck"));
        Path alias = dir.resolve("alias");
        DirectoryLinks.createDirectoryLink(alias, real);
        Path aliasFile = alias.resolve("dup.lck");

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> waiter;
            try (FileLocks.Held held = FileLocks.lock(file, Duration.ofSeconds(5))) {
                assertThat(held.lock().isValid()).isTrue();
                assertThatThrownBy(() -> FileLocks.lock(aliasFile, Duration.ofMillis(200)).close()).isInstanceOf(FileLocks.Busy.class);
                waiter = pool.submit(() -> {
                    try (FileLocks.Held mine = FileLocks.lock(aliasFile, Duration.ofSeconds(60))) {
                        return mine.lock().isValid();
                    }
                });
                assertThat(waiter.isDone()).isFalse();
            }
            assertThat(waiter.get(30, TimeUnit.SECONDS)).as("the lock came through the other name when the first let go").isTrue();
        }
        assertThat(FileLocks.hasTurn(file)).isFalse();
    }

    /** The other process: holds the lock of the file named by its argument, says so on its output, and lets go at any input. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Holder {

        static void main(String[] args) throws IOException {
            try (FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE); FileLock lock = channel.lock()) {
                System.out.println(lock.isValid() ? "HELD" : "NOT HELD");
                System.out.flush();
                System.out.println("LETTING GO AT " + System.in.read());
            }
        }
    }
}
