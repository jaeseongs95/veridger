// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;

/**
 * OAP-17: the owner consent refuses each authorization request the server cannot honour before it writes anything:
 * no request, an unknown or revoked client, another response type, a malformed PKCE challenge, a state longer than the
 * limit, another resource, an unknown scope, an author that is not a session author, and a grant on an unknown
 * project. Grant selections without a project or a scope are skipped, and a blank handoff is refused.
 */
@LedgerServiceTest
class OAuthConsentEdgeTest {

    private static final String REDIRECT = "https://client.example.test/cb";

    private static AuthorizeQuery query(String clientId, String responseType, String state, String challenge,
            String resource, String scope) {
        return new AuthorizeQuery(clientId, REDIRECT, responseType, state, challenge, "S256", resource, scope,
                OAuthFlows.RESOURCE_URI);
    }

    private static ValidationReason reason(Scenario s, AuthorizeQuery query) {
        return Expect.firstIssue(Expect.failure(() -> s.bean(OAuthConsentService.class).validateAuthorizeRequest(query),
                ValidationCode.VALIDATION_FAILED)).reason();
    }

    @Test
    @DisplayName("OAP-17: a request without its parts, of another response type, with a malformed challenge, a long state, another resource or an unknown scope is refused")
    void malformedAuthorizationRequests(Scenario s) {
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        String challenge = OAuthFlows.challenge(OAuthFlows.VERIFIER);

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

        Expect.failure(() -> consent.validateAuthorizeRequest(query("oc_unknown", "code", null, challenge, null, null)),
                LookupCode.NOT_FOUND);
        assertThat(reason(s, new AuthorizeQuery(clientId, null, "code", null, challenge, "S256", null, null,
                OAuthFlows.RESOURCE_URI))).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, new AuthorizeQuery(clientId, " ", "code", null, challenge, "S256", null, null,
                OAuthFlows.RESOURCE_URI))).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        assertThat(reason(s, new AuthorizeQuery(clientId, REDIRECT, "code", null, challenge, "S256", null, null,
                "not a uri"))).isEqualTo(ValidationReason.REQUIRED);

        assertThat(s.bean(OAuthAdminService.class).revokeClient(clientId, OAuthFlows.OWNER)).isZero();
        // a client revoked already is no live client: the second revocation is refused and changes nothing
        Expect.failure(() -> s.bean(OAuthAdminService.class).revokeClient(clientId, OAuthFlows.OWNER),
                LookupCode.NOT_FOUND);
        Expect.failure(() -> consent.validateAuthorizeRequest(query(clientId, "code", null, challenge, null, null)),
                LookupCode.NOT_FOUND);
    }

    @Test
    @DisplayName("OAP-17: the approval refuses no command, an author that is not a session author and a grant on an unknown project; it skips empty selections, opens a new session generation after a disabled one, and a blank handoff is refused")
    void approvalInputs(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        AuthorizeQuery query = OAuthFlows.query(clientId, REDIRECT, null);

        assertThat(Expect.firstIssue(Expect.failure(() -> consent.approve(null, OAuthFlows.OWNER),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.REQUIRED);
        Expect.failure(() -> consent.approve(new ApproveCommand(query, "not-an-author", List.of(), null),
                OAuthFlows.OWNER), TrustCode.AUTHOR_ID_FORMAT);
        Expect.failure(() -> consent.approve(new ApproveCommand(query, "oauth:edge-unknown", List.of(
                new ProjectGrantSelection("NOPE", List.of("issue"))), null), OAuthFlows.OWNER),
                LookupCode.NOT_FOUND);

        ApprovalHandoff skipped = consent.approve(new ApproveCommand(query, "oauth:edge-skip", Arrays.asList(null,
                new ProjectGrantSelection(null, List.of("issue")), new ProjectGrantSelection(" ", List.of("issue")),
                new ProjectGrantSelection(s.projectId(), null), new ProjectGrantSelection(s.projectId(), List.of()),
                new ProjectGrantSelection(s.projectId(), Arrays.asList(null, " "))), " "), OAuthFlows.OWNER);
        assertThat(skipped.issuedGrants()).isZero();

        ApprovalHandoff granted = consent.approve(new ApproveCommand(query, "oauth:edge-skip", List.of(
                new ProjectGrantSelection(" " + s.projectId() + " ", List.of("issue"))), "edge note"),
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
        Expect.failure(() -> consent.deny(null), ValidationCode.VALIDATION_FAILED);

        for (String blank : Arrays.asList(null, " ")) {
            assertThat(Expect.firstIssue(Expect.failure(() -> consent.completeHandoff(blank, OAuthFlows.OWNER),
                    ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.OAUTH_HANDOFF_INVALID);
        }
    }

    @Test
    @DisplayName("OAuth authorize state supports payloads over 1000 chars up to 4096 chars end-to-end and rejects 4097 chars")
    void longStateRoundTripsUpTo4096CharsAndRejects4097(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        String challenge = OAuthFlows.challenge(OAuthFlows.VERIFIER);

        for (String state : List.of("a".repeat(1500), "b".repeat(OAuthConsentService.MAX_STATE_LENGTH))) {
            AuthorizeQuery authorize = query(clientId, "code", state, challenge, OAuthFlows.RESOURCE_URI, null);
            assertThat(consent.validateAuthorizeRequest(authorize).state()).isEqualTo(state);

            ApprovalHandoff handoff = consent.approve(new ApproveCommand(authorize, null, List.of(), null),
                    OAuthFlows.OWNER);
            String redirect = consent.completeHandoff(handoff.rawHandoff(), OAuthFlows.OWNER).locationUri();
            assertThat(OAuthFlows.queryParams(redirect))
                    .containsEntry("state", state)
                    .containsKey("code");

            String denied = consent.deny(authorize).locationUri();
            assertThat(OAuthFlows.queryParams(denied))
                    .containsEntry("error", "access_denied")
                    .containsEntry("state", state);
        }

        String tooLong = "c".repeat(OAuthConsentService.MAX_STATE_LENGTH + 1);
        AuthorizeQuery rejected = query(clientId, "code", tooLong, challenge, OAuthFlows.RESOURCE_URI, null);
        assertThat(Expect.firstIssue(Expect.failure(() -> consent.validateAuthorizeRequest(rejected),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(Expect.failure(() -> consent.approve(new ApproveCommand(rejected, null, List.of(),
                null), OAuthFlows.OWNER), ValidationCode.VALIDATION_FAILED)).reason())
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(Expect.failure(() -> consent.deny(rejected),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
    }
}
