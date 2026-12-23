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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * REM-012 (D3), the part in this module: the concurrent lock scenarios of {@code RaceTest} hold transaction A, wait until
 * PostgreSQL reports B blocked ({@code LockWaits.awaitWaitingFor}) and then release A. They do it themselves or through
 * {@code HeldTransaction.commitBefore}, whose own body is held to the same order. {@code HeldTransaction.commitAgainst} does not
 * count: it also lets a call go on that ended without waiting. No fixed sleep and no assertion that a future is still not done after
 * a fixed time ({@code TimeoutException}) is left in the class or in that method.
 */
@VeridgerKind("UNIT")
class LockWaitSourceTest {

    private static final Path SOURCES = Path.of("src", "integrationTest", "java", "org", "veridger", "application");
    private static final Path RACE_TEST = SOURCES.resolve("RaceTest.java");
    private static final Path HELD_TRANSACTION = SOURCES.resolve(Path.of("support", "HeldTransaction.java"));
    private static final Pattern FIXED_WAIT = Pattern.compile(
            "Thread\\s*\\.\\s*sleep|\\.sleep\\(|TimeoutException|\\.get\\(\\s*\\d+\\s*,\\s*TimeUnit\\.(MILLI|MICRO|NANO)SECONDS");
    /** A scenario that requires the wait: directly, or through the shared method that does. */
    private static final Pattern AWAIT_WAITING = Pattern.compile("LockWaits\\.awaitWaitingFor\\(|\\.commitBefore\\(");
    /** The body of the shared method, up to the brace that closes it. */
    private static final Pattern COMMIT_BEFORE = Pattern.compile("(?s) commitBefore\\([^{]*\\{(.*?)\\R {4}}");
    /** The second call starts, the database must show it waiting for the first, and only then is the first released. */
    private static final Pattern START_WAIT_RELEASE = Pattern.compile(
            "(?s)Parallel\\.start\\(second\\);\\s*LockWaits\\.awaitWaitingFor\\(ctx\\.jdbc\\(\\), holder\\);\\s*release\\(\\);");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0572")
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

        Matcher shared = COMMIT_BEFORE.matcher(Files.readString(HELD_TRANSACTION));
        assertThat(shared.find()).as("HeldTransaction.commitBefore, which the scenarios wait through").isTrue();
        assertThat(shared.group(1)).as("commitBefore requires the wait before it releases, with no fixed wait")
                .containsPattern(START_WAIT_RELEASE).doesNotContainPattern(FIXED_WAIT);
    }
}
