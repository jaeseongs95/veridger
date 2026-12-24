// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantPresetService;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.GrantPresetService.DeleteCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;
import org.veridger.testing.TestOwners;

/**
 * End-to-end MockMvc verification of custom session permission presets ({@code /grants/presets*}) and OAuth consent
 * preset rendering ({@code /oauth/authorize/consent}): CRUD, CSRF/auth enforcement, 4xx recovery, optimistic lock
 * conflict, copy-on-apply isolation, and bilingual KO/EN UI rendering.
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = "ledger.admin.oauth.enabled=true")
class GrantPresetWebTest {

    /** The button of a saved preset with the scopes read and verify, marked as sensitive. */
    private static final Pattern SENSITIVE_PRESET_BUTTON = Pattern.compile(
            "<button(?=[^>]*\\sdata-sensitive=\"true\")[^>]*\\sdata-custom-preset-scopes=\"read,verify\"");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private GrantPresetService presetService;

    @Autowired
    private GrantService grantService;

    @Autowired
    private OAuthAdminService oauthAdmin;

    @Autowired
    private JdbcClient jdbc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7686")
    @Test
    @DisplayName("POST /grants/presets, /edit, and /delete support full CRUD, PRG returnTo, KO/EN rendering, 4xx recovery, optimistic lock 409, and copy-on-apply isolation")
    void presetCrudRecoveryConflictAndIsolation() throws Exception {
        Seeded project = seeds.project();
        String author = "claude:preset-web-" + UUID.randomUUID().toString().substring(0, 8);
        grantService.grant(new GrantCommand(author, project.project(), List.of("read", "issue_create"), null,
                "existing grant"), TestOwners.OWNER);

        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/grants");
        String returnTo = "/grants?session=" + author + "&limit=50";
        String uniqueName = "Impl Agent " + UUID.randomUUID().toString().substring(0, 6);
        String editedName = uniqueName + " v2";

        try {
            // 1. Create preset
            MultiValueMap<String, String> createForm = Form.of("name", uniqueName,
                    "description", "Standard coding scopes", "defaultExpiryDays", "30", "returnTo", returnTo);
            createForm.add("scopes", "read");
            createForm.add("scopes", "issue_create");
            createForm.add("scopes", "task_update");
            owner.perform(owner.form("/grants/presets", createForm, csrf))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl(returnTo))
                    .andExpect(flash().attribute("flashKey", "flash.presetCreated"))
                    .andExpect(flash().attribute("focusTarget", "grants-manage-presets"));

            GrantPreset created = presetService.list().stream()
                    .filter(p -> p.name().equals(uniqueName)).findFirst().orElseThrow();
            assertThat(created.version()).isEqualTo(1L);

            // 2. Rendered in /grants in both EN and KO (manager modal + custom preset strip + save-current button)
            String enHtml = owner.perform(owner.get("/grants").param("session", author))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(enHtml).contains("id=\"grants-manage-presets\"", "id=\"modal-manage-presets\"",
                    "id=\"modal-preset-editor\"", "id=\"modal-delete-preset\"",
                    uniqueName, "data-custom-preset-scopes=\"read,issue_create,task_update\"",
                    "data-custom-preset-expiry-days=\"30\"", "data-save-as-preset=");

            String koHtml = owner.perform(owner.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(koHtml).contains("프리셋 관리", "세션 권한 프리셋", uniqueName, "현재 선택을 프리셋으로 저장");

            // 3. 4xx validation recovery (blank name -> 400 with modal-preset-editor open)
            MultiValueMap<String, String> invalidForm = Form.of("name", "   ",
                    "description", "kept desc", "returnTo", returnTo);
            invalidForm.add("scopes", "read");
            String invalidHtml = owner.perform(owner.form("/grants/presets", invalidForm, csrf))
                    .andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString();
            assertThat(invalidHtml).contains("id=\"modal-preset-editor\"", "data-open-on-load=\"true\"", "kept desc");

            // 4. Duplicate name -> 409 Conflict
            MultiValueMap<String, String> dupForm = Form.of("name", "  " + uniqueName.toUpperCase() + "  ",
                    "returnTo", returnTo);
            dupForm.add("scopes", "read");
            owner.perform(owner.form("/grants/presets", dupForm, csrf))
                    .andExpect(status().isConflict());

            // 5. Stale version edit -> 409 Conflict
            MultiValueMap<String, String> staleForm = Form.of("presetId", created.id(), "version", "99",
                    "name", editedName, "returnTo", returnTo);
            staleForm.add("scopes", "read");
            owner.perform(owner.form("/grants/presets/edit", staleForm, csrf))
                    .andExpect(status().isConflict());

            // 6. Valid edit increments version and adds sensitive scope
            MultiValueMap<String, String> editForm = Form.of("presetId", created.id(), "version", "1",
                    "name", editedName, "description", "Reviewer scopes",
                    "defaultExpiryDays", "7", "returnTo", returnTo);
            editForm.add("scopes", "read");
            editForm.add("scopes", "verify");
            owner.perform(owner.form("/grants/presets/edit", editForm, csrf))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl(returnTo))
                    .andExpect(flash().attribute("flashKey", "flash.presetUpdated"));

            String afterEditHtml = owner.perform(owner.get("/grants")).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(afterEditHtml).contains(editedName).containsPattern(SENSITIVE_PRESET_BUTTON);

            // 7. Stale version delete -> 409 Conflict; matching version deletes
            owner.perform(owner.form("/grants/presets/delete",
                    Form.of("presetId", created.id(), "version", "1", "name", editedName, "returnTo", returnTo),
                    csrf))
                    .andExpect(status().isConflict());

            owner.perform(owner.form("/grants/presets/delete",
                    Form.of("presetId", created.id(), "version", "2", "name", editedName, "returnTo", returnTo),
                    csrf))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl(returnTo))
                    .andExpect(flash().attribute("flashKey", "flash.presetDeleted"));

            // 8. Copy-on-apply: existing session grants remain untouched
            int liveGrants = jdbc.sql("SELECT COUNT(*) FROM session_grant WHERE author_id = :a AND revoked_at IS NULL")
                    .param("a", author).query(Integer.class).single();
            assertThat(liveGrants).isEqualTo(2);
        } finally {
            presetService.list().stream()
                    .filter(p -> p.name().equals(uniqueName) || p.name().equals(editedName))
                    .forEach(p -> presetService.delete(new DeleteCommand(p.id(), p.version()), TestOwners.OWNER));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7687")
    @Test
    @DisplayName("OAuth consent page renders saved custom presets alongside built-in presets and enforces auth/CSRF on preset mutations")
    void oauthConsentShowsCustomPresetsAndMutationsEnforceSecurity() throws Exception {
        Seeded project = seeds.project();
        String presetName = "OAuth Reviewer " + UUID.randomUUID().toString().substring(0, 6);
        GrantPreset preset = presetService.create(
                new CreateCommand(presetName, "Read + verify", List.of("read", "verify"), 14), TestOwners.OWNER);
        try {
            // Unauthenticated POST is rejected (403, no CSRF token)
            Browser anon = new Browser(mvc);
            anon.perform(post("/grants/presets").param("name", "unauth").param("scopes", "read"))
                    .andExpect(status().isForbidden());

            // Authenticated POST without CSRF -> 403
            Browser owner = Browser.signedIn(mvc);
            owner.perform(post("/grants/presets").param("name", "nocsrf").param("scopes", "read"))
                    .andExpect(status().isForbidden());

            // OAuth consent renders saved custom preset button with sensitive styling
            String consentUrl = consentUrl();
            String html = owner.perform(owner.get(consentUrl)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(html).contains(presetName, project.project()).containsPattern(SENSITIVE_PRESET_BUTTON);
        } finally {
            presetService.delete(new DeleteCommand(preset.id(), preset.version()), TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9745")
    @Test
    @DisplayName("the consent page offers the provided presets, says in both languages that approval keeps the permissions the"
            + " session has and takes none away, and links to the page where they are taken away")
    void theConsentPageTellsWhatApprovalKeeps() throws Exception {
        seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String consentUrl = consentUrl();

        String en = owner.perform(owner.get(consentUrl).header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        for (ProvidedPreset preset : ProvidedPreset.values()) {
            assertThat(en).contains("data-scope-preset=\"" + preset.token() + "\" data-scope-preset-scopes=\""
                    + preset.scopeTokensCsv() + "\"");
        }
        assertThat(en).contains("Approval only adds the chosen ones that it does not have, and takes none away.",
                "<a href=\"/grants\" target=\"_blank\" rel=\"noopener\">");
        assertThat(owner.perform(owner.get(consentUrl).header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("회수되는 권한은 없습니다", "세션 권한 화면에서 회수하기 (새 탭)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9746")
    @Test
    @DisplayName("the permissions chosen for a project of the consent page are saved as a preset: the page comes back with what was"
            + " typed and chosen, nothing is approved, and the same consent can still be approved")
    void theChoiceOfTheConsentPageIsSavedAsAPreset() throws Exception {
        Seeded project = seeds.project();
        Seeded other = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String consentUrl = consentUrl();
        String author = "oauth:preset-" + UUID.randomUUID().toString().substring(0, 8);
        String name = "From consent " + UUID.randomUUID().toString().substring(0, 6);
        MultiValueMap<String, String> form = consentForm(consentUrl, consentIdOf(owner.perform(owner.get(consentUrl))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()));
        form.add("author", author);
        form.add("note", "typed note");
        form.add("projectScopes", project.project() + ":read");
        form.add("projectScopes", project.project() + ":test_upload");
        form.add("projectScopes", other.project() + ":verify");
        form.add("decision", "preset");
        form.add("presetProject", project.project());
        form.add("presetName", name);
        String csrf = owner.csrfOf("/grants");
        try {
            owner.perform(post("/oauth/authorize/consent").params(form)).andExpect(status().isForbidden());
            assertThat(presetService.list()).noneMatch(preset -> name.equals(preset.name()));

            String saved = owner.perform(owner.form("/oauth/authorize/consent", form, csrf)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            assertThat(presetService.list()).filteredOn(preset -> name.equals(preset.name())).singleElement()
                    .satisfies(preset -> assertThat(preset.scopes()).containsExactly(Scope.READ, Scope.TEST_UPLOAD));
            assertThat(saved).contains("Permission preset saved.", "data-custom-preset-name=\"" + name + "\"", "value=\"typed note\"",
                    "value=\"" + author + "\"")
                    .containsPattern("value=\"" + project.project() + ":read\" checked")
                    .containsPattern("value=\"" + other.project() + ":verify\" checked");
            assertThat(consentIdOf(saved)).isEqualTo(form.getFirst("consentId"));
            assertThat(grantService.live(author)).isEmpty();

            // the same name again: the dialog opens with the name marked, and the choices are still there
            String refused = owner.perform(owner.form("/oauth/authorize/consent", form, csrf)).andExpect(status().isConflict())
                    .andReturn().getResponse().getContentAsString();
            assertThat(refused).containsPattern("id=\"modal-consent-preset\"[^>]*data-open-on-load=\"true\"")
                    .contains("id=\"consent-preset-name-error\"", "value=\"" + name + "\"", "value=\"typed note\"")
                    .containsPattern("value=\"" + other.project() + ":verify\" checked");

            // a project without a chosen permission makes no preset
            form.set("presetName", name + " empty");
            form.set("presetProject", "no-such-project");
            owner.perform(owner.form("/oauth/authorize/consent", form, csrf)).andExpect(status().isBadRequest());
            assertThat(presetService.list()).noneMatch(preset -> preset.name().endsWith(" empty"));

            form.set("decision", "approve");
            owner.perform(owner.form("/oauth/authorize/consent", form, csrf)).andExpect(status().isSeeOther());
        } finally {
            presetService.list().stream().filter(preset -> name.equals(preset.name()))
                    .forEach(preset -> presetService.delete(new DeleteCommand(preset.id(), preset.version()), TestOwners.OWNER));
        }
    }

    /** The hidden inputs of the consent page of the request, bound to {@code consentId}. */
    private static MultiValueMap<String, String> consentForm(String consentUrl, String consentId) {
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUriString(consentUrl).build().getQueryParams();
        MultiValueMap<String, String> form = Form.of("consentId", consentId);
        Map.of("client_id", "clientId", "redirect_uri", "redirectUri", "response_type", "responseType", "state", "state",
                "code_challenge", "codeChallenge", "code_challenge_method", "codeChallengeMethod", "resource", "resource",
                "scope", "scope").forEach((parameter, input) -> form.add(input, query.getFirst(parameter)));
        return form;
    }

    private static String consentIdOf(String html) {
        Matcher matcher = Pattern.compile("name=\"consentId\" value=\"([^\"]*)\"").matcher(html);
        assertThat(matcher.find()).as("the input consentId").isTrue();
        return matcher.group(1);
    }

    /** The address of the consent page for the request of a new client. */
    private String consentUrl() throws Exception {
        DcrOutcome registered = oauthAdmin.registerDynamicClient(new DcrRequest("Preset Consent Client",
                List.of("http://127.0.0.1:54322/callback"),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), Integer.MAX_VALUE);
        String clientId = ((DcrOutcome.Registered) registered).client().client().clientId();
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("preset-consent-verifier-0123456789abcdefghijklmnopqrstuvwxyz"
                        .getBytes(StandardCharsets.US_ASCII));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        return UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", "http://127.0.0.1:54322/callback")
                .queryParam("response_type", "code")
                .queryParam("state", "st-preset")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", "http://127.0.0.1:8765/mcp")
                .queryParam("scope", "mcp:tools")
                .build().toUriString();
    }
}
