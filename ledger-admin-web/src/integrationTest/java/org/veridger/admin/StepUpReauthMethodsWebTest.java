// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.veridger.admin.support.PasskeyCeremonies.post;

import lombok.RequiredArgsConstructor;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.reauth.ReauthSession;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.PasskeyCeremonies;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.testing.SoftwarePasskey;
import org.veridger.testplatform.database.StoredRows;

/**
 * Verifies passkey WebAuthn assertion step-up re-authentication, including method-downgrade refusal and bad-assertion
 * rejection. The OpenID Connect step-up is verified end to end against a provider in {@code OidcTest}.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
// alone: every connection is revoked, and the token policy of the server is reset
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class StepUpReauthMethodsWebTest {

    private final MockMvc mvc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7884")
    @Test
    @DisplayName("Passkey-signed-in owner completes WebAuthn step-up re-auth, rejects bad assertions, and cannot downgrade to token re-auth")
    void passkeyStepUpAssertionAndNoMethodDowngrade() throws Exception {
        Browser passkeyOwner = PasskeyCeremonies.signIn(mvc, TestPasskeys.OWNER);
        String csrf = passkeyOwner.csrfOf("/oauth");

        // Cannot bypass passkey step-up by posting to /reauth/token
        passkeyOwner.perform(passkeyOwner.form("/reauth/token", Form.of(
                        "token", AdminTestSettings.TOKEN,
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());

        // Sensitive action is still blocked before passkey verification
        passkeyOwner.perform(passkeyOwner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Before passkey verify",
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // Wrong passkey assertion is refused with 401
        MvcResult badOptions = passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/options", csrf, null))
                .andExpect(status().isOk())
                .andReturn();
        String badChallenge = JsonPath.read(badOptions.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion wrongAssertion = new SoftwarePasskey()
                .assertion(badChallenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/verify", csrf,
                        assertionJson(wrongAssertion)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PASSKEY_ASSERTION_INVALID"));

        // Valid owner passkey assertion completes step-up and unlocks revoke-all
        MvcResult goodOptions = passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/options", csrf, null))
                .andExpect(status().isOk())
                .andReturn();
        String goodChallenge = JsonPath.read(goodOptions.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion goodAssertion = TestPasskeys.OWNER
                .assertion(goodChallenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/verify", csrf,
                        assertionJson(goodAssertion)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));

        passkeyOwner.perform(passkeyOwner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Verified with passkey",
                        "returnTo", "/oauth?tab=connections"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=connections&limit=25"));

        // the revocation spent the passkey re-authentication: the same action again needs a new one
        passkeyOwner.perform(passkeyOwner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Second revocation on the same proof",
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10267")
    @Test
    @DisplayName("a refused form says that its attempt used up the re-authentication, so that the owner verifies again first; "
            + "one that spent none does not say so")
    void aRefusalSaysThatTheReauthenticationIsUsedUp() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");
        MultiValueMap<String, String> outdated = Form.of("shown", "read before");

        assertThat(Page.of(owner.perform(owner.form("/oauth/token-policy/reset", outdated, csrf)
                .requestAttr(ReauthSession.SPENT_ATTR, true)).andExpect(status().isConflict())).flag("/app/reauthSpent")).isTrue();
        assertThat(Page.of(owner.perform(owner.form("/oauth/token-policy/reset", outdated, csrf))
                .andExpect(status().isConflict())).flag("/app/reauthSpent")).isFalse();
    }

    private static String assertionJson(SoftwarePasskey.Assertion assertion) {
        return "{\"id\":\"" + assertion.credentialId() + "\",\"rawId\":\"" + assertion.credentialId()
                + "\",\"response\":{\"authenticatorData\":\"" + assertion.authenticatorData()
                + "\",\"clientDataJSON\":\"" + assertion.clientDataJson()
                + "\",\"signature\":\"" + assertion.signature() + "\"}}";
    }
}
