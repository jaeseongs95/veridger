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
 * REM-012, the part in this module: the concurrent lock scenarios of {@code RaceTest} hold transaction A, wait until PostgreSQL
 * reports B blocked and then release A, most of them through {@code HeldTransaction.commitBefore}. That method keeps this order, and
 * neither it nor the class takes a future that is not done after a fixed time ({@code TimeoutException}) for a call that waits. That
 * no test sleeps is checked for every module in {@code TestCodeRulesTest}.
 */
@VeridgerKind("UNIT")
class LockWaitSourceTest {

    private static final Path SOURCES = Path.of("src", "integrationTest", "java", "org", "veridger", "application");
    private static final Path RACE_TEST = SOURCES.resolve("RaceTest.java");
    private static final Path HELD_TRANSACTION = SOURCES.resolve(Path.of("support", "HeldTransaction.java"));
    private static final Pattern TIMED_ASSERTION = Pattern.compile(
            "TimeoutException|\\.get\\(\\s*\\d+\\s*,\\s*TimeUnit\\.(MILLI|MICRO|NANO)SECONDS");
    /** The body of the shared method, up to the brace that closes it. */
    private static final Pattern COMMIT_BEFORE = Pattern.compile("(?s) commitBefore\\([^{]*\\{(.*?)\\R {4}}");
    /** The second call starts, the database must show it waiting for the first, and only then is the first released. */
    private static final Pattern START_WAIT_RELEASE = Pattern.compile(
            "(?s)Parallel\\.start\\(second\\);\\s*LockWaits\\.awaitWaitingFor\\(ctx\\.jdbc\\(\\), holder\\);\\s*release\\(\\);");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0572")
    @Test
    @DisplayName("REM-012: HeldTransaction.commitBefore releases transaction A only after LockWaits.awaitWaitingFor has seen B wait for it, and neither it nor RaceTest has a TimeoutException timing assertion")
    void rem012_raceTestWaitsForTheLockNotForTheClock() throws IOException {
        assertThat(Files.readString(RACE_TEST)).as("a timing assertion in RaceTest").doesNotContainPattern(TIMED_ASSERTION);

        Matcher shared = COMMIT_BEFORE.matcher(Files.readString(HELD_TRANSACTION));
        assertThat(shared.find()).as("HeldTransaction.commitBefore, which the scenarios wait through").isTrue();
        assertThat(shared.group(1)).as("commitBefore requires the wait before it releases")
                .containsPattern(START_WAIT_RELEASE).doesNotContainPattern(TIMED_ASSERTION);
    }
}
