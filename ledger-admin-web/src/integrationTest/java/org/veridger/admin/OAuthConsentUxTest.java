// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAW-06 to OAW-09: what the consent screen shows the owner and how it reacts to the keyboard and to a refused author,
 * and the error page that a browser that is not signed in sees.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthConsentUxTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";

    private final MockMvc mvc;

    private final OAuthAdminService oauthAdmin;

    private final Seeds seeds;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7785")
    @Test
    @DisplayName("OAW-06: the consent page is given what the decision needs: how the client was registered, the callback "
            + "host on its own, the requested scopes, and the permissions that can be chosen on each project")
    void oaw06_consentScreenIsGivenWhatTheDecisionNeeds() throws Exception {
        Seeded project = seeds.project();
        String clientId = registerDynamic("Remote Board");

        Page consent = Browser.signedIn(mvc).page(consentUri(clientId));

        assertThat(consent.component()).isEqualTo("oauth-consent");
        assertThat(consent.text("/client/clientName")).isEqualTo("Remote Board");
        assertThat(consent.text("/client/registrationKind")).isEqualTo("DCR");
        assertThat(consent.text("/redirectHost")).isEqualTo("127.0.0.1:54321");
        assertThat(consent.texts("/requestedScopes", "")).containsExactly("mcp:tools", "offline_access");
        assertThat(consent.texts("/projects", "/id")).contains(project.project());
        assertThat(consent.texts("/scopes", "")).contains("read", "issue_create");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7786")
    @Test
    @DisplayName("OAW-07: a client the owner registered is told apart from a self-registered one, and the public entry page "
            + "is given the same host and requested scopes")
    void oaw07_manualClientIsNotSelfDeclared() throws Exception {
        String clientId = oauthAdmin.registerManualClient(new ManualClientCommand("Owner Studio",
                List.of("https://studio.example.test/cb"), OAuthClientAuthMethod.NONE), OwnerIdentity.of("token:owner"))
                .client().clientId();
        Page consent = Browser.signedIn(mvc).page(UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId).queryParam("redirect_uri", "https://studio.example.test/cb")
                .queryParam("response_type", "code").queryParam("code_challenge", challenge())
                .queryParam("code_challenge_method", "S256").queryParam("scope", "mcp:tools")
                .build().toUriString());
        assertThat(consent.text("/client/registrationKind")).isEqualTo("MANUAL");
        assertThat(consent.text("/redirectHost")).isEqualTo("studio.example.test");
        assertThat(consent.texts("/requestedScopes", "")).containsExactly("mcp:tools");

        String dynamicId = registerDynamic("Entry Board");
        Page entry = new Browser(mvc).page(consentUri(dynamicId).replace("/oauth/authorize/consent", "/oauth/authorize"));
        assertThat(entry.text("/client/registrationKind")).isEqualTo("DCR");
        assertThat(entry.text("/client/clientName")).isEqualTo("Entry Board");
        assertThat(entry.text("/redirectHost")).isEqualTo("127.0.0.1:54321");
        assertThat(entry.texts("/requestedScopes", "")).containsExactly("mcp:tools", "offline_access");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7787")
    @Test
    @DisplayName("OAW-08: a refused session author is named as the field to change, with the sentence "
            + "of the failure and the input kept, for a wrong prefix and for an ID that is no session author at all")
    void oaw08_authorErrorNamesTheField() throws Exception {
        String clientId = registerDynamic("Field Client");
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(consentUri(clientId));
        String consentId = consentIdOf(owner.page(consentUri(clientId)));

        Page prefix = submit(owner, csrf, clientId, consentId, "local:wrong-prefix");
        assertThat(prefix.fieldErrors().get("author")).startsWith("The session author ID must start with oauth:");
        assertThat(prefix.text("/consentForm/author")).isEqualTo("local:wrong-prefix");
        assertThat(prefix.refusal()).contains("Some entries need a change.");

        Page format = submit(owner, csrf, clientId, consentIdOf(prefix), "oauth:has space");
        assertThat(format.fieldErrors().get("author")).startsWith("Use an ID of the form oauth:<name>");
        assertThat(format.text("/consentForm/author")).isEqualTo("oauth:has space");

        // no author (an empty field or none at all) is no format error: the consent picks the suggested session author
        for (String empty : Arrays.<@Nullable String>asList("", null)) {
            Page fresh = owner.page(consentUri(clientId));
            MultiValueMap<String, String> fields = Form.of("clientId", clientId, "redirectUri", CALLBACK_URI,
                    "responseType", "code", "state", "st", "codeChallenge", challenge(), "codeChallengeMethod", "S256",
                    "resource", RESOURCE_URI, "scope", "mcp:tools offline_access",
                    "consentId", consentIdOf(fresh), "decision", "approve");
            if (empty != null) {
                fields.add("author", empty);
            }
            owner.perform(owner.form("/oauth/authorize/consent", fields, csrf)).andExpect(status().isSeeOther());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10279")
    @Test
    @DisplayName("a consent page whose consent is no longer open is shown again with a new one, and its answer is accepted")
    void aRefusedConsentIsReplaced() throws Exception {
        String clientId = registerDynamic("Replaced Consent");
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(consentUri(clientId));

        Page refused = Page.of(owner.perform(owner.form("/oauth/authorize/consent", consent(clientId, "consent-gone"), csrf))
                .andExpect(status().isConflict()));
        String replaced = consentIdOf(refused);
        assertThat(replaced).isNotEqualTo("consent-gone");
        owner.perform(owner.form("/oauth/authorize/consent", consent(clientId, replaced), csrf)).andExpect(status().isSeeOther());
    }

    private static MultiValueMap<String, String> consent(String clientId, String consentId) throws Exception {
        return Form.of("clientId", clientId, "redirectUri", CALLBACK_URI, "responseType", "code", "state", "st",
                "codeChallenge", challenge(), "codeChallengeMethod", "S256", "resource", RESOURCE_URI,
                "scope", "mcp:tools offline_access", "consentId", consentId, "decision", "approve");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7788")
    @Test
    @DisplayName("OAW-09: the error page is told whether the browser is signed in, so that a browser that is not has no way "
            + "into the console on it")
    void oaw09_errorPageKnowsAnonymousFromOwner() throws Exception {
        Browser anonymous = new Browser(mvc);
        Page anonymousError = Page.of(anonymous.perform(anonymous.get("/oauth/authorize").param("client_id", "oc_missing"))
                .andExpect(status().isNotFound()));
        assertThat(anonymousError.component()).isEqualTo("error");
        assertThat(anonymousError.at("/status").asInt()).isEqualTo(404);
        assertThat(anonymousError.flag("/app/signedIn")).isFalse();
        assertThat(anonymousError.at("/app/projects").isEmpty()).isTrue();

        Browser owner = Browser.signedIn(mvc);
        Page ownerError = Page.of(owner.perform(owner.get("/oauth/authorize/consent").param("client_id", "oc_missing"))
                .andExpect(status().isNotFound()));
        assertThat(ownerError.component()).isEqualTo("error");
        assertThat(ownerError.flag("/app/signedIn")).isTrue();
    }

    private Page submit(Browser owner, String csrf, String clientId, String consentId, String author)
            throws Exception {
        return Page.of(owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "st",
                        "codeChallenge", challenge(),
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "consentId", consentId,
                        "author", author,
                        "decision", "approve"), csrf))
                .andExpect(status().isBadRequest()));
    }

    private static String consentIdOf(Page page) {
        return Objects.requireNonNull(page.text("/consentForm/consentId"), "the consent of the page");
    }

    /** A dynamically registered public client named {@code name} that redirects to {@link #CALLBACK_URI}. */
    private String registerDynamic(String name) {
        DcrOutcome outcome = oauthAdmin.registerDynamicClient(new DcrRequest(name, List.of(CALLBACK_URI),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), Integer.MAX_VALUE);
        assertThat(outcome).isInstanceOf(DcrOutcome.Registered.class);
        return ((DcrOutcome.Registered) outcome).client().client().clientId();
    }

    private static String consentUri(String clientId) throws Exception {
        return UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "st")
                .queryParam("code_challenge", challenge())
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", RESOURCE_URI)
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();
    }

    private static String challenge() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk".getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }
}
