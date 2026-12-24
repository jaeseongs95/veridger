// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.RecordingLoginDelay;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-070 (audit2 N1; changed by LGN-005, LGN-006): a flood of wrong tokens, from many clients or from one, slows the checks
 * down and never keeps the owner out, and no client is locked. The budget is 8 checks per window and a check beyond it waits
 * 0.4 seconds. The delay is recorded, not slept ({@link RecordingLoginDelay}): which checks were delayed is what the throttle
 * decided, not what a clock measured, so a slow machine cannot make a quick check look delayed. The test starts a new window
 * (the test clock moves the ticker of the application).
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, properties = {AdminTestSettings.TOKEN_PROPERTY,
    AdminTestSettings.AGENT_TOKEN_PROPERTY, "ledger.admin.lockout.global-max-failures=8",
    "ledger.admin.lockout.global-delay=400ms", AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG,
    AdminTestSettings.NO_JMX})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, RecordingLoginDelay.Configuration.class})
class GlobalThrottleTest {

    private static final String WRONG = "wrong-wrong-wrong-wrong";
    private static final Duration DELAY = Duration.ofMillis(400);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private org.springframework.core.env.Environment environment;

    @Autowired
    private MutableClock clock;

    @Autowired
    private RecordingLoginDelay delays;

    private int attempt(String address, String token) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                })).andReturn().getResponse().getStatus();
    }

    /** A new window, and the number of delays recorded before it. */
    private int freshWindow() {
        clock.advance(Duration.ofSeconds(61));
        return delays.waits().size();
    }

    private List<Duration> since(int start) {
        return delays.waits().subList(start, delays.waits().size());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7683")
    @Test
    @DisplayName("ADM-070 / WCL-02 (changed by LGN-005): after a flood of wrong tokens from 12 clients (more than the budget of 8), the owner's right token from another client logs in (200, given the delay), and a client that kept going is answered 401 each time, never 429, and its right token is 200")
    void adm070_theOwnerStillLogsInAfterTheFlood() throws Exception {
        int start = freshWindow();
        for (int i = 1; i <= 12; i++) {
            assertThat(attempt("10.202.0." + i, WRONG)).isEqualTo(401);
        }

        int owner = attempt("10.203.0.1", AdminTestSettings.TOKEN);

        assertThat(owner).isEqualTo(200);
        assertThat(since(start)).as("8 within the budget, 4 beyond it, then the owner beyond it too").containsExactly(
                Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO,
                Duration.ZERO, DELAY, DELAY, DELAY, DELAY, DELAY);
        for (int again = 0; again < 5; again++) {
            assertThat(attempt("10.202.0.1", WRONG)).as("a client that goes on failing is not locked").isEqualTo(401);
        }
        assertThat(attempt("10.202.0.1", AdminTestSettings.TOKEN)).as("its right token still logs in").isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7685")
    @Test
    @DisplayName("REM-006: virtual threads are enabled so blocking LoginDelay.await does not tie up platform threads")
    void rem006_virtualThreadsEnabled() {
        assertThat(environment.getProperty("spring.threads.virtual.enabled", Boolean.class)).isTrue();
    }
}
