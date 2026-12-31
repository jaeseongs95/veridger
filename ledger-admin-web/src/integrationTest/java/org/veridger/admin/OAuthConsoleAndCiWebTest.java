// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.ci.OidcTrustService.SavePolicyCommand;
import org.veridger.application.ci.ProjectCiScreens.CreatedCiToken;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.StoredRows;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;

/**
 * End-to-end integration tests for the expanded 7-tab {@code /oauth} console, {@code consentId} CSRF/replay binding,
 * {@code PAUSED}/{@code OFF} runtime gating on {@code /oauth/authorize*}, token step-up re-authentication, signing
 * key retire & rotation request, connection filters & bulk revoke, and {@code /projects/{id}/ci}.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class OAuthConsoleAndCiWebTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";

    private final MockMvc mvc;

    private final OAuthAdminService oauthAdmin;

    private final OAuthSettingService settingService;

    private final Seeds seeds;

    private final TestSql jdbc;

    private final Clock clock;

    private final OidcTrustService trusts;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7789")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("each of the 7 tabs of /oauth is served in English and in Korean and is the one that the page is told is open")
    void allSevenTabsAreServedInEnAndKo() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        for (String tab : List.of("status", "clients", "connections", "keys", "settings", "ci", "audit")) {
            Page en = owner.page("/oauth?tab={tab}", tab);
            assertThat(en.component()).isEqualTo("oauth");
            assertThat(en.text("/app/locale")).isEqualTo("en");
            assertThat(en.text("/activeTab")).isEqualTo(tab);
            assertThat(en.text("/tabHrefs/" + tab)).contains("tab=" + tab);

            Page ko = Page.of(owner.perform(owner.get("/oauth").param("tab", tab).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                    .andExpect(status().isOk()));
            assertThat(ko.text("/app/locale")).isEqualTo("ko");
            assertThat(ko.text("/activeTab")).isEqualTo(tab);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7790")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("the default /oauth page is told of the step-up state, and its step-up actions are refused until the token re-auth")
    void defaultOAuthPageIsToldOfTheStepUpState() throws Exception {
        String unusedClientId = registerDcr("Default Tab Prune Client");
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        Page before = owner.page("/oauth");
        assertThat(before.flag("/stepUpVerified")).isFalse();
        assertThat(before.text("/stepUpMethod")).isEqualTo("token");
        assertThat(before.text("/returnTo")).isEqualTo("/oauth?limit=25");

        // Step-Up action on default /oauth is blocked prior to re-authentication
        owner.perform(owner.form("/oauth/clients/prune-dcr", Form.of("returnTo", "/oauth"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // Complete Step-Up re-auth from default /oauth and confirm the page is told of it and prune-dcr is unlocked
        owner.perform(owner.form("/reauth/token", Form.of(
                        "token", AdminTestSettings.TOKEN,
                        "returnTo", "/oauth?limit=25"), csrf))
                .andExpect(redirectedUrl("/oauth?limit=25"));

        assertThat(owner.page("/oauth").flag("/stepUpVerified")).isTrue();

        owner.perform(owner.form("/oauth/clients/prune-dcr", Form.of("returnTo", "/oauth"), csrf))
                .andExpect(redirectedUrl("/oauth?limit=25"));
        assertThat(oauthAdmin.findClient(unusedClientId)).isEmpty();

        // the prune spent the re-authentication: the page asks for a new one and the next step-up action is refused
        assertThat(owner.page("/oauth").flag("/stepUpVerified")).as("the proof is spent").isFalse();
        owner.perform(owner.form("/oauth/consents/clear", Form.of("returnTo", "/oauth"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7791")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("Consent binding rejects missing/mismatched/replayed consentId with 409 without consuming live consents, and the page is given the target host")
    void consentBindingAndHostOnApproveButton() throws Exception {
        String clientId = registerDcr("Consent Guard Client");
        String challenge = pkceS256("consent-guard-verifier-0123456789abcdefghijklmnopqrstuvwxyz");
        Browser owner = Browser.signedIn(mvc);
        String uri = consentUri(clientId, challenge);

        Page consent = owner.page(uri);
        assertThat(consent.text("/redirectHost")).isEqualTo("127.0.0.1:54321");
        String liveConsentId = Objects.requireNonNull(consent.text("/consentForm/consentId"));
        String csrf = owner.csrfOf("/oauth");

        // Missing consentId -> 409 Conflict, live row NOT consumed
        owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "state-a",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "decision", "approve"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OAUTH_CONSENT_CHANGED"));

        // Mismatched state parameter with valid consentId -> 409 Conflict, live row NOT consumed
        owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "state-other",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "consentId", liveConsentId,
                        "decision", "approve"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OAUTH_CONSENT_CHANGED"));

        // Original liveConsentId is STILL unconsumed and succeeds once
        owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "state-a",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "consentId", liveConsentId,
                        "decision", "approve"), csrf))
                .andExpect(status().isSeeOther());

        // Replaying the consumed consentId -> 409 Conflict
        owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "state-a",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "consentId", liveConsentId,
                        "decision", "approve"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OAUTH_CONSENT_CHANGED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7792")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("Operational state PAUSED returns 503 and OFF returns 404 on /oauth/authorize and consent")
    void pausedAndOffGateAuthorizeEndpoints() throws Exception {
        String clientId = registerDcr("State Gate Client");
        String challenge = pkceS256("state-gate-verifier-0123456789abcdefghijklmnopqrstuvwxyz012");
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");
        try {
            // Switch to PAUSED via POST /oauth/settings (opState only does not change DCR settings)
            owner.perform(owner.form("/oauth/settings", Form.of(
                            "shown", shownSettings(owner),
                            "opState", "PAUSED",
                            "returnTo", "/oauth?tab=settings"), csrf))
                    .andExpect(redirectedUrl("/oauth?tab=settings&limit=25"));

            owner.perform(owner.get("/oauth/authorize")
                            .param("client_id", clientId)
                            .param("redirect_uri", CALLBACK_URI)
                            .param("response_type", "code")
                            .param("code_challenge", challenge)
                            .param("code_challenge_method", "S256")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isServiceUnavailable());

            // Switch to OFF
            owner.perform(owner.form("/oauth/settings", Form.of(
                            "shown", shownSettings(owner),
                            "opState", "OFF",
                            "returnTo", "/oauth?tab=settings"), csrf))
                    .andExpect(redirectedUrl("/oauth?tab=settings&limit=25"));

            owner.perform(owner.get("/oauth/authorize")
                            .param("client_id", clientId)
                            .param("redirect_uri", CALLBACK_URI)
                            .param("response_type", "code")
                            .param("code_challenge", challenge)
                            .param("code_challenge_method", "S256")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isNotFound());
        } finally {
            settingService.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, List.of()),
                    OAuthSettingService.shown(settingService.readStored()),
                    new YamlCeiling(true, true, 100, OAuthSettingService.DEFAULT_PRUNE_RETENTION),
                    OwnerIdentity.of("token:owner"), () -> { });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7793")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("Token step-up re-auth protects DCR settings, pending consent clear, unused DCR prune, and revoke-all; connection filter & revoke-selected work")
    void tokenStepUpAndConnectionsManagement() throws Exception {
        String clientId = registerDcr("Filterable Client");
        String unusedClientId = registerDcr("Unused DCR Client");
        String famKeep = "fam-keep-" + UUID.randomUUID().toString().substring(0, 8);
        String famSel = "fam-sel-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES
                    (:f1, :cid, 'oauth:filt-a', :res, 'mcp:tools', 'token:owner',
                     CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY),
                    (:f2, :cid, 'oauth:filt-b', :res, 'mcp:tools', 'token:owner',
                     CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY)
                """).param("f1", famKeep).param("f2", famSel).param("cid", clientId).param("res", RESOURCE_URI)
                .update();

        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        // Server-side filter by authorId shows only famKeep
        Page filtered = owner.page("/oauth?tab=connections&authorId={author}&refreshed=24h", "oauth:filt-a");
        assertThat(filtered.texts("/families", "/familyId")).contains(famKeep).doesNotContain(famSel);

        // Revoke selected revokes famSel without touching famKeep
        owner.perform(owner.form("/oauth/grants/revoke-selected", Form.of(
                        "familyIds", famSel,
                        "returnTo", "/oauth?tab=connections"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=connections&limit=25"));
        assertThat(oauthAdmin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId)
                .contains(famKeep).doesNotContain(famSel);

        // Without step-up re-auth, revoke-all and DCR host change are refused
        owner.perform(owner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Emergency rotation",
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
        owner.perform(owner.form("/oauth/settings", Form.of(
                        "shown", shownSettings(owner),
                            "opState", "ON",
                        "dcrRedirectHostsText", "callbacks.example.test",
                        "returnTo", "/oauth?tab=settings"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // Wrong token on /reauth/token is rejected (401)
        owner.perform(owner.form("/reauth/token", Form.of(
                        "token", "wrong-token-value-1234567890123456",
                        "returnTo", "/oauth?tab=settings"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        try {
            // each sensitive action below gets a re-authentication of its own: the one that is carried out spends it as its
            // last check, and one that is refused for its input before that keeps it
            reauthenticate(owner, csrf, "/oauth?tab=settings");
            // Attempting to exceed server YAML prune-retention ceiling (7d default) is refused
            owner.perform(owner.form("/oauth/settings", Form.of(
                            "shown", shownSettings(owner),
                            "opState", "ON",
                            "pruneRetention", "14d",
                            "returnTo", "/oauth?tab=settings"), csrf)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest());

            // DCR settings within YAML ceiling now save
            reauthenticate(owner, csrf, "/oauth?tab=settings");
            owner.perform(owner.form("/oauth/settings", Form.of(
                            "shown", shownSettings(owner),
                            "opState", "ON",
                            "dcrEnabled", "true",
                            "dcrMaxClients", "50",
                            "pruneRetention", "3d",
                            "dcrRedirectHostsText", "callbacks.example.test",
                            "returnTo", "/oauth?tab=settings"), csrf))
                    .andExpect(redirectedUrl("/oauth?tab=settings&limit=25"));
            assertThat(settingService.readStored().dcrRedirectHosts()).containsExactly("callbacks.example.test");

            // Prune unused DCR and clear pending consents now succeed
            reauthenticate(owner, csrf, "/oauth?tab=clients");
            owner.perform(owner.form("/oauth/clients/prune-dcr", Form.of("returnTo", "/oauth?tab=clients"), csrf))
                    .andExpect(redirectedUrl("/oauth?tab=clients&limit=25"));
            assertThat(oauthAdmin.findClient(unusedClientId)).isEmpty();

            reauthenticate(owner, csrf, "/oauth?tab=clients");
            owner.perform(owner.form("/oauth/consents/clear", Form.of("returnTo", "/oauth?tab=clients"), csrf))
                    .andExpect(redirectedUrl("/oauth?tab=clients&limit=25"));

            // Revoke all with reason now succeeds and revokes famKeep
            reauthenticate(owner, csrf, "/oauth?tab=connections");
            owner.perform(owner.form("/oauth/grants/revoke-all", Form.of(
                            "reason", "Quarterly key rotation",
                            "returnTo", "/oauth?tab=connections"), csrf))
                    .andExpect(redirectedUrl("/oauth?tab=connections&limit=25"));
            assertThat(oauthAdmin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId).doesNotContain(famKeep);
        } finally {
            settingService.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, List.of()),
                    OAuthSettingService.shown(settingService.readStored()),
                    new YamlCeiling(true, true, 100, OAuthSettingService.DEFAULT_PRUNE_RETENTION),
                    OwnerIdentity.of("token:owner"), () -> { });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7794")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("Signing keys tab is given a JWKS preview, retires VERIFY_ONLY key with exact ID match, and queues rotation with cooldown")
    void signingKeysRetireAndRotationRequest() throws Exception {
        String verifyKeyId = "ok_vonly_" + UUID.randomUUID().toString().substring(0, 8);
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String publicKeyBase64 = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        jdbc.sql("""
                INSERT INTO oauth_signing_key (key_id, public_key, key_state, created_at)
                VALUES (:kid, :pub, 'VERIFY_ONLY', :createdAt)
                """).param("kid", verifyKeyId).param("pub", publicKeyBase64)
                .param("createdAt", Timestamp.from(clock.instant().minusSeconds(60))).update();
        // the requests of other tests that would refuse this one: the open ones and those within the cooldown
        jdbc.sql("DELETE FROM oauth_key_request WHERE fulfilled_at IS NULL OR requested_at > :cooldownStart")
                .param("cooldownStart", Timestamp.from(clock.instant().minus(OAuthKeyAdminService.ROTATION_COOLDOWN)))
                .update();

        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        Page keys = owner.page("/oauth?tab=keys");
        assertThat(keys.texts("/signingKeys", "/keyId")).contains(verifyKeyId);
        assertThat(keys.text("/jwksPreviewJson")).contains("Ed25519");

        // Wrong confirmKeyId refuses retirement
        owner.perform(owner.form("/oauth/keys/retire", Form.of(
                        "keyId", verifyKeyId,
                        "confirmKeyId", "wrong-key-id",
                        "returnTo", "/oauth?tab=keys"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());

        // Exact confirmKeyId retires VERIFY_ONLY key
        owner.perform(owner.form("/oauth/keys/retire", Form.of(
                        "keyId", verifyKeyId,
                        "confirmKeyId", verifyKeyId,
                        "returnTo", "/oauth?tab=keys"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=keys&limit=25"));
        assertThat(jdbc.sql("SELECT key_state FROM oauth_signing_key WHERE key_id = :kid")
                .param("kid", verifyKeyId).query(String.class).single()).isEqualTo("RETIRED");

        // Queue rotation request once; second immediate request hits 409 cooldown/pending limit
        owner.perform(owner.form("/oauth/keys/rotate", Form.of(
                        "note", "Scheduled rotation",
                        "returnTo", "/oauth?tab=keys"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=keys&limit=25"));
        owner.perform(owner.form("/oauth/keys/rotate", Form.of(
                        "note", "Duplicate rotation",
                        "returnTo", "/oauth?tab=keys"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7795")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("/projects/{id}/ci manages CI tokens (one-time reveal, blocked on admin API) and vendor-neutral OIDC trust policies with step-up, reflected in /oauth?tab=ci and audit tab")
    void projectCiTokensAndOidcTrustLifecycle() throws Exception {
        Seeded seeded = seeds.project();
        String projectId = seeded.project();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects/" + projectId + "/ci");

        // Issue upload token -> one-time raw vdu_ token in flash
        MvcResult issued = owner.perform(owner.form("/projects/" + projectId + "/ci/tokens", Form.of(
                        "label", "Nightly Build",
                        "ttlDays", "14"), csrf))
                .andExpect(redirectedUrl("/projects/" + projectId + "/ci"))
                .andReturn();
        Object flashToken = issued.getFlashMap().get("createdCiToken");
        assertThat(flashToken).isInstanceOf(CreatedCiToken.class);
        CreatedCiToken created = (CreatedCiToken) flashToken;
        assertThat(created.rawToken()).startsWith("vdu_");

        // CI token MUST be rejected by admin web /api/** bearer authentication
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/session")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + created.rawToken())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        // Creating an OIDC trust policy requires step-up re-authentication
        owner.perform(owner.form("/projects/" + projectId + "/ci/trust", Form.of(
                        "label", "Release Pipeline",
                        "issuer", "https://oidc.ci.example.test",
                        "audience", "veridger:test-server",
                        "subjectPattern", "org/app:ref:main",
                        "claimRulesText", "protected:branch=main\nenv~=prod-*",
                        "allowSync", "true"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // Complete step-up re-auth via owner token
        reauthenticate(owner, csrf, "/projects/" + projectId + "/ci");

        // Save OIDC trust policy with protected condition + allowSync
        owner.perform(owner.form("/projects/" + projectId + "/ci/trust", Form.of(
                        "label", "Release Pipeline",
                        "issuer", "https://oidc.ci.example.test",
                        "audience", "veridger:test-server",
                        "subjectPattern", "org/app:ref:main",
                        "claimRulesText", "protected:branch=main\nenv~=prod-*",
                        "refClaim", "ref_name",
                        "commitClaim", "commit_sha",
                        "allowSync", "true"), csrf))
                .andExpect(redirectedUrl("/projects/" + projectId + "/ci"));

        // Cross-project CI tab shows both token and policy
        Page ciTab = owner.page("/oauth?tab=ci");
        assertThat(ciTab.texts("/ciTokens", "/label")).contains("Nightly Build");
        assertThat(ciTab.entry("/ciTrustPolicies", "/label", "Release Pipeline").at("/issuer").asString())
                .isEqualTo("https://oidc.ci.example.test");

        // Pause OIDC policy and revoke CI token from /oauth?tab=ci
        String policyId = jdbc.sql("SELECT id FROM test_oidc_trust WHERE project_id = :pid")
                .param("pid", projectId).query(String.class).single();
        // saving the policy spent the re-authentication, so pausing it needs a new one
        owner.perform(owner.form("/oauth/ci/trust/state", Form.of(
                        "policyId", policyId,
                        "state", "PAUSED",
                        "version", "0",
                        "returnTo", "/oauth?tab=ci"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
        reauthenticate(owner, csrf, "/oauth?tab=ci");
        owner.perform(owner.form("/oauth/ci/trust/state", Form.of(
                        "policyId", policyId,
                        "state", "PAUSED",
                        "version", "0",
                        "returnTo", "/oauth?tab=ci"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=ci&limit=25"));
        assertThat(jdbc.sql("SELECT state FROM test_oidc_trust WHERE id = :id")
                .param("id", policyId).query(String.class).single()).isEqualTo("PAUSED");

        owner.perform(owner.form("/oauth/ci/tokens/revoke", Form.of(
                        "tokenId", created.id(),
                        "returnTo", "/oauth?tab=ci"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=ci&limit=25"));
        assertThat(jdbc.sql("SELECT revoked_at FROM test_ci_token WHERE id = :id")
                .param("id", created.id()).query(Object.class).single()).isNotNull();

        // Audit tab shows the CI token issue and revocation and the OIDC trust change by label, with the sign-in method of the actor
        Page audit = owner.page("/oauth?tab=audit");
        assertThat(audit.texts("/auditEntries", "/operation"))
                .contains("CI_TOKEN_ISSUE", "CI_TOKEN_REVOKE", "OIDC_TRUST_SET");
        assertThat(audit.at("/auditActorMethods").valueStream().map(JsonNode::asString)).contains("TOKEN");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9758")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("a refused upload token, trust policy, runtime setting or key retirement comes back with the input to change "
            + "named and told what is wrong with it")
    void refusedFormsNameTheInputToChange() throws Exception {
        String ciPage = "/projects/" + seeds.project().project() + "/ci";
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf(ciPage);

        assertThat(marked(owner, csrf, ciPage + "/tokens", "label", "Nightly", "ttlDays", "0")).containsExactly("ttlDays");
        assertThat(marked(owner, csrf, ciPage + "/tokens", "label", " ", "ttlDays", "14")).containsExactly("tokenLabel");
        reauthenticate(owner, csrf, ciPage);
        assertThat(marked(owner, csrf, ciPage + "/trust", "label", "Release", "issuer", "https://oidc.ci.example.test",
                "audience", "veridger:test-server", "subjectPattern", "*")).containsExactly("subjectPattern");
        // the refused policy did not use up the re-authentication
        assertThat(marked(owner, csrf, "/oauth/settings", "opState", "ON", "dcrMaxClients", "0", "returnTo",
                "/oauth?tab=settings")).containsExactly("dcrMaxClients");
        assertThat(marked(owner, csrf, "/oauth/keys/retire", "keyId", "ok_one", "confirmKeyId", "ok_other", "returnTo",
                "/oauth?tab=keys")).containsExactly("confirmKeyId");
    }

    /** The inputs that the page of the refused form names, each with the sentence of its error. */
    private static Set<String> marked(Browser owner, String csrf, String uri, String... fields) throws Exception {
        Map<String, String> errors = Page.of(owner.perform(owner.form(uri, Form.of(fields), csrf))
                .andExpect(status().isBadRequest())).fieldErrors();
        assertThat(errors.values()).allSatisfy(sentence -> assertThat(sentence).isNotBlank());
        return errors.keySet();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10138")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("The state of an OIDC trust policy is changed only from the version that the page showed, on the project page and on the OAuth page: an earlier version is refused with VERSION_CONFLICT and the page of the refusal keeps it, a form without a version is incomplete, and the policy keeps its state")
    void aTrustPolicyIsChangedFromTheVersionShown() throws Exception {
        String projectId = seeds.project().project();
        OidcTrustPolicy policy = trusts.create(new SavePolicyCommand(projectId, "Seen", "https://oidc.seen.example.test",
                "veridger:test-server", "org/app:ref:main", List.of(new OidcClaimRule("branch", OidcClaimMatch.EXACT, "main", 1)), true, false,
                "ref_name", "commit_sha", OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });
        trusts.setState(policy.id(), OidcTrustState.PAUSED, policy.version(), TestOwners.OWNER, () -> { });
        trusts.setState(policy.id(), OidcTrustState.ACTIVE, policy.version() + 1, TestOwners.OWNER, () -> { });
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");
        String seen = Long.toString(policy.version());

        // one re-authentication: a refusal does not use it up
        reauthenticate(owner, csrf, "/oauth?tab=ci");
        for (String action : List.of("/oauth/ci/trust/state", "/projects/" + projectId + "/ci/trust/state")) {
            Page refused = Page.of(owner.perform(owner.form(action, Form.of("policyId", policy.id(), "state", "PAUSED", "version",
                            seen, "returnTo", "/oauth?tab=ci"), csrf))
                    .andExpect(status().isConflict()));
            boolean onOAuth = action.startsWith("/oauth");
            assertThat(refused.text(onOAuth ? "/ciTrustStateForm/policyId" : "/refusedPolicyId")).as(action)
                    .isEqualTo(policy.id());
            assertThat(refused.text(onOAuth ? "/ciTrustStateForm/version" : "/refusedVersion"))
                    .as("%s keeps the first version", action).isEqualTo(seen);
            owner.perform(owner.form(action, Form.of("policyId", policy.id(), "state", "PAUSED"), csrf)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("version"));
        }

        assertThat(trusts.findById(policy.id()).orElseThrow().state()).isEqualTo(OidcTrustState.ACTIVE);
        owner.perform(owner.form("/oauth/ci/trust/state", Form.of("policyId", policy.id(), "state", "PAUSED", "version",
                Long.toString(policy.version() + 2), "returnTo", "/oauth?tab=ci"), csrf)).andExpect(status().is3xxRedirection());
        assertThat(trusts.findById(policy.id()).orElseThrow().state()).isEqualTo(OidcTrustState.PAUSED);
    }

    /** Re-authenticates {@code owner} with the admin token: one proof for the next step-up action. */
    private static void reauthenticate(Browser owner, String csrf, String returnTo) throws Exception {
        owner.perform(owner.form("/reauth/token", Form.of(
                        "token", AdminTestSettings.TOKEN,
                        "returnTo", returnTo), csrf))
                .andExpect(redirectedUrl(returnTo));
    }

    private String registerDcr(String name) {
        DcrOutcome outcome = oauthAdmin.registerDynamicClient(new DcrRequest(name, List.of(CALLBACK_URI),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), 100);
        assertThat(outcome).isInstanceOf(DcrOutcome.Registered.class);
        return ((DcrOutcome.Registered) outcome).client().client().clientId();
    }

    /** The consent page of {@code clientId} for the state {@code state-a}. */
    private static String consentUri(String clientId, String challenge) {
        return UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "state-a")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", RESOURCE_URI)
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();
    }

    /** What the runtime settings form sends as shown: the fingerprint of the settings the page showed. */
    private static String shownSettings(Browser owner) throws Exception {
        return Objects.requireNonNull(owner.page("/oauth?tab=settings").text("/settingForm/shown"));
    }

    private static String pkceS256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
