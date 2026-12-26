// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.RecordingLoginDelay;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-050 and ADM-059 (security audit D1, D5, U6; changed by audit2 N1): the budget of token checks of all clients together does
 * not depend on the client address, and it slows the checks down instead of locking everybody out. Here two checks in
 * all are the budget and every check beyond it waits 300 ms: a client with a new address that never failed, the owner
 * with the right token, still logs in (a global lock would be a denial of service of the only login). The delay is recorded,
 * not slept ({@link RecordingLoginDelay}), so the test asserts the delay each check was given, not how long it took.
 */
@VeridgerKind("INT")
@AdminTest
class GlobalLockoutTest {

    private static final String WRONG = "wrong-wrong-wrong-wrong";
    private static final Duration DELAY = Duration.ofMillis(300);

    private final MockMvc mvc;

    private final MutableClock clock;

    private final RecordingLoginDelay delays;

    /** The time source of the product, which the tests replace by the ticker of the test clock. */
    private final LongSupplier ticker;

    GlobalLockoutTest(MockMvc mvc, MutableClock clock, RecordingLoginDelay delays,
            @Qualifier("monotonicNanos") LongSupplier ticker) {
        this.mvc = mvc;
        this.clock = clock;
        this.delays = delays;
        this.ticker = ticker;
    }

    private ResultActions bearer(Browser browser, String token) throws Exception {
        return browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    /** The delay that the one check made by {@code token} was given. */
    private Duration delayOf(String token, int expectedStatus) throws Exception {
        int before = delays.waits().size();
        bearer(new Browser(mvc), token).andExpect(status().is(expectedStatus));
        List<Duration> given = delays.waits().subList(before, delays.waits().size());
        assertThat(given).as("one decision for the check").hasSize(1);
        return given.getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7680")
    @Test
    @DisplayName("ADM-050 / LGN-004 / WCL-04 (changed by audit2 N1): after the budget of two checks from two addresses, the right token of a third address still logs in, given the delay; it is never 429; a wrong one is given the delay too; a success gives its count back and the delay ends with the window")
    void adm050_theBudgetSlowsDownAndNeverLocks() throws Exception {
        clock.advance(Duration.ofSeconds(61));
        for (int i = 0; i < 2; i++) {
            assertThat(delayOf(WRONG, 401)).as("within the budget").isZero();
        }

        assertThat(delayOf(AdminTestSettings.TOKEN, 200)).as("the right token is delayed, not refused").isEqualTo(DELAY);
        assertThat(delayOf(WRONG, 401)).as("a wrong token is answered as one, after the delay too").isEqualTo(DELAY);
        // the owner's own success gave its count back to the budget; the wrong one did not: still over the budget
        clock.advance(Duration.ofSeconds(59));
        assertThat(delayOf(AdminTestSettings.TOKEN, 200)).isEqualTo(DELAY);
        clock.advance(Duration.ofSeconds(2));
        assertThat(delayOf(AdminTestSettings.TOKEN, 200)).as("a new window: no delay").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7681")
    @Test
    @DisplayName("ADM-050 / LGN-004: checks older than the window do not add up across clients: the budget is not used up")
    void adm050_theWindowAppliesToTheBudgetToo() throws Exception {
        clock.advance(Duration.ofSeconds(120));
        bearer(new Browser(mvc), WRONG).andExpect(status().isUnauthorized());
        clock.advance(Duration.ofSeconds(61));
        bearer(new Browser(mvc), WRONG).andExpect(status().isUnauthorized());

        assertThat(delayOf(AdminTestSettings.TOKEN, 200)).as("the second check of the new window, the third of both").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7771")
    @Test
    @DisplayName("ADM-059: the window of the budget counts on a monotonic time source, which is that of the JVM in the product: a jump of the wall clock does not end the window, the check beyond the budget is still delayed, and the right token still logs in")
    void adm059_theWallClockDoesNotEndTheWindow() throws Exception {
        clock.advance(Duration.ofSeconds(61));
        delayOf(WRONG, 401);
        delayOf(WRONG, 401);

        clock.jumpWallClock(Duration.ofHours(2));
        try {
            assertThat(delayOf(AdminTestSettings.TOKEN, 200)).isEqualTo(DELAY);
        } finally {
            clock.jumpWallClock(Duration.ofHours(-2));
        }

        long before = System.nanoTime();
        assertThat(ticker.getAsLong()).isBetween(before, System.nanoTime());
    }
}
