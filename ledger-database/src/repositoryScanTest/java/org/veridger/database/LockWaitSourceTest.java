// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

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
 * REM-012 (D3), the part in this module: the concurrent lock scenarios of {@code ReceiptAndJsonTest}, {@code CaseSequenceTest}
 * and {@code GrantStateTest} hold transaction A, wait until PostgreSQL reports B blocked ({@code LockWaits.awaitWaitingFor},
 * from the test fixtures of this module) and then release A. No fixed sleep and no assertion that a future is still not done
 * after a fixed time ({@code TimeoutException}) is left in them. {@code RaceTest} of the application module is checked there.
 */
@VeridgerKind("UNIT")
class LockWaitSourceTest {

    private static final Path TESTS = Path.of("src", "integrationTest", "java", "org", "veridger", "database");
    private static final Pattern FIXED_WAIT = Pattern.compile(
            "Thread\\s*\\.\\s*sleep|\\.sleep\\(|TimeoutException|\\.get\\(\\s*\\d+\\s*,\\s*TimeUnit\\.(MILLI|MICRO|NANO)SECONDS");
    private static final Pattern AWAIT_WAITING = Pattern.compile("LockWaits\\.awaitWaitingFor\\(");

    private static void requireWaitsForTheLock(String file) throws IOException {
        String source = Files.readString(TESTS.resolve(file));
        Matcher fixed = FIXED_WAIT.matcher(source);
        assertThat(fixed.find()).as("a fixed wait is left in %s", file).isFalse();
        assertThat(AWAIT_WAITING.matcher(source).find()).as("%s waits for the lock of the database", file).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6483")
    @Test
    @DisplayName("REM-012: ReceiptAndJsonTest, CaseSequenceTest and GrantStateTest wait for the lock with LockWaits.awaitWaitingFor and have no fixed sleep and no TimeoutException timing assertion")
    void rem012_theLockTestsWaitForTheLockNotForTheClock() throws IOException {
        requireWaitsForTheLock("ReceiptAndJsonTest.java");
        requireWaitsForTheLock("CaseSequenceTest.java");
        requireWaitsForTheLock("GrantStateTest.java");
    }
}
