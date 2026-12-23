// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.RecordingLoginDelay;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-050 (security audit D1, D5; changed by audit2 N1): the budget of token checks of all clients together does not
 * depend on the client address, and it slows the checks down instead of locking everybody out. Here three checks in
 * all are the budget and every check beyond it waits 300 ms: a client with a new address that never failed, the owner
 * with the right token, still logs in (a global lock would be a denial of service of the only login). The delay is recorded,
 * not slept ({@link RecordingLoginDelay}), so the test asserts the delay each check was given, not how long it took.
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, properties = {AdminTestSettings.TOKEN_PROPERTY,
    AdminTestSettings.AGENT_TOKEN_PROPERTY, "ledger.admin.lockout.global-max-failures=3",
    "ledger.admin.lockout.global-delay=300ms", AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG,
    AdminTestSettings.NO_JMX})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, RecordingLoginDelay.Configuration.class})
class GlobalLockoutTest {

    private static final String WRONG = "wrong-wrong-wrong-wrong";
    private static final Duration DELAY = Duration.ofMillis(300);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private MutableClock clock;

    @Autowired
    private RecordingLoginDelay delays;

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
    @DisplayName("ADM-050 / LGN-004 / WCL-04 (changed by audit2 N1): after the budget of three checks from three addresses, the right token of a fourth address still logs in, given the delay; it is never 429; a wrong one is given the delay too; a success gives its count back and the delay ends with the window")
    void adm050_theBudgetSlowsDownAndNeverLocks() throws Exception {
        clock.advance(Duration.ofSeconds(61));
        for (int i = 0; i < 3; i++) {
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
        bearer(new Browser(mvc), WRONG).andExpect(status().isUnauthorized());
        clock.advance(Duration.ofSeconds(61));
        bearer(new Browser(mvc), WRONG).andExpect(status().isUnauthorized());
        bearer(new Browser(mvc), WRONG).andExpect(status().isUnauthorized());

        bearer(new Browser(mvc), AdminTestSettings.TOKEN).andExpect(status().isOk());
    }
}
