// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/** The end of a tree of real processes; a program starts its child when the test says so. */
@VeridgerKind("CLI")
class ProcessTreeProcessTest {

    private static final String PROGRAM = """
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.StandardCopyOption;

            public class Program {
                public static void main(String[] args) throws Exception {
                    if (args.length == 0) {
                        Thread.sleep(600_000);
                        return;
                    }
                    Path dir = Path.of(args[0]);
                    while (!Files.exists(dir.resolve("start"))) {
                        Thread.sleep(10);
                    }
                    Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                            dir.toString(), "Program").start();
                    Path written = Files.writeString(dir.resolve("child.part"), Long.toString(child.pid()));
                    Files.move(written, dir.resolve("child"), StandardCopyOption.ATOMIC_MOVE);
                    while (!Files.exists(dir.resolve("end"))) {
                        Thread.sleep(10);
                    }
                }
            }
            """;

    @TempDir
    Path dir;

    private ProcessBuilder program() throws IOException {
        Path source = Files.writeString(dir.resolve("Program.java"), PROGRAM, StandardCharsets.UTF_8);
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString()))
                .as("the program compiles").isZero();
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", dir.toString(),
                "Program", dir.toString()).inheritIO();
    }

    /** Has the program start its child, and answers the child. */
    private ProcessHandle startedChild(Process program) throws Exception {
        Files.createFile(dir.resolve("start"));
        Waits.untilOrFail("the id of the child", Waits.STUCK, () -> Files.exists(dir.resolve("child")) || !program.isAlive());
        return ProcessHandle.of(Long.parseLong(Files.readString(dir.resolve("child")))).orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWD03")
    @Test
    @DisplayName("a process started after the tree was last read is ended with it")
    void aChildStartedAfterTheLastLookIsEnded() throws Exception {
        ProcessBuilder builder = program();
        try (ChildProcesses children = new ChildProcesses()) {
            Process program = builder.start();
            ProcessTree tree = ProcessTree.of(program);
            tree.look();
            ProcessHandle child = startedChild(program);
            children.track(program);
            children.track(child);

            assertThat(tree.end(Duration.ZERO, Waits.STUCK)).isEmpty();

            assertThat(ProcessTree.isLive(child)).isFalse();
            assertThat(program.isAlive()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWD04")
    @Test
    @DisplayName("a process seen while its parent ran is ended although the parent has ended since")
    void aChildOfAnEndedParentThatWasSeenIsEnded() throws Exception {
        ProcessBuilder builder = program();
        try (ChildProcesses children = new ChildProcesses()) {
            Process program = builder.start();
            ProcessTree tree = ProcessTree.of(program);
            ProcessHandle child = startedChild(program);
            children.track(child);
            tree.look();
            Files.createFile(dir.resolve("end"));
            assertThat(program.waitFor(Waits.STUCK)).isTrue();
            assertThat(ProcessTree.isLive(child)).isTrue();

            assertThat(tree.end(Duration.ZERO, Waits.STUCK)).isEmpty();

            assertThat(ProcessTree.isLive(child)).isFalse();
        }
    }
}
