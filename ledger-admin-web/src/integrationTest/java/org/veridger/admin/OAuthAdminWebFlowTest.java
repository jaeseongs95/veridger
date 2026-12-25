// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.value.Sha256;

/**
 * OAUTH-WEB-01 to 05: verifies the OAuth 2.1 browser authorization entry, {@code OWNER_AUTHORITY} isolation (blocking
 * {@code code:enroll}), CSRF-protected consent with initial project grants, plaintext-free single-use handoff
 * redemption, and the {@code /oauth} management console.
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = "ledger.admin.oauth.enabled=true")
class OAuthAdminWebFlowTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";
    private static final Pattern CONSENT_ID = Pattern.compile("name=\"consentId\"\\s+value=\"([^\"]+)\"");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private OAuthAdminService oauthAdmin;

    @Autowired
    private Seeds seeds;

    @Autowired
    private EnrolmentCodes enrolmentCodes;

    @Autowired
    private JdbcClient jdbc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7778")
    @Test
    @DisplayName("OAUTH-WEB-01: GET /oauth/authorize validates client, redirect_uri, PKCE S256, and resource before rendering the public entry page without redirecting to untrusted URIs")
    void oauthWeb01_entryPageValidatesUpFrontWithoutOpenRedirect() throws Exception {
        String clientId = registerPublicClient("Entry Test Client");
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        String challenge = pkceS256(verifier);
        Browser anonymous = new Browser(mvc);

        // Valid cross-site entry renders 200 OK with same-origin consent link and no authenticated sidebar or logout form
        String entryHtml = anonymous.perform(anonymous.get("/oauth/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", CALLBACK_URI)
                        .param("response_type", "code")
                        .param("state", "st-101")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256")
                        .param("resource", RESOURCE_URI)
                        .param("scope", "mcp:tools offline_access"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(entryHtml)
                .contains("Entry Test Client")
                .contains("/oauth/authorize/consent?")
                .doesNotContain("id=\"sidebar\"")
                .doesNotContain("action=\"/logout\"");

        // Unregistered client -> 404 error page, zero Location header
        MvcResult unknownClient = anonymous.perform(anonymous.get("/oauth/authorize")
                        .param("client_id", "oc_missing")
                        .param("redirect_uri", "https://evil.example/cb")
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().isNotFound())
                .andReturn();
        assertThat(unknownClient.getResponse().getHeader(HttpHeaders.LOCATION)).isNull();

        // Mismatched redirect_uri -> 400 error page, zero Location header
        MvcResult wrongRedirect = anonymous.perform(anonymous.get("/oauth/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", "http://127.0.0.1:59999/other")
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertThat(wrongRedirect.getResponse().getHeader(HttpHeaders.LOCATION)).isNull();

        // PKCE plain or missing -> 400 error page
        anonymous.perform(anonymous.get("/oauth/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", CALLBACK_URI)
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "plain"))
                .andExpect(status().isBadRequest());

        // Mismatched RFC 8707 resource -> 400 error page
        anonymous.perform(anonymous.get("/oauth/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", CALLBACK_URI)
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256")
                        .param("resource", "https://other.example/mcp"))
                .andExpect(status().isBadRequest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7779")
    @Test
    @DisplayName("OAUTH-WEB-02: anonymous users redirect to /login and code:enroll passkey-enrollment sessions are strictly forbidden on consent, complete, and /oauth")
    void oauthWeb02_ownerAuthorityEnforcedAndEnrollmentBlocked() throws Exception {
        String clientId = registerPublicClient("Guard Client");
        String challenge = pkceS256("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");

        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/oauth/authorize/consent")
                        .param("client_id", clientId)
                        .param("redirect_uri", CALLBACK_URI)
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        Browser enrolling = new Browser(mvc);
        enrolling.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection());

        enrolling.perform(enrolling.get("/oauth/authorize/consent")
                        .param("client_id", clientId)
                        .param("redirect_uri", CALLBACK_URI)
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        enrolling.perform(enrolling.get("/oauth/complete").param("handoff", "any").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        enrolling.perform(enrolling.get("/oauth").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7780")
    @Test
    @DisplayName("OAUTH-WEB-03: consent requires CSRF, stores zero plaintext authorization codes before /oauth/complete, enforces owner binding and single-use handoff, and issues initial grants + audit")
    void oauthWeb03_consentPlaintextFreeHandoffAndDeny() throws Exception {
        Seeded project = seeds.project();
        String clientId = registerPublicClient("Remote Web IDE");
        String verifier = "verifier-" + UUID.randomUUID() + "-0123456789abcdef0123456789";
        String challenge = pkceS256(verifier);
        String author = "oauth:web-" + UUID.randomUUID().toString().substring(0, 8);

        Browser owner = Browser.signedIn(mvc);
        String consentUri = UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "xyz-state")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", RESOURCE_URI)
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();

        String consentHtml = owner.perform(owner.get(consentUri))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(consentHtml).contains("Remote Web IDE").contains(project.project());
        String csrf = owner.csrfOf(consentUri);
        String consentId = extractConsentId(consentHtml);

        // Missing CSRF is rejected with 403
        owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "xyz-state",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "consentId", consentId,
                        "author", author,
                        "decision", "approve"), null))
                .andExpect(status().isForbidden());

        // Invalid non-oauth author prefix triggers HTML form recovery with preserved inputs
        String recoveredHtml = owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "xyz-state",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "consentId", consentId,
                        "author", "local:wrong-prefix",
                        "projectScopes", project.project() + ":issue_create",
                        "decision", "approve"), csrf))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(recoveredHtml).contains("local:wrong-prefix").contains("oauth:");

        // Approve consent -> 303 See Other -> /oauth/complete?handoff=...
        MvcResult approved = owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "xyz-state",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "resource", RESOURCE_URI,
                        "scope", "mcp:tools offline_access",
                        "consentId", extractConsentId(recoveredHtml),
                        "author", author,
                        "projectScopes", project.project() + ":issue_create",
                        "projectScopes", project.project() + ":spec_create",
                        "note", "Web consent grant",
                        "decision", "approve"), csrf))
                .andExpect(status().isSeeOther())
                .andReturn();

        String completeLocation = approved.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(completeLocation).startsWith("/oauth/complete?handoff=");
        String rawHandoff = UriComponentsBuilder.fromUriString(Objects.requireNonNull(completeLocation)).build()
                .getQueryParams().getFirst("handoff");
        assertThat(rawHandoff).isNotBlank();

        // Plaintext-free check: before /oauth/complete runs, code_hash is NULL and rawHandoff is NOT stored in DB
        String handoffHash = Sha256.ofText(rawHandoff).hex();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_auth_code WHERE handoff_hash = :h AND code_hash IS NULL")
                .param("h", handoffHash).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_auth_code WHERE handoff_hash = :raw")
                .param("raw", rawHandoff).query(Integer.class).single()).isZero();

        // Initial grants and OAUTH_GRANT_ISSUED audit row were recorded atomically
        assertThat(jdbc.sql("SELECT COUNT(*) FROM session_grant WHERE author_id = :a AND revoked_at IS NULL")
                .param("a", author).query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_GRANT_ISSUED' AND subject = :t")
                .param("t", author + "|" + clientId).query(Integer.class).single()).isEqualTo(1);

        // Different owner identity cannot redeem the handoff
        Browser differentOwner = new Browser(mvc);
        differentOwner.session().setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("other-owner", null,
                        List.of(new SimpleGrantedAuthority("ROLE_OWNER")))));
        differentOwner.perform(differentOwner.get(completeLocation))
                .andExpect(status().isBadRequest());

        // Matching owner redeems /oauth/complete -> 302 Found -> CALLBACK_URI?code=...&state=xyz-state
        MvcResult completed = owner.perform(owner.get(Objects.requireNonNull(completeLocation)))
                .andExpect(status().isFound())
                .andReturn();
        String callbackRedirect = completed.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(callbackRedirect).startsWith(CALLBACK_URI + "?");
        var callbackParams = UriComponentsBuilder.fromUriString(Objects.requireNonNull(callbackRedirect)).build().getQueryParams();
        String rawCode = callbackParams.getFirst("code");
        assertThat(rawCode).isNotBlank();
        assertThat(callbackParams.getFirst("state")).isEqualTo("xyz-state");

        // DB stores only SHA-256(rawCode), never rawCode
        String codeHashAfter = jdbc.sql("SELECT code_hash FROM oauth_auth_code WHERE handoff_hash = :h")
                .param("h", handoffHash).query(String.class).single();
        assertThat(codeHashAfter).isEqualTo(Sha256.ofText(rawCode).hex()).isNotEqualTo(rawCode);

        // Single-use: replaying /oauth/complete fails with 400
        owner.perform(owner.get(Objects.requireNonNull(completeLocation))).andExpect(status().isBadRequest());

        // Browser page mode (handoffMode=page) routes through /oauth/authorize/ready bridge cleanly
        String pageConsentUri = UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "page-state")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .build().toUriString();
        String pageConsentHtml = owner.perform(owner.get(pageConsentUri)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        MvcResult pageApproved = owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "page-state",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "consentId", extractConsentId(pageConsentHtml),
                        "author", author,
                        "handoffMode", "page",
                        "decision", "approve"), csrf))
                .andExpect(status().isSeeOther())
                .andReturn();
        String readyLocation = pageApproved.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(readyLocation).startsWith("/oauth/authorize/ready?handoff=");
        String readyHtml = owner.perform(owner.get(Objects.requireNonNull(readyLocation)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(readyHtml).contains("id=\"oauth-complete-link\"").contains("/oauth/complete?handoff=");

        // Deny flow returns access_denied to the verified redirect_uri
        String denyConsentUri = UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "deny-state")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .build().toUriString();
        String denyConsentHtml = owner.perform(owner.get(denyConsentUri)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        MvcResult denied = owner.perform(owner.form("/oauth/authorize/consent", Form.of(
                        "clientId", clientId,
                        "redirectUri", CALLBACK_URI,
                        "responseType", "code",
                        "state", "deny-state",
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "consentId", extractConsentId(denyConsentHtml),
                        "decision", "deny"), csrf))
                .andExpect(status().isSeeOther())
                .andReturn();
        String denyComplete = denied.getResponse().getHeader(HttpHeaders.LOCATION);
        MvcResult denyRedirect = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(java.net.URI.create(Objects.requireNonNull(denyComplete))).session(owner.session()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isFound())
                .andReturn();
        assertThat(denyRedirect.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo(CALLBACK_URI + "?error=access_denied&state=deny-state");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7781")
    @Test
    @DisplayName("OAUTH-WEB-04: /oauth console registers manual clients (one-time secret display), revokes token families, and cascades client revocation in EN and KO")
    void oauthWeb04_consoleClientAndFamilyManagement() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        // Korean localization check on /oauth
        owner.perform(owner.get("/oauth").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(containsString("OAuth 클라이언트")));

        String csrf = owner.csrfOf("/oauth");
        MvcResult createdRedirect = owner.perform(owner.form("/oauth/clients", Form.of(
                        "clientName", "Confidential Studio",
                        "redirectUrisText", "https://studio.example.test/oauth/cb\nhttp://127.0.0.1:44123/cb",
                        "authMethod", "client_secret_basic", "returnTo", "https://evil.example/oauth"), csrf))
                .andExpect(redirectedUrl("/oauth?limit=50"))
                .andReturn();

        var flash = createdRedirect.getFlashMap();
        assertThat(flash.get("createdOAuthClient")).isNotNull();
        String renderedWithFlash = mvc.perform(owner.get("/oauth").flashAttrs(flash))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(renderedWithFlash).contains("Confidential Studio").contains("ocs_");

        String manualClientId = jdbc.sql(
                        "SELECT client_id FROM oauth_client WHERE client_name = 'Confidential Studio'")
                .query(String.class).single();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_CLIENT_ADDED'")
                .query(Integer.class).single()).isGreaterThanOrEqualTo(1);

        // Issue a live token family to test family revocation & client cascade revocation via /oauth
        jdbc.sql("""
                INSERT INTO oauth_signing_key (key_id, public_key, key_state, created_at)
                VALUES ('ok_webtest1', 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', 'RETIRED', CURRENT_TIMESTAMP)
                ON CONFLICT (key_id) DO NOTHING
                """).update();
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES (
                    'fam-web-1', :cid, 'oauth:studio-1', :res, 'mcp:tools', 'token:owner',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                ), (
                    'fam-web-2', :cid, 'oauth:studio-2', :res, 'mcp:tools', 'token:owner',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                )
                """).param("cid", manualClientId).param("res", RESOURCE_URI).update();
        assertThat(oauthAdmin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId).contains("fam-web-1", "fam-web-2");

        // Revoke single family
        owner.perform(owner.form("/oauth/grants/revoke", Form.of("familyId", "fam-web-1",
                        "returnTo", "/oauth?connections=all&limit=25"), csrf))
                .andExpect(redirectedUrl("/oauth?connections=all&limit=25"));
        assertThat(oauthAdmin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId).doesNotContain("fam-web-1");

        // A revocation of the client needs its name typed again: another name, or none, revokes nothing
        for (String typed : new String[] {"Confidential", "confidential studio", ""}) {
            String refusedPage = owner.perform(owner.form("/oauth/clients/revoke", Form.of("clientId", manualClientId,
                            "confirmName", typed), csrf))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertThat(refusedPage).contains("id=\"modal-revoke-client\"").contains("data-open-on-load=\"true\"")
                    .contains("data-expected=\"Confidential Studio\"");
        }
        assertThat(oauthAdmin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId).contains("fam-web-2");

        // Revoke client -> cascades to fam-web-2 immediately
        owner.perform(owner.form("/oauth/clients/revoke", Form.of("clientId", manualClientId,
                        "confirmName", " Confidential Studio "), csrf))
                .andExpect(redirectedUrl("/oauth?limit=50"));
        assertThat(oauthAdmin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId).doesNotContain("fam-web-2");
        assertThat(jdbc.sql("SELECT revocation_reason FROM oauth_token_family WHERE family_id = 'fam-web-2'")
                .query(String.class).single()).isEqualTo("CLIENT_REVOKED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7782")
    @Test
    @DisplayName("OAW-04: with ledger.admin.oauth.enabled=true the menu of the console has the OAuth entry and the anonymous "
            + "entry route is open (the routes themselves: OAUTH-WEB-01 .. 04)")
    void oaw04_switchOnShowsMenuAndOpensEntry() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get("/projects")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("href=\"/oauth\"");
        owner.perform(owner.get("/oauth")).andExpect(status().isOk());

        // the anonymous permission is the exact GET entry only: an unknown client is the 404 of the entry page, not /login
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/oauth/authorize").param("client_id", "oc_missing"))
                .andExpect(status().isNotFound());
        anonymous.perform(anonymous.get("/oauth"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7783")
    @Test
    @DisplayName("OAW-16: the token family table of /oauth shows each family ID (the ID oauth-grant-revoke takes) with a copy "
            + "button, in English and Korean; revoking a family that is revoked already is refused (404 on the console "
            + "page) and writes no second audit row")
    void oaw16_consoleShowsFamilyIdsAndRefusesSecondRevoke() throws Exception {
        String clientId = registerPublicClient("Family Id Client");
        String familyId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES (
                    :fid, :cid, 'oauth:id-web', :res, 'mcp:tools', 'token:owner',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                )
                """).param("fid", familyId).param("cid", clientId).param("res", RESOURCE_URI).update();
        Browser owner = Browser.signedIn(mvc);

        String html = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("<th scope=\"col\" role=\"columnheader\" class=\"col-id col-p3\">Family ID</th>").contains("<code>" + familyId + "</code>")
                .contains("data-copy=\"" + familyId + "\"");
        String korean = owner.perform(owner.get("/oauth").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains("<th scope=\"col\" role=\"columnheader\" class=\"col-id col-p3\">계열 ID</th>").contains("계열 ID " + familyId + " 복사");

        String csrf = owner.csrfOf("/oauth");
        owner.perform(owner.form("/oauth/grants/revoke", Form.of("familyId", familyId), csrf))
                .andExpect(redirectedUrl("/oauth?limit=50"));
        String refused = owner.perform(owner.form("/oauth/grants/revoke", Form.of("familyId", familyId), csrf))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"oauth-families-heading\"").contains("alert alert-danger");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_GRANT_REVOKED' AND subject = :s")
                .param("s", "oauth:id-web|" + clientId).query(Integer.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7784")
    @Test
    @DisplayName("OAW-17: owner can edit a manual client's name and redirect URIs (including trailing /* path pattern) without changing credentials, and /oauth/authorize distinguishes format vs unregistered mismatch")
    void oaw17_editManualClientAndAuthorizeTrailingPathWildcard() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        owner.perform(owner.form("/oauth/clients", Form.of(
                        "clientName", "Gemini Connector",
                        "redirectUrisText", "https://initial.example.test/cb",
                        "authMethod", "client_secret_post"), csrf))
                .andExpect(redirectedUrl("/oauth?limit=50"));

        String clientId = jdbc.sql("SELECT client_id FROM oauth_client WHERE client_name = 'Gemini Connector'")
                .query(String.class).single();
        String secretHashBefore = jdbc.sql("SELECT secret_hash FROM oauth_client WHERE client_id = :cid")
                .param("cid", clientId).query(String.class).single();

        String consoleHtml = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(consoleHtml).contains("data-modal-open=\"modal-edit-client\"")
                .contains("data-redirect-uris=\"https://initial.example.test/cb\"");

        // Invalid URI keeps edit modal open with recovery state
        String invalidEdit = owner.perform(owner.form("/oauth/clients/edit", Form.of(
                        "clientId", clientId,
                        "clientName", "Gemini Connector v2",
                        "redirectUrisText", "https://oauth-redirect.googleusercontent.com/*"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(invalidEdit)
                .contains("id=\"modal-edit-client\"")
                .contains("data-open-on-load=\"true\"")
                .contains("id=\"oauth-edit-redirects-error\"")
                .doesNotContain("id=\"oauth-redirects-error\"")
                .doesNotContain("id=\"oauth-client-name-error\"");

        // Blank client name on edit modal also stays scoped to edit modal without contaminating register modal
        String invalidEditName = owner.perform(owner.form("/oauth/clients/edit", Form.of(
                        "clientId", clientId,
                        "clientName", "   ",
                        "redirectUrisText", "https://oauth-redirect.googleusercontent.com/r/*"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(invalidEditName)
                .contains("id=\"oauth-edit-name-error\"")
                .doesNotContain("id=\"oauth-client-name-error\"");

        // Missing hidden clientId surfaces in the edit modal top alert banner rather than being silently dropped
        String invalidEditClientId = owner.perform(owner.form("/oauth/clients/edit", Form.of(
                        "clientId", "",
                        "clientName", "Gemini Connector v2",
                        "redirectUrisText", "https://oauth-redirect.googleusercontent.com/r/*"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(invalidEditClientId)
                .contains("id=\"modal-edit-client\"")
                .contains("data-open-on-load=\"true\"")
                .contains("alert alert-danger");

        // Invalid register modal submission stays scoped to register modal without contaminating edit modal
        String invalidRegister = owner.perform(owner.form("/oauth/clients", Form.of(
                        "clientName", "Bad Register",
                        "redirectUrisText", "https://oauth-redirect.googleusercontent.com/*",
                        "authMethod", "none"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(invalidRegister)
                .contains("id=\"oauth-redirects-error\"")
                .doesNotContain("id=\"oauth-edit-redirects-error\"");

        // Valid edit updates name and trailing single-segment path wildcard while preserving client_id and secret_hash
        owner.perform(owner.form("/oauth/clients/edit", Form.of(
                        "clientId", clientId,
                        "clientName", "Gemini Connector v2",
                        "redirectUrisText", "https://oauth-redirect.googleusercontent.com/r/*",
                        "shown", OAuthAdminService.shown(oauthAdmin.findClient(clientId).orElseThrow()),
                        "returnTo", "/oauth?clients=all&limit=25"), csrf))
                .andExpect(redirectedUrl("/oauth?clients=all&limit=25"));

        String secretHashAfter = jdbc.sql("SELECT secret_hash FROM oauth_client WHERE client_id = :cid")
                .param("cid", clientId).query(String.class).single();
        assertThat(secretHashAfter).isEqualTo(secretHashBefore);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_CLIENT_EDITED' AND subject = :cid")
                .param("cid", clientId).query(Integer.class).single()).isEqualTo(1);

        // /oauth/authorize accepts concrete single-segment callback under /r/*
        String challenge = pkceS256("verifier-0123456789abcdefghijklmnopqrstuvwxyzABCDEF");
        String concreteCallback = "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-42";
        owner.perform(owner.get("/oauth/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", concreteCallback)
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256")
                        .param("resource", RESOURCE_URI))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(containsString("Gemini Connector v2")));

        // Valid https URI that is not registered reports OAUTH_REDIRECT_URI_NOT_REGISTERED (not format error)
        String mismatchKo = owner.perform(owner.get("/oauth/authorize")
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")
                        .param("client_id", clientId)
                        .param("redirect_uri", "https://other.example.test/r/abc")
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(mismatchKo).contains("이 클라이언트에 등록된 리다이렉트 URI와 일치하지 않습니다")
                .doesNotContain("프래그먼트(#)가 없는 절대 https URI");

        // Malformed URI reports format error
        String malformedKo = owner.perform(owner.get("/oauth/authorize")
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")
                        .param("client_id", clientId)
                        .param("redirect_uri", "http://evil.example.test/cb")
                        .param("response_type", "code")
                        .param("code_challenge", challenge)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(malformedKo).contains("프래그먼트(#)가 없는 절대 https URI 또는 루프백 http URI여야 합니다");
    }

    /** A public client named {@code name} that redirects to {@link #CALLBACK_URI}. */
    private String registerPublicClient(String name) {
        DcrOutcome outcome = oauthAdmin.registerDynamicClient(new DcrRequest(
                name,
                List.of(CALLBACK_URI),
                List.of("authorization_code", "refresh_token"),
                List.of("code"),
                "none"), 100);
        assertThat(outcome).isInstanceOf(DcrOutcome.Registered.class);
        return ((DcrOutcome.Registered) outcome).client().client().clientId();
    }

    private static String extractConsentId(String html) {
        Matcher matcher = CONSENT_ID.matcher(html);
        assertThat(matcher.find()).as("hidden consentId input").isTrue();
        return matcher.group(1);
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
