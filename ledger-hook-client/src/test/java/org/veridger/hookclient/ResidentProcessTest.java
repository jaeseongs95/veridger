// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A process is the program that wrote the address file only if its pid and its start time are the ones in the file. */
class ResidentProcessTest {

    private final ResidentProcess processes = new ResidentProcess();
    private final String secret = ResidentAddress.newSecret();

    private ResidentAddress address(long pid, long start) {
        return new ResidentAddress(1, pid, start, "b", secret);
    }

    @Test
    @DisplayName("this process is live with its own start time, and not live with the start time of another moment (a reused pid)")
    void aReusedPidIsNotTheProgram() {
        long pid = ProcessHandle.current().pid();
        long start = processes.startOfCurrent();
        assertThat(start).as("the platform tells the start time of the process").isPositive();

        assertThat(processes.isLive(address(pid, start))).isTrue();
        assertThat(processes.isLive(address(pid, start + 1))).as("the number is the same, the process is another").isFalse();
        assertThat(processes.isLive(address(pid, start - 60_000))).isFalse();
        assertThat(processes.isLive(address(pid, 0))).as("no start time in the file: the pid is all there is").isTrue();
    }

    @Test
    @DisplayName("a process that has ended is not live, and destroy leaves a process with another start time alone")
    void aDeadPidIsNotLiveAndAStrangerIsNotDestroyed() throws IOException, InterruptedException {
        Process child = new ProcessBuilder(java(), "-version").redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        ResidentAddress ofChild = address(child.pid(), child.info().startInstant().map(Instant::toEpochMilli).orElse(0L));
        assertThat(child.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(processes.isLive(ofChild)).isFalse();

        long pid = ProcessHandle.current().pid();
        processes.destroy(address(pid, processes.startOfCurrent() + 1));
        assertThat(ProcessHandle.current().isAlive()).as("this process was not destroyed").isTrue();
    }

    @Test
    @DisplayName("Process stat parser treats Z and X states as not alive even when comm contains spaces or parentheses")
    void zombieAndDeadStatLinesAreDetectedSafely() {
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (java) Z 1 1234 1234 0 -1")).isTrue();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (my (weird) proc) Z 1 1234")).isTrue();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (a)b) X 1 1234")).isTrue();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (a)b) x 1 1234")).isTrue();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (my (Z) proc) S 1 1234")).isFalse();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (java) R 1 1234")).isFalse();
        assertThat(ResidentProcess.isZombieOrDeadStat("")).isFalse();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (no-close")).isFalse();
        assertThat(ResidentProcess.isZombieOrDeadStat("1234 (trailing-only)   ")).isFalse();
        assertThat(ResidentProcess.isZombieOrDeadStat(null)).isFalse();
    }

    @Test
    @DisplayName("Status table directory reader handles missing roots, non-positive pids, vanished entries, and unreadable entries")
    void statusTableDirectoryReaderHandlesMissingVanishedAndUnreadableEntries(@TempDir Path tempDir) throws IOException {
        assertThat(ResidentProcess.isZombieOrDead(tempDir, 0L)).isFalse();
        assertThat(ResidentProcess.isZombieOrDead(tempDir, -5L)).isFalse();
        assertThat(ResidentProcess.isZombieOrDead(tempDir.resolve("absent-table"), 42L)).isFalse();

        // Vanished pid entry -> treated as terminated (true)
        assertThat(ResidentProcess.isZombieOrDead(tempDir, 999L)).isTrue();

        // Zombie stat entry -> true
        Path zombieDir = Files.createDirectories(tempDir.resolve("101"));
        Files.writeString(zombieDir.resolve("stat"), "101 (java) Z 1 101 101 0 -1", StandardCharsets.US_ASCII);
        assertThat(ResidentProcess.isZombieOrDead(tempDir, 101L)).isTrue();

        // Live sleeping stat entry -> false
        Path liveDir = Files.createDirectories(tempDir.resolve("102"));
        Files.writeString(liveDir.resolve("stat"), "102 (java) S 1 102 102 0 -1", StandardCharsets.US_ASCII);
        assertThat(ResidentProcess.isZombieOrDead(tempDir, 102L)).isFalse();

        // Directory in place of stat file -> IOException -> conservatively false
        Files.createDirectories(tempDir.resolve("103").resolve("stat"));
        assertThat(ResidentProcess.isZombieOrDead(tempDir, 103L)).isFalse();
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }
}
