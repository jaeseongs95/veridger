// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.EnrolmentCodes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * LGN-001 and LGN-002: there is no lock by client address. Behind the
 * operator's proxy on the same host the remote address is the proxy for everybody, so a lock per address would lock the
 * owner out whenever anybody sent wrong credentials. Whatever number of wrong credentials came before, the right one
 * signs in.
 */
@VeridgerKind("INT")
@AdminTest
class NoClientLockTest {

    private static final String WRONG = "wrong-wrong-wrong-wrong";
    private static final String WRONG_CODE = "AAAA-AAAA-AAAA-AAAA-AAAA";
    private static final int MANY = 20;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private EnrolmentCodes enrolmentCodes;

    private ResultActions bearer(Browser browser, String token) throws Exception {
        return browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    /** {@link #MANY} wrong bearer tokens, each answered 401 UNAUTHORIZED. */
    private void failMany(Browser browser) throws Exception {
        for (int i = 0; i < MANY; i++) {
            bearer(browser, WRONG).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7775")
    @Test
    @DisplayName("LGN-001: after 20 wrong bearer tokens of one address every one was 401 UNAUTHORIZED (never 429) and the right token is 200; again after 20 more")
    void lgn001_theRightTokenAlwaysPasses() throws Exception {
        Browser browser = new Browser(mvc);

        failMany(browser);
        bearer(browser, AdminTestSettings.TOKEN).andExpect(status().isOk());
        failMany(browser);
        bearer(browser, AdminTestSettings.TOKEN).andExpect(status().isOk());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7776")
    @Test
    @DisplayName("LGN-001: the wrong tokens of one address do not touch another address, and a wrong token after the right one is 401 again")
    void lgn001_noAddressIsInvolved() throws Exception {
        Browser attacker = new Browser(mvc);
        failMany(attacker);

        bearer(new Browser(mvc), AdminTestSettings.TOKEN).andExpect(status().isOk());
        bearer(attacker, WRONG).andExpect(status().isUnauthorized());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7777")
    @Test
    @DisplayName("LGN-002: 20 wrong one-time codes lock nobody: the bearer is 200, and a code that was made signs in (the enrolment session)")
    void lgn002_wrongCodesDoNotLock() throws Exception {
        Browser browser = new Browser(mvc);
        for (int i = 0; i < MANY; i++) {
            browser.signInWithCode(WRONG_CODE).andExpect(status().is3xxRedirection())
                    .andExpect(header().string(HttpHeaders.LOCATION, containsString("/login?error=PASSKEY_CODE_INVALID")));
        }

        bearer(browser, AdminTestSettings.TOKEN).andExpect(status().isOk());
        browser.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/passkeys")));
        browser.perform(browser.get("/passkeys")).andExpect(status().isOk());
    }
}
