// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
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
import org.veridger.testplatform.database.StoredRows;

/**
 * ODX-03: the choices of a refused consent come back to the page. How the page lays them out is tested with its components.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthScreenLayoutTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";

    private final MockMvc mvc;

    private final OAuthAdminService oauthAdmin;

    private final Seeds seeds;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7798")
    @Test
    @DisplayName("ODX-03: after a refused submission the page is given the choices that were made, and no others")
    void odx03_keptChoicesAreGivenBack() throws Exception {
        Seeded chosen = seeds.project();
        Seeded untouched = seeds.project();
        String clientId = registerDynamic();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(consentUri(clientId));
        MultiValueMap<String, String> fields = Form.of("clientId", clientId, "redirectUri", CALLBACK_URI,
                "responseType", "code", "state", "st", "codeChallenge", challenge(), "codeChallengeMethod", "S256",
                "resource", RESOURCE_URI, "scope", "mcp:tools offline_access",
                "consentId", Objects.requireNonNull(owner.page(consentUri(clientId)).text("/consentForm/consentId")),
                "author", "local:refused", "decision", "approve");
        fields.add("projectScopes", chosen.project() + ":issue_create");
        fields.add("projectScopes", chosen.project() + ":verify");

        Page page = Page.of(owner.perform(owner.form("/oauth/authorize/consent", fields, csrf))
                .andExpect(status().isBadRequest()));

        assertThat(page.texts("/consentForm/selectedProjectScopes", ""))
                .containsExactlyInAnyOrder(chosen.project() + ":issue_create", chosen.project() + ":verify");
        assertThat(page.texts("/projects", "/id")).contains(chosen.project(), untouched.project());
    }

    private String registerDynamic() {
        DcrOutcome outcome = oauthAdmin.registerDynamicClient(new DcrRequest("Kept Board", List.of(CALLBACK_URI),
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
