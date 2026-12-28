// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;

/**
 * OAW-06 to OAW-09: what the consent screen shows the owner and how it reacts to the keyboard and to a refused author,
 * and the error page that a browser that is not signed in sees.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class OAuthConsentUxTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";
    private static final Pattern SUBMIT_BUTTON = Pattern.compile("<button type=\"submit\" name=\"decision\" value=\"([a-z]+)\"");
    private static final Pattern CONSENT_ID = Pattern.compile("name=\"consentId\"\\s+value=\"([^\"]+)\"");

    private final MockMvc mvc;

    private final OAuthAdminService oauthAdmin;

    private final Seeds seeds;

    private final ProjectService projects;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7785")
    @Test
    @DisplayName("OAW-06: the consent form submits approve when Enter is pressed (approve is its first submit button, deny the "
            + "second); a dynamically registered client carries the self-declared warning, the callback host is shown on "
            + "its own, each scope is described, the read notice is there, and the permissions are grouped by project in "
            + "fieldsets with a legend and a description per permission, in English and Korean")
    void oaw06_consentScreenGivesWhatTheDecisionNeeds() throws Exception {
        Seeded project = seeds.project();
        String clientId = registerDynamic("Remote Board");
        Browser owner = Browser.signedIn(mvc);

        String html = owner.perform(owner.get(consentUri(clientId))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(submitButtons(html)).containsExactly("approve", "deny");
        // the denial needs no author: the browser does not hold it back on the required author field
        assertThat(html).contains("value=\"deny\" id=\"oauth-deny\" class=\"secondary\" formnovalidate");
        assertThat(html)
                .contains("id=\"oauth-self-declared\"")
                .contains("Remote Board registered itself with this server")
                .contains("<strong class=\"oauth-host\">127.0.0.1:54321</strong>")
                .contains("Call the ledger tools of this server as the session author below")
                .contains("Stay connected without asking you again")
                .contains("id=\"oauth-read-notice\"")
                .contains("can only call ledger_whoami")
                .contains("<fieldset class=\"scope-fieldset oauth-project\">")
                .contains("<code>" + project.project() + "</code>")
                .contains("value=\"" + project.project() + ":read\"")
                .contains("value=\"" + project.project() + ":issue_create\"")
                .contains("class=\"scope-chip-desc\">Register new issues</span>")
                .doesNotContain("scope-checkboxes")
                .doesNotContain("checkbox-inline");

        String korean = owner.perform(owner.get(consentUri(clientId)).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(korean)
                .contains("Remote Board은(는) 이 서버에 스스로 등록한 클라이언트입니다")
                .contains("승인하면 브라우저가 인가 결과를 보내는 곳")
                .contains("아래 세션 작성자로 이 서버의 장부 도구를 호출합니다")
                .contains("다시 묻지 않고 연결을 유지합니다")
                .contains("프로젝트 권한이 하나도 없으면 이 세션은 ledger_whoami만 호출할 수 있습니다");
        assertThat(submitButtons(korean)).containsExactly("approve", "deny");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10504")
    @Test
    @DisplayName("the buttons that the consent page repeats for each project name their project to a screen reader")
    void theRepeatedButtonsOfTheConsentPageNameTheirProject() throws Exception {
        String id = seeds.project().project();
        String name = projects.list().stream().filter(listed -> id.equals(listed.id().value())).findFirst().orElseThrow()
                .displayName();
        String clientId = registerDynamic("Named Board");
        Browser owner = Browser.signedIn(mvc);

        String html = owner.perform(owner.get(consentUri(clientId))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("aria-label=\"Select all: " + name + "\"", "aria-label=\"Clear all: " + name + "\"",
                "aria-label=\"Save current selection as preset: " + name + "\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7786")
    @Test
    @DisplayName("OAW-07: a client the owner registered has no self-declared warning, and the public entry page shows the "
            + "same host and scope descriptions")
    void oaw07_manualClientHasNoSelfDeclaredWarning() throws Exception {
        String clientId = oauthAdmin.registerManualClient(new ManualClientCommand("Owner Studio",
                List.of("https://studio.example.test/cb"), OAuthClientAuthMethod.NONE), OwnerIdentity.of("token:owner"))
                .client().clientId();
        Browser owner = Browser.signedIn(mvc);
        String consent = owner.perform(owner.get(UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                        .queryParam("client_id", clientId).queryParam("redirect_uri", "https://studio.example.test/cb")
                        .queryParam("response_type", "code").queryParam("code_challenge", challenge())
                        .queryParam("code_challenge_method", "S256").queryParam("scope", "mcp:tools")
                        .build().toUriString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(consent).doesNotContain("id=\"oauth-self-declared\"")
                .contains("<strong class=\"oauth-host\">studio.example.test</strong>")
                .contains("Call the ledger tools of this server").doesNotContain("Stay connected without asking you again");

        String dynamicId = registerDynamic("Entry Board");
        Browser anonymous = new Browser(mvc);
        String entry = anonymous.perform(anonymous.get(consentUri(dynamicId).replace("/oauth/authorize/consent",
                        "/oauth/authorize")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(entry).contains("id=\"oauth-self-declared\"").contains("Entry Board registered itself")
                .contains("<strong class=\"oauth-host\">127.0.0.1:54321</strong>")
                .contains("Stay connected without asking you again");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7787")
    @Test
    @DisplayName("OAW-08: a refused session author is shown next to its field (aria-invalid, aria-describedby, the sentence "
            + "of the failure) with the input kept, for a wrong prefix and for an ID that is no session author at all")
    void oaw08_authorErrorIsShownAtTheField() throws Exception {
        String clientId = registerDynamic("Field Client");
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(consentUri(clientId));
        String consentHtml = owner.perform(owner.get(consentUri(clientId))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String consentId = extractConsentId(consentHtml);

        String prefix = submit(owner, csrf, clientId, consentId, "local:wrong-prefix");
        assertThat(prefix)
                .contains("aria-invalid=\"true\"")
                .contains("aria-describedby=\"oauth-author-hint oauth-author-error\"")
                .contains("id=\"oauth-author-error\" class=\"field-error\">The session author ID must start with oauth:")
                .contains("value=\"local:wrong-prefix\"")
                .contains("Some entries need a change.");

        String format = submit(owner, csrf, clientId, extractConsentId(prefix), "oauth:has space");
        assertThat(format)
                .contains("aria-invalid=\"true\"")
                .contains("id=\"oauth-author-error\" class=\"field-error\">Use an ID of the form oauth:&lt;name&gt;")
                .contains("value=\"oauth:has space\"");

        // no author (an empty field or none at all) is no format error: the consent picks the suggested session author
        for (String empty : Arrays.<@Nullable String>asList("", null)) {
            String freshHtml = owner.perform(owner.get(consentUri(clientId))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            MultiValueMap<String, String> fields = Form.of("clientId", clientId, "redirectUri", CALLBACK_URI,
                    "responseType", "code", "state", "st", "codeChallenge", challenge(), "codeChallengeMethod", "S256",
                    "resource", RESOURCE_URI, "scope", "mcp:tools offline_access",
                    "consentId", extractConsentId(freshHtml), "decision", "approve");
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

        String refused = owner.perform(owner.form("/oauth/authorize/consent", consent(clientId, "consent-gone"), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        String replaced = extractConsentId(refused);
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
    @DisplayName("OAW-09: the error page of a browser that is not signed in has no sidebar, no menu button and no sign-out; "
            + "the error page of the signed-in owner keeps them")
    void oaw09_anonymousErrorPageHasNoConsoleChrome() throws Exception {
        Browser anonymous = new Browser(mvc);
        String anonymousError = anonymous.perform(anonymous.get("/oauth/authorize").param("client_id", "oc_missing"))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(anonymousError).contains("badge-FAIL")
                .doesNotContain("id=\"sidebar\"").doesNotContain("id=\"sidebar-open\"")
                .doesNotContain("action=\"/logout\"");

        Browser owner = Browser.signedIn(mvc);
        String ownerError = owner.perform(owner.get("/oauth/authorize/consent").param("client_id", "oc_missing"))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(ownerError).contains("badge-FAIL").contains("id=\"sidebar\"").contains("action=\"/logout\"");
    }

    private String submit(Browser owner, String csrf, String clientId, String consentId, String author)
            throws Exception {
        return owner.perform(owner.form("/oauth/authorize/consent", Form.of(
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
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
    }

    private static String extractConsentId(String html) {
        Matcher matcher = CONSENT_ID.matcher(html);
        assertThat(matcher.find()).as("hidden consentId input").isTrue();
        return matcher.group(1);
    }

    private static List<String> submitButtons(String html) {
        Matcher matcher = SUBMIT_BUTTON.matcher(html);
        List<String> values = new ArrayList<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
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
