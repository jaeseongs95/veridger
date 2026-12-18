// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The child processes of the host updater run within a time limit; a child of the Java runtime stands in for pg_dump and migrate. */
class HostUpdateProcessTest {

    private static final String CHILD = """
            public class Child {
                public static void main(String[] args) throws Exception {
                    System.out.println("child " + args[0]);
                    if (args[0].equals("hang")) {
                        Thread.sleep(600_000);
                    }
                    System.exit(args[0].equals("fail") ? 3 : 0);
                }
            }
            """;

    @TempDir
    Path dir;

    private List<String> child(String mode) throws IOException {
        Path source = dir.resolve("Child.java");
        if (!Files.exists(source)) {
            Files.copy(new ByteArrayInputStream(CHILD.getBytes(StandardCharsets.UTF_8)), source);
        }
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), source.toString(), mode);
    }

    @Test
    @DisplayName("a child that ends within its limit: success when it exits 0, a failure naming the log when it does not; its output is in the log")
    void aChildThatEnds() throws Exception {
        Path log = dir.resolve("backup.log");
        HostUpdateProcess.backup(child("ok"), Map.of(), log, Duration.ofMinutes(2));
        assertThat(Files.readString(log)).contains("child ok");

        Path failed = dir.resolve("migration.log");
        assertThatThrownBy(() -> HostUpdateProcess.migrate(child("fail"), dir, dir.resolve("Child.java"), failed,
                Duration.ofMinutes(2))).isInstanceOf(IOException.class).hasMessage("Database migration failed (see " + failed + ")");
    }

    @Test
    @DisplayName("a child that outlives its limit is ended and reported as a failure naming the limit and the log, long before it would have ended itself")
    void aChildThatHangsIsEnded() throws Exception {
        Path log = dir.resolve("backup.log");
        long started = System.nanoTime();
        assertThatThrownBy(() -> HostUpdateProcess.backup(child("hang"), Map.of(), log, Duration.ofSeconds(8)))
                .isInstanceOf(IOException.class)
                .hasMessage("PostgreSQL backup failed: it did not finish within 8000 ms and was ended (see " + log + ")");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(60));
        assertThat(ProcessHandle.current().descendants().filter(p -> p.info().commandLine().orElse("").contains("Child.java")))
                .as("no child is left running").isEmpty();
        assertThat(Files.readString(log)).contains("child hang");
    }
}
