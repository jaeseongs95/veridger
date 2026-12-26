// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.files.InMemoryFileSystem;

/** The procfs stat reader that tells a zombie or dead child from a living one where ProcessHandle#isAlive still says true. */
@VeridgerKind("UNIT")
class ProcStatTest {

    private static boolean hasProcfs() {
        Path stat = Path.of("/proc", "self", "stat");
        return stat.isAbsolute() && Files.isRegularFile(stat);
    }

    @ParameterizedTest
    @ValueSource(strings = {"42 (java) Z 1 2 3", "42 (java) X 1 2 3", "42 (java) x 1 2 3", "42 (worker (sub) #1) Z 1 2",
        "42 (worker (sub) #1)\t\nZ 1 2", ") Z", "(a)Z"})
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2274")
    @DisplayName("the state after the last closing parenthesis is zombie or dead: Z, X or x, also after spaces and nested parentheses")
    void zombieOrDeadStates(String stat) {
        assertThat(ProcStat.isZombieOrDeadStat(stat)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5938")
    @ParameterizedTest
    @ValueSource(strings = {"42 (java) S 1 2 3", "42 (java) R 1 2 3", "42 (java) D 1 2 3", "42 (java) T 1 2 3", "42 (Z) S 1 2 3", "", "42 no-parens Z",
        "42 (java)   ", "42 (java)"})
    @NullSource
    @DisplayName("a living state, a state that is only part of the command name, no parenthesis or no state at all is not zombie or dead")
    void otherStates(String stat) {
        assertThat(ProcStat.isZombieOrDeadStat(stat)).isFalse();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2275")
    @DisplayName("a procfs root is read only when it has self/stat; a vanished process follows missingMeansDead; non-ASCII bytes in the "
            + "command name are read; an unreadable stat and a pid of 0 or below are not dead")
    void readsAProcRoot(@TempDir Path procRoot) throws IOException {
        assertThat(ProcStat.isZombieOrDead(procRoot, 123, true)).as("no procfs").isFalse();
        Files.createDirectories(procRoot.resolve("self"));
        Files.writeString(procRoot.resolve("self").resolve("stat"), "1 (self) R 0\n", StandardCharsets.ISO_8859_1);
        Files.write(Files.createDirectories(procRoot.resolve("500")).resolve("stat"),
                new byte[] {'5', '0', '0', ' ', '(', (byte) 0xFF, (byte) 0xFE, (byte) 0x80, ')', ' ', 'Z', ' ', '1', '\n'});
        Files.writeString(Files.createDirectories(procRoot.resolve("501")).resolve("stat"), "501 (chrome) S 1\n",
                StandardCharsets.ISO_8859_1);
        Files.createDirectories(procRoot.resolve("502").resolve("stat"));

        assertThat(ProcStat.isZombieOrDead(procRoot, 999, true)).isTrue();
        assertThat(ProcStat.isZombieOrDead(procRoot, 999, false)).isFalse();
        assertThat(ProcStat.isZombieOrDead(procRoot, 500, false)).isTrue();
        assertThat(ProcStat.isZombieOrDead(procRoot, 501, true)).isFalse();
        assertThat(ProcStat.isZombieOrDead(procRoot, 502, true)).as("a stat that cannot be read").isFalse();
        assertThat(ProcStat.isZombieOrDead(procRoot, 0, true)).isFalse();
        assertThat(ProcStat.isZombieOrDead(procRoot, -5, true)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8079")
    @Test
    @DisplayName("a root that is not absolute, as /proc on a file system with drives, is no procfs, whatever files are below it")
    void aRootThatIsNotAbsoluteIsNoProcfs() {
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.DOS_ONLY)) {
            Path procRoot = files.path("proc");
            files.add(procRoot.resolve("self").resolve("stat"), false);

            assertThat(ProcStat.isZombieOrDead(procRoot, 999, true)).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5939")
    @Test
    @DisplayName("on the host a process that is not there is dead when missingMeansDead and the host has procfs, and this process is not")
    void readsTheProcfsOfTheHost() {
        boolean procfs = hasProcfs();

        assertThat(ProcStat.isZombieOrDead(Long.MAX_VALUE, true)).isEqualTo(procfs);
        assertThat(ProcStat.isZombieOrDead(Long.MAX_VALUE, false)).isFalse();
        assertThat(ProcStat.isZombieOrDead(ProcessHandle.current().pid(), true)).isFalse();
        assertThat(ProcStat.isZombieOrDead(0, true)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7950")
    @Test
    @DisplayName("the account of a process is the owner of its entry in the procfs, by the name that the file system gives the owner of a "
            + "file; no entry tells none")
    void theAccountOfAProcessIsTheOwnerOfItsEntry(@TempDir Path folder) throws IOException {
        Assumptions.assumeTrue(hasProcfs(), "needs a procfs");

        assertThat(ProcStat.ownerOf(ProcessHandle.current().pid())).contains(Files.getOwner(folder).getName());
        assertThat(ProcStat.ownerOf(Long.MAX_VALUE)).isEmpty();
    }
}
