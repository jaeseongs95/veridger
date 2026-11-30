// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.RecordingLoginDelay;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.testing.SoftwarePasskey;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testing.database.TestSchemaInitializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * LGN-004 and LGN-013 (defect D-0013): the three ways of presenting a credential, the admin token (bearer and form), the
 * one-time code ({@code EnrollmentTokenService}) and the passkey sign-in ({@code PasskeyLoginGuard}), draw on the one global
 * budget and give a success back, through their real paths. The budget is two checks per window and the delay is recorded,
 * not slept ({@link RecordingLoginDelay}), so a check that does not ask the budget, or does not give a success back, changes
 * what is recorded. Every test starts a new window (the test clock moves the ticker of the application).
 */
@ContextConfiguration(initializers = {TestSchemaInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, properties = {AdminTestSettings.TOKEN_PROPERTY,
    AdminTestSettings.AGENT_TOKEN_PROPERTY, "ledger.admin.lockout.global-max-failures=2",
    "ledger.admin.lockout.global-delay=300ms", AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG,
    AdminTestSettings.NO_JMX})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, RecordingLoginDelay.Configuration.class})
class BudgetPathsTest {

    private static final String WRONG_CODE = "AAAA-AAAA-AAAA-AAAA-AAAA";
    private static final Duration DELAY = Duration.ofMillis(300);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private MutableClock clock;

    @Autowired
    private RecordingLoginDelay delays;

    @Autowired
    private EnrolmentCodes enrolmentCodes;

    /** A new window, and the number of delays recorded before the test starts. */
    private int freshWindow() {
        clock.advance(Duration.ofSeconds(61));
        return delays.waits().size();
    }

    private List<Duration> since(int start) {
        return delays.waits().subList(start, delays.waits().size());
    }

    private ResultActions bearer(String token) throws Exception {
        Browser browser = new Browser(mvc);
        return browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static MockHttpServletRequestBuilder post(Browser browser, String path, String csrf, String json) {
        var request = MockMvcRequestBuilders.post(java.net.URI.create(path)).session(browser.session()).accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON).header("X-CSRF-TOKEN", csrf).with(r -> {
                    r.setRemoteAddr(browser.address());
                    return r;
                });
        return json == null ? request : request.content(json);
    }

    private static String loginBody(SoftwarePasskey.Assertion assertion) {
        return "{\"id\":\"" + assertion.credentialId() + "\",\"rawId\":\"" + assertion.credentialId()
                + "\",\"response\":{\"authenticatorData\":\"" + assertion.authenticatorData() + "\",\"clientDataJSON\":\""
                + assertion.clientDataJson() + "\",\"signature\":\"" + assertion.signature()
                + "\"},\"credType\":\"public-key\",\"clientExtensionResults\":{}}";
    }

    /** One sign-in with a passkey through the endpoints, by the passkey given: the status of {@code /login/webauthn}. */
    private int signInWith(SoftwarePasskey passkey) throws Exception {
        return signInWith(passkey, "/login/webauthn");
    }

    /** The same at the given path of the sign-in (the path as the client wrote it: a letter may be percent-encoded). */
    private int signInWith(SoftwarePasskey passkey, String loginPath) throws Exception {
        Browser browser = new Browser(mvc);
        String csrf = browser.csrfOf("/login");
        MvcResult options = browser.perform(post(browser, "/webauthn/authenticate/options", csrf, null)).andReturn();
        String challenge = JsonPath.read(options.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion assertion = passkey.assertion(challenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        return browser.perform(post(browser, loginPath, csrf, loginBody(assertion))).andReturn().getResponse().getStatus();
    }

    @Test
    @DisplayName("LGN-013 (a): two wrong one-time codes use the budget up (no delay for them), then the right token as a bearer is delayed and still logs in: the code path draws on the one budget")
    void lgn013_wrongCodesUseTheBudget() throws Exception {
        int start = freshWindow();
        Browser browser = new Browser(mvc);
        browser.signInWithCode(WRONG_CODE).andExpect(status().is3xxRedirection());
        browser.signInWithCode(WRONG_CODE).andExpect(status().is3xxRedirection());

        bearer(AdminTestSettings.TOKEN).andExpect(status().isOk());

        assertThat(since(start)).containsExactly(Duration.ZERO, Duration.ZERO, DELAY);
    }

    @Test
    @DisplayName("LGN-013 (b): two wrong passkey assertions use the budget up, then the right token as a bearer is delayed and still logs in: the passkey path draws on the one budget")
    void lgn013_wrongAssertionsUseTheBudget() throws Exception {
        int start = freshWindow();
        assertThat(signInWith(new SoftwarePasskey())).isGreaterThanOrEqualTo(400);
        assertThat(signInWith(new SoftwarePasskey())).isGreaterThanOrEqualTo(400);

        bearer(AdminTestSettings.TOKEN).andExpect(status().isOk());

        assertThat(since(start)).containsExactly(Duration.ZERO, Duration.ZERO, DELAY);
    }

    @Test
    @DisplayName("LGN-013 (c): a right passkey sign-in gives its count back: three of them in a row (the budget is two) are never delayed, and nothing is delayed after them")
    void lgn013_aPasskeySuccessGivesTheBudgetBack() throws Exception {
        int start = freshWindow();

        for (int i = 0; i < 3; i++) {
            assertThat(signInWith(TestPasskeys.OWNER)).isLessThan(400);
        }
        bearer(AdminTestSettings.TOKEN).andExpect(status().isOk());

        assertThat(since(start)).containsExactly(Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO);
    }

    @Test
    @DisplayName("LGN-013 (d): a right one-time code gives its count back: three of them in a row are never delayed")
    void lgn013_aCodeSuccessGivesTheBudgetBack() throws Exception {
        int start = freshWindow();

        for (int i = 0; i < 3; i++) {
            new Browser(mvc).signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection());
        }
        bearer(AdminTestSettings.TOKEN).andExpect(status().isOk());

        assertThat(since(start)).containsExactly(Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO);
    }

    @Test
    @DisplayName("LGN-016 (D-0061): the passkey sign-in is counted at the path of the framework's own matching: two wrong assertions at /login/%77ebauthn (a letter percent-encoded, which the framework reads as /login/webauthn) use the budget up like the plain path, and a bearer after them is delayed")
    void lgn013_aPercentEncodedPathIsCounted() throws Exception {
        int start = freshWindow();
        assertThat(signInWith(new SoftwarePasskey(), "/login/%77ebauthn")).isGreaterThanOrEqualTo(400);
        assertThat(signInWith(new SoftwarePasskey(), "/login/%77ebauthn")).isGreaterThanOrEqualTo(400);

        bearer(AdminTestSettings.TOKEN).andExpect(status().isOk());

        assertThat(since(start)).containsExactly(Duration.ZERO, Duration.ZERO, DELAY);
    }
}
