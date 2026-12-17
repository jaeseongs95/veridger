// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * REM-012 (D3), the part in this module: the concurrent lock scenarios of {@code RaceTest} hold transaction A, wait until
 * PostgreSQL reports B blocked ({@code LockWaits.awaitWaitingFor}) and then release A. No fixed sleep and no assertion that a
 * future is still not done after a fixed time ({@code TimeoutException}) is left in the class.
 */
class LockWaitSourceTest {

    private static final Path RACE_TEST = Path.of("src", "integrationTest", "java", "org", "veridger", "application",
            "RaceTest.java");
    private static final Pattern FIXED_WAIT = Pattern.compile(
            "Thread\\s*\\.\\s*sleep|\\.sleep\\(|TimeoutException|\\.get\\(\\s*\\d+\\s*,\\s*TimeUnit\\.(MILLI|MICRO|NANO)SECONDS");
    private static final Pattern AWAIT_WAITING = Pattern.compile("LockWaits\\.awaitWaitingFor\\(");

    @Test
    @DisplayName("REM-012: RaceTest holds transaction A, waits with LockWaits.awaitWaitingFor until B is blocked, then releases A: it has no fixed sleep and no TimeoutException timing assertion")
    void rem012_raceTestWaitsForTheLockNotForTheClock() throws IOException {
        String source = Files.readString(RACE_TEST);

        Matcher fixed = FIXED_WAIT.matcher(source);
        assertThat(fixed.find()).as("a fixed wait is left in RaceTest").isFalse();
        Matcher waits = AWAIT_WAITING.matcher(source);
        int count = 0;
        while (waits.find()) {
            count++;
        }
        assertThat(count).as("RaceTest waits for the lock of the database in its lock scenarios").isGreaterThanOrEqualTo(7);
    }
}
