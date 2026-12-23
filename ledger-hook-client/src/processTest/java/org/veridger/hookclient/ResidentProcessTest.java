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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** A process is the program that wrote the address file only if its pid and its start time are the ones in the file. */
@VeridgerKind("CLI")
class ResidentProcessTest {

    private final ResidentProcess processes = new ResidentProcess();
    private final String secret = ResidentAddress.newSecret();

    private ResidentAddress address(long pid, long start) {
        return new ResidentAddress(1, pid, start, "b", secret);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1437")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1438")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1439")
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1440")
    @Test
    @DisplayName("the process status table decides: no procfs (self/stat absent) or no pid tells nothing, a missing entry is ended, an unreadable one is not, and non-ASCII comm zombies are detected")
    void theProcessStatusTableDecidesWhetherAProcessEnded(@TempDir Path temp) throws IOException {
        Path table = Files.createDirectory(temp.resolve("table"));
        assertThat(ResidentProcess.isZombieOrDead(temp.resolve("absent"), 1234)).as("no table").isFalse();
        assertThat(ResidentProcess.isZombieOrDead(table, 1234))
                .as("a plain directory without self/stat is not a Linux procfs").isFalse();

        Files.createDirectories(table.resolve("self"));
        Files.writeString(table.resolve("self").resolve("stat"), "1 (self) R 0 1", StandardCharsets.ISO_8859_1);
        assertThat(ResidentProcess.isZombieOrDead(table, 0)).as("no pid").isFalse();
        assertThat(ResidentProcess.isZombieOrDead(table, -1)).isFalse();

        assertThat(ResidentProcess.isZombieOrDead(table, 1234)).as("the entry has vanished: the process ended").isTrue();

        Files.createDirectories(table.resolve("2345").resolve("stat"));
        assertThat(ResidentProcess.isZombieOrDead(table, 2345)).as("an entry that cannot be read").isFalse();

        Path running = Files.createDirectory(table.resolve("3456"));
        Files.writeString(running.resolve("stat"), "3456 (java) S 1 3456", StandardCharsets.UTF_8);
        assertThat(ResidentProcess.isZombieOrDead(table, 3456)).isFalse();

        Path zombie = Files.createDirectory(table.resolve("4567"));
        Files.writeString(zombie.resolve("stat"), "4567 (java) Z 1 4567", StandardCharsets.UTF_8);
        assertThat(ResidentProcess.isZombieOrDead(table, 4567)).isTrue();

        Path nonAsciiZombie = Files.createDirectory(table.resolve("9999"));
        Files.writeString(nonAsciiZombie.resolve("stat"), "9999 (한글proc) Z 1 9999", StandardCharsets.UTF_8);
        assertThat(ResidentProcess.isZombieOrDead(table, 9999)).as("UTF-8 non-ASCII comm zombie").isTrue();

        Path nonAsciiRunning = Files.createDirectory(table.resolve("9998"));
        Files.writeString(nonAsciiRunning.resolve("stat"), "9998 (한글proc) S 1 9998", StandardCharsets.UTF_8);
        assertThat(ResidentProcess.isZombieOrDead(table, 9998)).as("UTF-8 non-ASCII comm running").isFalse();

        Path rawBytesZombie = Files.createDirectory(table.resolve("9997"));
        Files.write(rawBytesZombie.resolve("stat"),
                new byte[] {'9', '9', '9', '7', ' ', '(', (byte) 0xFF, (byte) 0xFE, ')', ' ', 'X', ' ', '1'});
        assertThat(ResidentProcess.isZombieOrDead(table, 9997)).as("raw non-UTF-8 comm dead process").isTrue();
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }
}
