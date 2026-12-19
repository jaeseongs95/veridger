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
import javax.tools.ToolProvider;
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

    /**
     * The command of the child, compiled here once: a launch of the source file would compile it inside the child, within the
     * limit of the test, and on a loaded machine the child could be ended before it printed a line.
     */
    private List<String> child(String mode) throws IOException {
        Path source = dir.resolve("Child.java");
        if (!Files.exists(source)) {
            Files.copy(new ByteArrayInputStream(CHILD.getBytes(StandardCharsets.UTF_8)), source);
            int compiled = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString());
            assertThat(compiled).as("the child compiles").isZero();
        }
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", dir.toString(), "Child", mode);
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
        assertThat(ProcessHandle.current().descendants().filter(p -> p.info().commandLine().orElse("").contains(" Child ")))
                .as("no child is left running").isEmpty();
        // the child's output reaching the log is shown by the child that ends; one that is ended may not have printed yet on a
        // loaded machine, so here the log only has to be the file the child was given
        assertThat(log).isRegularFile();
    }
}
