// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StreamUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.domain.rule.Scope;

/**
 * ODX-02 to ODX-05: the layout of the consent page with many projects (a closed group per project, the decision always
 * within reach and the first submit button the approval) and of the {@code /oauth} console tables (long IDs shortened,
 * kept whole for copying and reading), and the redirect URI rule the console states.
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = "ledger.admin.oauth.enabled=true")
class OAuthScreenLayoutTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";
    private static final Pattern SUBMIT_BUTTON = Pattern.compile("<button type=\"submit\"[^>]*value=\"([a-z]+)\"");
    private static final Pattern CONSENT_ID = Pattern.compile("name=\"consentId\"\\s+value=\"([^\"]+)\"");
    private static final Pattern PROJECT_GROUP = Pattern.compile(
            "<fieldset class=\"scope-fieldset oauth-project\">\\s*<legend>\\s*<span>([^<]*)</span>\\s*<code>([^<]*)</code>\\s*"
                    + "</legend>\\s*<details class=\"oauth-project-scopes\"( open=\"open\")?>\\s*<summary>(.*?)</summary>",
            Pattern.DOTALL);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private OAuthAdminService oauthAdmin;

    @Autowired
    private Seeds seeds;

    @Autowired
    private JdbcClient jdbc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7797")
    @Test
    @DisplayName("ODX-02: with six projects the consent page puts each project in a fieldset with its legend and a closed "
            + "group whose summary counts the chosen permissions (0 of 13); the note is asked before the projects; the "
            + "two buttons are in one action bar after the projects that says what the approval does, approve first "
            + "(the default of Enter) and deny second, in English and Korean")
    void odx02_manyProjectsStayCompactAndTheDecisionStaysInReach() throws Exception {
        List<Seeded> six = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            six.add(seeds.project());
        }
        String clientId = registerDynamic("Layout Board");
        Browser owner = Browser.signedIn(mvc);
        int scopes = Scope.assignable().size();

        String html = owner.perform(owner.get(consentUri(clientId))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Group> groups = groups(html);
        assertThat(groups).hasSize(count(html, "<fieldset")).hasSize(count(html, "<legend>"));
        for (Seeded project : six) {
            Group group = groups.stream().filter(g -> g.code().equals(project.project())).findFirst().orElseThrow();
            assertThat(group.open()).as("the group of %s is closed at first", project.project()).isFalse();
            assertThat(group.summary()).contains("Permissions in this project").contains("0 of " + scopes + " chosen");
        }
        assertThat(groups).allSatisfy(group -> assertThat(group.open()).isFalse());
        assertThat(html).doesNotContain("<details class=\"oauth-project-scopes\" open");
        assertThat(count(html, "name=\"projectScopes\"")).isEqualTo(groups.size() * scopes);

        int note = html.indexOf("id=\"oauth-note\"");
        int firstGroup = html.indexOf("<fieldset class=\"scope-fieldset oauth-project\">");
        int lastGroup = html.lastIndexOf("</fieldset>");
        int bar = html.indexOf("<div class=\"form-actions oauth-consent-actions\">");
        assertThat(note).isPositive().isLessThan(firstGroup);
        assertThat(bar).isGreaterThan(lastGroup);
        int formEnd = html.indexOf("</form>", bar);
        assertThat(formEnd).isGreaterThan(bar);

        String actions = html.substring(bar, formEnd);
        assertThat(actions)
                .contains("id=\"oauth-consent-summary\"")
                .contains("Approving lets Layout Board connect as the session author above, with the project permissions "
                        + "you chose; the browser then returns to 127.0.0.1:54321.")
                .contains("aria-describedby=\"oauth-consent-summary\"");
        assertThat(submitButtons(html.substring(html.indexOf("id=\"oauth-consent-form\"")))).containsExactly("approve",
                "deny");
        assertThat(submitButtons(actions)).containsExactly("approve", "deny");

        String korean = owner.perform(owner.get(consentUri(clientId)).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(groups(korean)).hasSameSizeAs(groups).allSatisfy(group -> {
            assertThat(group.open()).isFalse();
            assertThat(group.summary()).contains("이 프로젝트의 권한").contains("0/" + scopes + "개 선택");
        });
        assertThat(korean).contains("승인하면 Layout Board이(가) 위의 세션 작성자로 연결되며 고른 프로젝트 권한을 받습니다. "
                + "그다음 브라우저는 127.0.0.1:54321(으)로 돌아갑니다.");
        assertThat(submitButtons(korean.substring(korean.indexOf("id=\"oauth-consent-form\"")))).containsExactly("approve",
                "deny");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7798")
    @Test
    @DisplayName("ODX-03: after a refused submission the group of each project that holds a kept choice is open and counts "
            + "it, its boxes stay checked, and the groups without a choice stay closed")
    void odx03_keptChoicesAreNeverHiddenInAClosedGroup() throws Exception {
        Seeded chosen = seeds.project();
        Seeded untouched = seeds.project();
        String clientId = registerDynamic("Kept Board");
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(consentUri(clientId));
        String initialHtml = owner.perform(owner.get(consentUri(clientId))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Matcher consentMatcher = CONSENT_ID.matcher(initialHtml);
        assertThat(consentMatcher.find()).isTrue();
        MultiValueMap<String, String> fields = Form.of("clientId", clientId, "redirectUri", CALLBACK_URI,
                "responseType", "code", "state", "st", "codeChallenge", challenge(), "codeChallengeMethod", "S256",
                "resource", RESOURCE_URI, "scope", "mcp:tools offline_access",
                "consentId", consentMatcher.group(1), "author", "local:refused",
                "decision", "approve");
        fields.add("projectScopes", chosen.project() + ":issue_create");
        fields.add("projectScopes", chosen.project() + ":verify");

        String html = owner.perform(owner.form("/oauth/authorize/consent", fields, csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        List<Group> groups = groups(html);
        Group open = groups.stream().filter(g -> g.code().equals(chosen.project())).findFirst().orElseThrow();
        Group closed = groups.stream().filter(g -> g.code().equals(untouched.project())).findFirst().orElseThrow();
        assertThat(open.open()).isTrue();
        assertThat(open.summary()).contains("2 of " + Scope.assignable().size() + " chosen");
        assertThat(closed.open()).isFalse();
        assertThat(closed.summary()).contains("0 of ");
        assertThat(groups).filteredOn(Group::open).containsExactly(open);
        assertThat(html).containsPattern("value=\"" + chosen.project() + ":issue_create\"\\s+checked=\"checked\"")
                .containsPattern("value=\"" + chosen.project() + ":verify\"\\s+checked=\"checked\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7799")
    @Test
    @DisplayName("ODX-04: the client and token family tables of /oauth use the fitted OAuth table, each client ID and family "
            + "ID is shortened in a box whose title is the whole ID beside a copy button that names it, and the style "
            + "sheet fixes the table layout, clips the ID with an ellipsis and keeps the consent action bar in view")
    void odx04_consoleTablesFitAndKeepWholeIds() throws Exception {
        String clientId = registerDynamic("Table Board");
        String familyId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES (
                    :fid, :cid, 'oauth:table-web', :res, 'mcp:tools offline_access', 'token:owner',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                )
                """).param("fid", familyId).param("cid", clientId).param("res", RESOURCE_URI).update();
        Browser owner = Browser.signedIn(mvc);

        String html = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(count(html, "<table class=\"oauth-table oauth-clients-table adaptive-table\" role=\"table\">")).isEqualTo(1);
        assertThat(count(html, "<table class=\"oauth-table oauth-families-table adaptive-table\" role=\"table\">")).isEqualTo(1);
        assertThat(html)
                .contains("<span class=\"oauth-id\" title=\"" + familyId + "\"><code>" + familyId + "</code></span>")
                .contains("<span class=\"oauth-id\" title=\"" + clientId + "\"><code>" + clientId + "</code></span>")
                .contains("aria-label=\"Copy family ID " + familyId + "\"")
                .contains("aria-label=\"Copy client ID " + clientId + "\"");
        String families = html.substring(html.indexOf("oauth-families-table"));
        assertThat(families).doesNotContain("cell-nowrap");

        String korean = owner.perform(owner.get("/oauth").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains("클라이언트 ID " + clientId + " 복사").contains("계열 ID " + familyId + " 복사");

        String css = pagesCss();
        assertThat(rule(css, ".oauth-table")).contains("table-layout: fixed");
        assertThat(rule(css, ".oauth-id")).contains("text-overflow: ellipsis").contains("white-space: nowrap")
                .contains("overflow: hidden");
        assertThat(rule(css, ".oauth-consent-actions")).contains("position: sticky").contains("bottom: 0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7800")
    @Test
    @DisplayName("ODX-05: the redirect URI hint of the console states the rule of the code (https, or http on 127.0.0.1, "
            + "[::1] or localhost, without a fragment) and names no custom URI scheme, in English and Korean")
    void odx05_redirectHintStatesTheRuleOfTheCode() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String korean = owner.perform(owner.get("/oauth").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        String hint = hint(html);
        assertThat(hint).contains("https://").contains("http://127.0.0.1").contains("http://[::1]")
                .contains("http://localhost").contains("fragment").doesNotContainIgnoringCase("custom")
                .doesNotContainIgnoringCase("scheme");
        String koreanHint = hint(korean);
        assertThat(koreanHint).contains("https://").contains("http://127.0.0.1").contains("http://[::1]")
                .contains("http://localhost").contains("프래그먼트").doesNotContain("커스텀").doesNotContain("스킴");
    }

    private record Group(String name, String code, boolean open, String summary) {
    }

    private static List<Group> groups(String html) {
        Matcher matcher = PROJECT_GROUP.matcher(html);
        List<Group> groups = new ArrayList<>();
        while (matcher.find()) {
            groups.add(new Group(matcher.group(1), matcher.group(2), matcher.group(3) != null,
                    matcher.group(4).replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").strip()));
        }
        return groups;
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            count++;
        }
        return count;
    }

    private static List<String> submitButtons(String html) {
        int end = html.indexOf("</form>");
        String form = end < 0 ? html : html.substring(0, end);
        Matcher matcher = SUBMIT_BUTTON.matcher(form);
        List<String> values = new ArrayList<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    private static String hint(String html) {
        int start = html.indexOf("id=\"oauth-redirects-hint\"");
        assertThat(start).isPositive();
        return html.substring(html.indexOf('>', start) + 1, html.indexOf("</p>", start));
    }

    /** The declarations of the first rule of the style sheet whose selector list is exactly the given selector. */
    private static String rule(String css, String selector) {
        Matcher matcher = Pattern.compile("(?m)^\\s*" + Pattern.quote(selector) + "\\s*\\{([^}]*)}").matcher(css);
        assertThat(matcher.find()).as("a rule for %s", selector).isTrue();
        return matcher.group(1);
    }

    private static String pagesCss() throws IOException {
        try (InputStream in = new ClassPathResource("static/css/pages.css").getInputStream()) {
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        }
    }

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
