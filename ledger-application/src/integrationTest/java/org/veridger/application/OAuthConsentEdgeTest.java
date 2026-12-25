// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Locale;
import javax.sql.DataSource;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenRequest;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.Sha256;

/**
 * OAP-17: the owner consent refuses each authorization request the server cannot honor before it writes anything:
 * no request, an unknown or revoked client, another response type, a malformed PKCE challenge, a state longer than the
 * limit, another resource, an unknown scope, an author that is not a session author, and a grant on an unknown
 * project. Grant selections without a project or a scope are skipped, and a blank handoff is refused.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthConsentEdgeTest {

    private static final String REDIRECT = "https://client.example.test/cb";

    private static AuthorizeQuery query(@Nullable String clientId, @Nullable String responseType,
            @Nullable String state, @Nullable String challenge, @Nullable String resource, @Nullable String scope) {
        return new AuthorizeQuery(clientId, REDIRECT, responseType, state, challenge, "S256", resource, scope,
                OAuthFlows.RESOURCE_URI);
    }

    private static ValidationReason reason(Scenario s, @Nullable AuthorizeQuery query) {
        return Expect.firstIssue(Expect.failure(() -> s.bean(OAuthConsentService.class).validateAuthorizeRequest(query),
                ValidationCode.VALIDATION_FAILED)).reason();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8420")
    @Test
    @DisplayName("OAP-17: a request without its parts, of another response type, with a malformed challenge, a long state, another resource or an unknown scope is refused")
    void malformedAuthorizationRequests(Scenario s) {
        String clientId = OAuthFlows.publicClient(s.ctx(), REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        String challenge = OAuthFlows.challenge();

        assertThat(reason(s, null)).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reason(s, query(null, "code", null, challenge, null, null))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reason(s, query(" ", "code", null, challenge, null, null))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reason(s, query(clientId, "token", null, challenge, null, null)))
                .isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(reason(s, query(clientId, "code", null, null, null, null))).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(reason(s, query(clientId, "code", null, "short", null, null))).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(reason(s, query(clientId, "code", "s".repeat(OAuthConsentService.MAX_STATE_LENGTH + 1), challenge,
                null, null))).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(reason(s, query(clientId, "code", null, challenge, "https://other.example.test/mcp", null)))
                .isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(reason(s, query(clientId, "code", null, challenge, "not a uri", null)))
                .isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(reason(s, query(clientId, "code", null, challenge, null, "mcp:tools admin")))
                .isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(consent.validateAuthorizeRequest(query(clientId, "code", " ", challenge, OAuthFlows.RESOURCE_URI,
                null)).state()).isNull();

        Expect.fails(() -> consent.validateAuthorizeRequest(query("oc_unknown", "code", null, challenge, null, null)),
                LookupCode.NOT_FOUND);
        assertThat(reason(s, new AuthorizeQuery(clientId, null, "code", null, challenge, "S256", null, null,
                OAuthFlows.RESOURCE_URI))).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, new AuthorizeQuery(clientId, " ", "code", null, challenge, "S256", null, null,
                OAuthFlows.RESOURCE_URI))).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, new AuthorizeQuery(clientId, "http://client.example.test/cb", "code", null, challenge,
                "S256", null, null, OAuthFlows.RESOURCE_URI))).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, new AuthorizeQuery(clientId, "https://oauth-redirect.googleusercontent.com/r/*", "code",
                null, challenge, "S256", null, null, OAuthFlows.RESOURCE_URI)))
                .isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, new AuthorizeQuery(clientId, "https://other.example.test/cb", "code", null, challenge,
                "S256", null, null, OAuthFlows.RESOURCE_URI)))
                .isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED);
        assertThat(reason(s, new AuthorizeQuery(clientId, REDIRECT, "code", null, challenge, "S256", null, null,
                "not a uri"))).isEqualTo(ValidationReason.REQUIRED);

        assertThat(s.bean(OAuthAdminService.class).revokeClient(clientId, OAuthFlows.OWNER)).isZero();
        // a client revoked already is no live client: the second revocation is refused and changes nothing
        Expect.fails(() -> s.bean(OAuthAdminService.class).revokeClient(clientId, OAuthFlows.OWNER),
                LookupCode.NOT_FOUND);
        Expect.fails(() -> consent.validateAuthorizeRequest(query(clientId, "code", null, challenge, null, null)),
                LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8421")
    @Test
    @DisplayName("OAP-17: the approval refuses no command, an author that is not a session author and a grant on an unknown project; it skips empty selections, opens a new session generation after a disabled one, and a blank handoff is refused")
    void approvalInputs(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s.ctx(), keys);
        String clientId = OAuthFlows.publicClient(s.ctx(), REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        AuthorizeQuery query = OAuthFlows.query(clientId, REDIRECT, null);

        assertThat(Expect.firstIssue(Expect.failure(() -> consent.approve(null, OAuthFlows.OWNER),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.REQUIRED);
        Expect.fails(() -> consent.approve(new ApproveCommand(query, "not-an-author", List.of(), null),
                OAuthFlows.OWNER), TrustCode.AUTHOR_ID_FORMAT);
        Expect.fails(() -> consent.approve(new ApproveCommand(query, "oauth:edge-unknown", List.of(
                new ProjectGrantSelection("NOPE", List.of("issue_create"))), null), OAuthFlows.OWNER),
                LookupCode.NOT_FOUND);

        ApprovalHandoff skipped = consent.approve(new ApproveCommand(query, "oauth:edge-skip", Arrays.asList(null,
                new ProjectGrantSelection(null, List.of("issue_create")), new ProjectGrantSelection(" ", List.of("issue_create")),
                new ProjectGrantSelection(s.projectId(), null), new ProjectGrantSelection(s.projectId(), List.of()),
                new ProjectGrantSelection(s.projectId(), Arrays.asList(null, " "))), " "), OAuthFlows.OWNER);
        assertThat(skipped.issuedGrants()).isZero();

        ApprovalHandoff granted = consent.approve(new ApproveCommand(query, "oauth:edge-skip", List.of(
                new ProjectGrantSelection(" " + s.projectId() + " ", List.of("issue_create"))), "edge note"),
                OAuthFlows.OWNER);
        assertThat(granted.issuedGrants()).isEqualTo(1);
        assertThat(granted.authorId()).isEqualTo(skipped.authorId());

        s.ctx().jdbc().sql("UPDATE ledger_session SET use_yn = 'N' WHERE author_id = :author")
                .param("author", skipped.authorId().value()).update();
        consent.approve(new ApproveCommand(query, skipped.authorId().value(), List.of(), null), OAuthFlows.OWNER);
        assertThat(s.ctx().jdbc().sql("SELECT session_no FROM ledger_session WHERE author_id = :author AND use_yn = 'Y'")
                .param("author", skipped.authorId().value()).query(Long.class).list())
                .as("a disabled session is followed by a new generation").containsExactly(2L);

        ApprovalHandoff suggested = consent.approve(new ApproveCommand(query, null, null, null),
                OAuthFlows.OWNER);
        assertThat(suggested.authorId().value()).startsWith("oauth:");
        assertThat(consent.approve(new ApproveCommand(query, " ", List.of(), null), OAuthFlows.OWNER)
                .authorId()).isNotEqualTo(suggested.authorId());

        assertThat(OAuthFlows.queryParams(consent.deny(OAuthFlows.query(clientId, REDIRECT, null)).locationUri()))
                .containsEntry("error", "access_denied").containsEntry("state", "state-1");
        assertThat(consent.deny(new AuthorizeQuery(clientId, REDIRECT, "code", "", null, null, null, null, null))
                .locationUri()).doesNotContain("state=");
        assertThat(consent.deny(new AuthorizeQuery(clientId, REDIRECT, "code", " ", null, null, null, null, null))
                .locationUri()).doesNotContain("state=");

        for (String blank : Arrays.asList(null, " ")) {
            assertThat(Expect.firstIssue(Expect.failure(() -> consent.completeHandoff(blank, OAuthFlows.OWNER),
                    ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.OAUTH_HANDOFF_INVALID);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9883")
    @Test
    @DisplayName("every column that keeps a client state is as wide as the longest state the service accepts")
    void everyStateColumnHoldsTheLongestAcceptedState(Scenario s) throws Exception {
        List<String> widths = new ArrayList<>();
        try (Connection c = s.bean(DataSource.class).getConnection();
                ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), c.getSchema(), null, null)) {
            while (rs.next()) {
                if ("client_state".equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                    widths.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT) + "=" + rs.getInt("COLUMN_SIZE"));
                }
            }
        }
        assertThat(widths).containsExactlyInAnyOrder("oauth_auth_code=" + OAuthConsentService.MAX_STATE_LENGTH,
                "oauth_pending_consent=" + OAuthConsentService.MAX_STATE_LENGTH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8422")
    @Test
    @DisplayName("OAuth authorize state supports payloads over 1000 chars up to 4096 chars end-to-end and rejects 4097 chars")
    void longStateRoundTripsUpTo4096CharsAndRejects4097(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s.ctx(), keys);
        String clientId = OAuthFlows.publicClient(s.ctx(), REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        String challenge = OAuthFlows.challenge();

        String state = "b".repeat(4096);
        AuthorizeQuery authorize = query(clientId, "code", state, challenge, OAuthFlows.RESOURCE_URI, null);
        assertThat(consent.validateAuthorizeRequest(authorize).state()).isEqualTo(state);

        // the consent page stores the request first: the pending consent keeps the whole state too
        String consentId = consent.createPendingConsent(authorize, OAuthFlows.OWNER).consentId();
        ApprovalHandoff handoff = consent.approveWithConsent(new ApproveCommand(authorize, null, List.of(), null),
                consentId, OAuthFlows.OWNER);
        String redirect = consent.completeHandoff(handoff.rawHandoff(), OAuthFlows.OWNER).locationUri();
        assertThat(OAuthFlows.queryParams(redirect))
                .containsEntry("state", state)
                .containsKey("code");

        String denied = consent.deny(authorize).locationUri();
        assertThat(OAuthFlows.queryParams(denied))
                .containsEntry("error", "access_denied")
                .containsEntry("state", state);

        String tooLong = "c".repeat(4097);
        AuthorizeQuery rejected = query(clientId, "code", tooLong, challenge, OAuthFlows.RESOURCE_URI, null);
        assertThat(Expect.firstIssue(Expect.failure(() -> consent.validateAuthorizeRequest(rejected),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(Expect.failure(() -> consent.approve(new ApproveCommand(rejected, null, List.of(),
                null), OAuthFlows.OWNER), ValidationCode.VALIDATION_FAILED)).reason())
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(Expect.failure(() -> consent.deny(rejected),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8423")
    @Test
    @DisplayName("manual client with trailing path wildcard binds concrete callback URI on auth code, enforces exact URI on token exchange, and supports metadata edit while keeping secret and auditing OAUTH_CLIENT_EDITED")
    void manualWildcardFlowAndClientEdit(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s.ctx(), keys);
        OAuthAdminService admin = s.bean(OAuthAdminService.class);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        OAuthTokenService tokenService = s.bean(OAuthTokenService.class);
        OAuthAuthCodeRepository authCodes = s.bean(OAuthAuthCodeRepository.class);

        String wildcardPattern = "https://oauth-redirect.googleusercontent.com/r/*";
        String concreteCallback = "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-123";
        String otherConcrete = "https://oauth-redirect.googleusercontent.com/r/other-segment";

        RegisteredClient registered = admin.registerManualClient(new ManualClientCommand(
                "Gemini Connected App", List.of(wildcardPattern), OAuthClientAuthMethod.CLIENT_SECRET_POST),
                OAuthFlows.OWNER);
        String clientId = registered.client().clientId();
        String secret = registered.clientSecret();
        String originalSecretHash = registered.client().secretHash();

        // Literal '*' in authorize request is invalid format; mismatched host/multi-segment is not registered
        assertThat(reason(s, OAuthFlows.query(clientId, wildcardPattern, null)))
                .isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, OAuthFlows.query(clientId,
                "https://oauth-redirect.googleusercontent.com/r/a/b", null)))
                .isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED);

        // Concrete callback matching /r/* succeeds and stores concrete URI on OAuthAuthCode
        AuthorizeQuery authorize = OAuthFlows.query(clientId, concreteCallback, null);
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(authorize, null, List.of(), null),
                OAuthFlows.OWNER);
        assertThat(authCodes.findByHandoffHash(Sha256.ofText(handoff.rawHandoff()).hex()).orElseThrow().redirectUri())
                .isEqualTo(concreteCallback);

        String completedUri = consent.completeHandoff(handoff.rawHandoff(), OAuthFlows.OWNER).locationUri();
        assertThat(completedUri).startsWith(concreteCallback + "?");
        String code = OAuthFlows.queryParams(completedUri).get("code");

        // Token exchange rejects wildcard pattern and different concrete URI, succeeds only with exact concrete URI
        ClientCredentials creds = new ClientCredentials(null, clientId, secret);
        assertThat(tokenService.exchange(new TokenRequest("authorization_code", code, wildcardPattern,
                OAuthFlows.VERIFIER, null, null, null, creds, OAuthFlows.POLICY)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(tokenService.exchange(new TokenRequest("authorization_code", code, otherConcrete,
                OAuthFlows.VERIFIER, null, null, null, creds, OAuthFlows.POLICY)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(tokenService.exchange(new TokenRequest("authorization_code", code, concreteCallback,
                OAuthFlows.VERIFIER, null, null, null, creds, OAuthFlows.POLICY)))
                .isInstanceOf(TokenOutcome.Issued.class);

        // Edit live manual client: updates name and redirect URIs, preserves secretHash, audits OAUTH_CLIENT_EDITED
        String updatedPattern = "https://oauth-redirect.googleusercontent.com/v2/*";
        OAuthClient edited = admin.updateManualClient(new UpdateManualClientCommand(
                clientId, "Gemini Updated", List.of(updatedPattern)), shown(admin, clientId), OAuthFlows.OWNER);
        assertThat(edited.clientId()).isEqualTo(clientId);
        assertThat(edited.clientName()).isEqualTo("Gemini Updated");
        assertThat(edited.redirectUris()).containsExactly(updatedPattern);
        assertThat(edited.secretHash()).isEqualTo(originalSecretHash);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_CLIENT_EDITED' "
                + "AND subject = :cid").param("cid", clientId).query(Long.class).single()).isEqualTo(1L);

        // Old callback URI is now NOT_REGISTERED; new callback works with existing secret
        assertThat(reason(s, OAuthFlows.query(clientId, concreteCallback, null)))
                .isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED);
        String newConcrete = "https://oauth-redirect.googleusercontent.com/v2/session_42";
        ApprovalHandoff handoff2 = consent.approve(new ApproveCommand(OAuthFlows.query(clientId, newConcrete, null),
                null, List.of(), null), OAuthFlows.OWNER);
        String code2 = OAuthFlows.queryParams(consent.completeHandoff(handoff2.rawHandoff(), OAuthFlows.OWNER)
                .locationUri()).get("code");
        assertThat(tokenService.exchange(new TokenRequest("authorization_code", code2, newConcrete,
                OAuthFlows.VERIFIER, null, null, null, creds, OAuthFlows.POLICY)))
                .isInstanceOf(TokenOutcome.Issued.class);

        // DCR client cannot be edited, and revoked manual client cannot be edited
        String dcrId = OAuthFlows.dynamicPublicClient(s.ctx(), "http://127.0.0.1:43299/cb");
        assertThat(Expect.firstIssue(Expect.failure(() -> admin.updateManualClient(
                new UpdateManualClientCommand(dcrId, "Renamed", List.of("http://127.0.0.1:43299/cb")), shown(admin, dcrId),
                OAuthFlows.OWNER),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.CANNOT_BE_SAVED);
        admin.revokeClient(clientId, OAuthFlows.OWNER);
        Expect.fails(() -> admin.updateManualClient(
                new UpdateManualClientCommand(clientId, "After Revoke", List.of(updatedPattern)), shown(admin, clientId),
                OAuthFlows.OWNER),
                LookupCode.NOT_FOUND);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_CLIENT_EDITED' "
                + "AND subject IN (:cid, :dcr)").param("cid", clientId).param("dcr", dcrId).query(Long.class).single())
                .as("the refused edits left no audit row").isEqualTo(1L);
    }

    private static String shown(OAuthAdminService admin, String clientId) {
        return OAuthAdminService.shown(admin.findClient(clientId).orElseThrow());
    }
}
