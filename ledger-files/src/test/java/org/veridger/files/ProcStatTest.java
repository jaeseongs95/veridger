// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for {@link ProcStat} zombie and dead process detection. */
class ProcStatTest {

    @Test
    @DisplayName("isZombieOrDeadStat detects Z, X, and x states including spaces and nested parentheses in comm")
    void parsesProcessStatesSafely() {
        assertThat(ProcStat.isZombieOrDeadStat("42 (java) Z 1 2 3")).isTrue();
        assertThat(ProcStat.isZombieOrDeadStat("42 (java) X 1 2 3")).isTrue();
        assertThat(ProcStat.isZombieOrDeadStat("42 (java) x 1 2 3")).isTrue();
        assertThat(ProcStat.isZombieOrDeadStat("42 (worker (sub) #1) Z 1 2")).isTrue();
        assertThat(ProcStat.isZombieOrDeadStat("42 (worker (sub) #1)\t\nZ 1 2")).isTrue();

        assertThat(ProcStat.isZombieOrDeadStat("42 (java) S 1 2 3")).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat("42 (java) R 1 2 3")).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat("42 (java) T 1 2 3")).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat("42 (Z) S 1 2 3")).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat(null)).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat("")).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat("42 no-parens Z")).isFalse();
        assertThat(ProcStat.isZombieOrDeadStat("42 (java)   ")).isFalse();
    }

    @Test
    @DisplayName("isZombieOrDead decodes non-ASCII bytes in comm without failing and honors missingMeansDead")
    void decodesNonAsciiCommAndHonorsMissingPolicy(@TempDir Path procRoot) throws IOException {
        assertThat(ProcStat.isZombieOrDead(procRoot, 0, true)).isFalse();
        assertThat(ProcStat.isZombieOrDead(procRoot, -5, true)).isFalse();
        assertThat(ProcStat.isZombieOrDead(procRoot, 123, true)).isFalse();

        Files.createDirectories(procRoot.resolve("self"));
        Files.writeString(procRoot.resolve("self").resolve("stat"), "1 (self) R 0\n", StandardCharsets.ISO_8859_1);

        assertThat(ProcStat.isZombieOrDead(procRoot, 999, true)).isTrue();
        assertThat(ProcStat.isZombieOrDead(procRoot, 999, false)).isFalse();

        Path zombieDir = Files.createDirectories(procRoot.resolve("500"));
        byte[] raw = new byte[] { '5', '0', '0', ' ', '(', (byte) 0xFF, (byte) 0xFE, (byte) 0x80, ')', ' ', 'Z', ' ', '1', '\n' };
        Files.write(zombieDir.resolve("stat"), raw);
        assertThat(ProcStat.isZombieOrDead(procRoot, 500, false)).isTrue();

        Path aliveDir = Files.createDirectories(procRoot.resolve("501"));
        Files.writeString(aliveDir.resolve("stat"), "501 (chrome) S 1\n", StandardCharsets.ISO_8859_1);
        assertThat(ProcStat.isZombieOrDead(procRoot, 501, true)).isFalse();

        // Directory at <pid>/stat triggers an unreadable IOException (not NoSuchFileException), returning false.
        Files.createDirectories(procRoot.resolve("502").resolve("stat"));
        assertThat(ProcStat.isZombieOrDead(procRoot, 502, true)).isFalse();

        // Host procfs call with invalid pid never throws.
        assertThat(ProcStat.isZombieOrDead(0, false)).isFalse();
    }
}
