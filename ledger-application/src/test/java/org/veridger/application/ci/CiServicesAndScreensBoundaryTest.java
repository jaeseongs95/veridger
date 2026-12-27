// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.Milestone;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.CiOidcExchangeService.ExchangeResult;
import org.veridger.application.ci.CiTokenService.IssueCommand;
import org.veridger.application.ci.CiTokenService.IssuedToken;
import org.veridger.application.ci.OidcJwtVerifier.OidcJwsAlgorithm;
import org.veridger.application.ci.OidcJwtVerifier.ParsedJwt;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.application.ci.ProjectCiScreens.CreatedCiToken;
import org.veridger.application.ci.ProjectCiScreens.IssueTokenInput;
import org.veridger.application.ci.ProjectCiScreens.TrustPolicyInput;
import org.veridger.application.read.CatalogService;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.CiTokenRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.OidcJtiRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.OidcTrustRepository.PolicyRow;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;

/**
 * Security and validation boundary tests for {@link ProjectCiScreens}, {@link CiAuthService},
 * {@link CiTokenService}, and {@link CiOidcExchangeService}.
 */
@VeridgerKind("UNIT")
class CiServicesAndScreensBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final OwnerIdentity ACTOR = OwnerIdentity.of("passkey:owner");
    /** A session whose proof is never used up: these tests are about the checks that come after the gate. */
    private static final StepUpState VERIFIED = StepUpState.verified(StepUpState.METHOD_PASSKEY, NOW, () -> true);
    private static final StepUpState UNVERIFIED = StepUpState.unverified(StepUpState.METHOD_PASSKEY);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6012")
    @Test
    @DisplayName("ProjectCiScreens enforces step-up, cross-project isolation, claim-rule syntax, and form validation")
    void projectCiScreensBoundaries() {
        ProjectRepository projects = mock(ProjectRepository.class);
        CatalogService catalog = mock(CatalogService.class);
        MilestoneService milestones = mock(MilestoneService.class);
        CiTokenService tokenService = mock(CiTokenService.class);
        OidcTrustService trustService = mock(OidcTrustService.class);
        ProjectCiScreens screens = new ProjectCiScreens(projects, catalog, milestones, tokenService, trustService, FIXED_CLOCK);

        // Missing project throws NOT_FOUND
        when(projects.existsById(ProjectId.of("MISSING"))).thenReturn(false);
        assertThatThrownBy(() -> screens.page("MISSING", "https://mcp.example"))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project", "MISSING"));

        // Existing project page populates milestones, tokens, and formatted policy rules
        when(projects.existsById(ProjectId.of("DEMO"))).thenReturn(true);
        when(catalog.projectName(ProjectId.of("DEMO"))).thenReturn("Demo Ledger");
        Milestone m1 = new Milestone("ms_1", "1.0", "", MilestoneStatus.ACTIVE, 1L);
        when(milestones.list("DEMO", false)).thenReturn(List.of(m1));
        when(milestones.list("DEMO", true)).thenReturn(List.of(m1));
        when(tokenService.listByProject("DEMO")).thenReturn(List.of());
        OidcTrustPolicy pol = new OidcTrustPolicy("tp_1", "DEMO", "Main", "https://idp.example", "veridger:mcp.example",
                "repo:acme/*",
                List.of(
                        new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 1),
                        new OidcClaimRule("env", OidcClaimMatch.GLOB, "prod-*", 0)),
                1, 0, "ref", "sha", OidcTrustState.ACTIVE, 2L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trustService.listByProject("DEMO")).thenReturn(List.of(pol));

        PageModel page = screens.page("DEMO", "https://mcp.example");
        assertThat(page.attributes().get("projectName")).isEqualTo("Demo Ledger");
        assertThat(page.attributes().get("milestoneNames")).isEqualTo(Map.of("ms_1", "1.0"));
        assertThat(page.attributes().get("policyRulesText"))
                .isEqualTo(Map.of("tp_1", "protected:ref=refs/heads/main\nenv~=prod-*"));

        // issueToken: null form, null fields, a ttl that is no integer, valid ttl, failure recovery invoked
        AtomicReference<@Nullable Supplier<PageModel>> lastRecovery = new AtomicReference<>();
        FailurePage<PageModel> captureFailure = lastRecovery::set;

        CiToken storedToken = new CiToken("ct_1", "DEMO", "ms_1", "nightly", "vdu_12345678", "h",
                CiToken.UPLOAD_SCOPE, ACTOR.value(), NOW, NOW.plusSeconds(86400), null, null, null);
        when(tokenService.issue(any(), eq(ACTOR))).thenReturn(new IssuedToken(storedToken, "vdu_secret"));

        CreatedCiToken fromNullForm = screens.issueToken("DEMO", null, "https://mcp.example", ACTOR, captureFailure);
        assertThat(fromNullForm.rawToken()).isEqualTo("vdu_secret");
        assertThat(Objects.requireNonNull(lastRecovery.get()).get().attributes()).containsKey("tokenForm");

        screens.issueToken("DEMO", new IssueTokenInput(null, null, null), "https://mcp.example", ACTOR, captureFailure);
        screens.issueToken("DEMO", new IssueTokenInput("nightly", "ms_1", "  "), "https://mcp.example", ACTOR, captureFailure);
        assertThatThrownBy(() -> screens.issueToken("DEMO", new IssueTokenInput("nightly", "", "not-int"),
                "https://mcp.example", ACTOR, captureFailure))
                .satisfies(refusal("ttlDays", ValidationReason.NOT_AN_INTEGER))
                .hasCauseInstanceOf(NumberFormatException.class);

        // revokeToken: null tokenId, token belonging to OTHER project refused, same project succeeds
        when(tokenService.findById(null)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> screens.revokeToken("DEMO", null, "https://mcp.example", ACTOR, captureFailure))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "ci_token", ""));
        assertThat(Objects.requireNonNull(lastRecovery.get()).get().attributes()).containsKey("ciTokens");

        CiToken otherProjToken = new CiToken("ct_other", "OTHER", null, "other", "vdu_00000000", "h2",
                CiToken.UPLOAD_SCOPE, ACTOR.value(), NOW, NOW.plusSeconds(86400), null, null, null);
        when(tokenService.findById("ct_other")).thenReturn(Optional.of(otherProjToken));
        assertThatThrownBy(() -> screens.revokeToken("DEMO", "ct_other", "https://mcp.example", ACTOR, captureFailure))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "ci_token", "ct_other"));

        when(tokenService.findById("ct_1")).thenReturn(Optional.of(storedToken));
        screens.revokeToken("DEMO", "ct_1", "https://mcp.example", ACTOR, captureFailure);
        verify(tokenService).revoke("ct_1", ACTOR);

        when(trustService.create(any(), eq(ACTOR), any())).thenAnswer(change -> spending(change, 2, pol));
        when(trustService.update(eq("tp_1"), any(), eq(2L), eq(ACTOR), any())).thenAnswer(change -> spending(change, 4, pol));
        when(trustService.setState(eq("tp_1"), eq(OidcTrustState.PAUSED), eq(2L), eq(ACTOR), any()))
                .thenAnswer(change -> spending(change, 4, pol));

        // saveTrustPolicy: unverified step-up refused, null form triggers default recovery, create & update & wrong project & bad version
        assertThatThrownBy(() -> screens.saveTrustPolicy("DEMO", null, "https://mcp.example", ACTOR, UNVERIFIED, captureFailure))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code()).isEqualTo(AdminCode.REAUTH_REQUIRED);
        assertThat(Objects.requireNonNull(lastRecovery.get()).get().attributes()).containsKey("policyForm");

        TrustPolicyInput createForm = new TrustPolicyInput("", "", "Main", "https://idp.example", "veridger:demo",
                "repo:acme/*", "# comment\n\nprotected:ref=refs/heads/main\nenv~=prod=*", true, false, "ref", "sha", "");
        assertThat(screens.saveTrustPolicy("DEMO", createForm, "https://mcp.example", ACTOR, VERIFIED, captureFailure))
                .isEqualTo(pol);

        when(trustService.findById("tp_1")).thenReturn(Optional.of(pol));
        TrustPolicyInput updateBlankVersion = new TrustPolicyInput("tp_1", " ", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", "k=v~=x", false, false, null, null, "active");
        assertThatThrownBy(() -> screens.saveTrustPolicy("DEMO", updateBlankVersion, "https://mcp.example", ACTOR, VERIFIED,
                captureFailure)).satisfies(refusal("version", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", "tp_1", "PAUSED", " ", "https://mcp.example", ACTOR, VERIFIED,
                captureFailure)).satisfies(refusal("version", ValidationReason.REQUIRED));
        verify(trustService, never()).update(any(), any(), anyLong(), any(), any());
        verify(trustService, never()).setState(any(), any(), anyLong(), any(), any());
        TrustPolicyInput update = new TrustPolicyInput("tp_1", "2", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", "k=v~=x", false, false, null, null, "active");
        screens.saveTrustPolicy("DEMO", update, "https://mcp.example", ACTOR, VERIFIED, captureFailure);
        verify(trustService).update(eq("tp_1"), any(), eq(2L), eq(ACTOR), any());

        TrustPolicyInput updateBadVersion = new TrustPolicyInput("tp_1", "bad", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", "", false, false, null, null, "ACTIVE");
        assertThatThrownBy(() -> screens.saveTrustPolicy("DEMO", updateBadVersion, "https://mcp.example", ACTOR,
                VERIFIED, captureFailure))
                .satisfies(refusal("version", ValidationReason.NOT_AN_INTEGER))
                .hasCauseInstanceOf(NumberFormatException.class);

        OidcTrustPolicy otherProjPolicy = new OidcTrustPolicy("tp_other", "OTHER", "Other", "https://idp.example",
                "veridger:other", "repo:other/*", List.of(), 0, 0, null, null, OidcTrustState.ACTIVE, 0L,
                ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trustService.findById("tp_other")).thenReturn(Optional.of(otherProjPolicy));
        TrustPolicyInput crossProjUpdate = new TrustPolicyInput("tp_other", "0", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", "", false, false, null, null, "ACTIVE");
        assertThatThrownBy(() -> screens.saveTrustPolicy("DEMO", crossProjUpdate, "https://mcp.example", ACTOR,
                VERIFIED, captureFailure)).satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", "tp_other"));

        // setTrustPolicyState: unverified step-up, null policyId, cross-project policyId, blank/unknown state, explicit version, bad version
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", "tp_1", "PAUSED", "2", "https://mcp.example",
                ACTOR, UNVERIFIED, captureFailure)).isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code()).isEqualTo(AdminCode.REAUTH_REQUIRED);
        assertThat(Objects.requireNonNull(lastRecovery.get()).get().attributes()).containsKey("oidcPolicies");

        when(trustService.findById(null)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", null, "PAUSED", "2", "https://mcp.example",
                ACTOR, VERIFIED, captureFailure)).satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", ""));
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", "tp_other", "PAUSED", "0", "https://mcp.example",
                ACTOR, VERIFIED, captureFailure)).satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", "tp_other"));
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", "tp_1", "   ", "2", "https://mcp.example",
                ACTOR, VERIFIED, captureFailure)).satisfies(refusal("state", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", "tp_1", "BOGUS", "2", "https://mcp.example",
                ACTOR, VERIFIED, captureFailure)).satisfies(refusal("state", ValidationReason.UNKNOWN_VALUE, "BOGUS"));
        assertThatThrownBy(() -> screens.setTrustPolicyState("DEMO", "tp_1", "PAUSED", "bad", "https://mcp.example",
                ACTOR, VERIFIED, captureFailure))
                .satisfies(refusal("version", ValidationReason.NOT_AN_INTEGER))
                .hasCauseInstanceOf(NumberFormatException.class);

        screens.setTrustPolicyState("DEMO", "tp_1", "paused", "2", "https://mcp.example", ACTOR, VERIFIED, captureFailure);
        verify(trustService, times(2)).setState(eq("tp_1"), eq(OidcTrustState.PAUSED), eq(2L), eq(ACTOR), any());

        // both trust-policy actions spend the proof of one re-authentication: after one, the other is refused
        AtomicBoolean live = new AtomicBoolean(true);
        StepUpState oneProof = StepUpState.verified(StepUpState.METHOD_PASSKEY, NOW, () -> live.getAndSet(false));
        screens.setTrustPolicyState("DEMO", "tp_1", "paused", "2", "https://mcp.example", ACTOR, oneProof, captureFailure);
        assertThatThrownBy(() -> screens.saveTrustPolicy("DEMO", createForm, "https://mcp.example", ACTOR, oneProof,
                captureFailure)).isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code()).isEqualTo(AdminCode.REAUTH_REQUIRED);

        // parseClaimRules & formatClaimRules edge cases
        assertThat(ProjectCiScreens.parseClaimRules(null)).isEmpty();
        assertThat(ProjectCiScreens.parseClaimRules("   ")).isEmpty();
        assertThat(ProjectCiScreens.formatClaimRules(null)).isEmpty();
        assertThat(ProjectCiScreens.formatClaimRules(List.of())).isEmpty();
        for (String badRules : List.of("no_operator_line", "=missing_claim", "protected:ref~=refs/*")) {
            assertThatThrownBy(() -> ProjectCiScreens.parseClaimRules(badRules)).as(badRules)
                    .satisfies(refusal("claimRulesText", ValidationReason.CI_OIDC_CLAIM_RULE_INVALID));
        }
    }

    /** As the service does: the change runs the check it is given, the argument at {@code check}, and answers. */
    private static <T> T spending(InvocationOnMock change, int check, T answer) {
        change.getArgument(check, Runnable.class).run();
        return answer;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6013")
    @Test
    @DisplayName("CiAuthService enforces token prefix dispatch and live DB checks for ci: and ci-oidc: callers")
    void ciAuthServiceBoundaries() {
        CiTokenService tokenService = mock(CiTokenService.class);
        CiOidcExchangeService exchangeService = mock(CiOidcExchangeService.class);
        CiTokenRepository ciTokens = mock(CiTokenRepository.class);
        CiExchangeTokenRepository ciExchanges = mock(CiExchangeTokenRepository.class);
        OidcTrustRepository oidcTrusts = mock(OidcTrustRepository.class);
        CiAuthService auth = new CiAuthService(tokenService, exchangeService, ciTokens, ciExchanges, oidcTrusts, FIXED_CLOCK);

        assertThat(CiAuthService.looksLikeCiToken(null)).isFalse();
        assertThat(CiAuthService.looksLikeCiToken("vdu_abc")).isTrue();
        assertThat(CiAuthService.looksLikeCiToken("vdc_abc")).isTrue();
        assertThat(CiAuthService.looksLikeCiToken("other_abc")).isFalse();

        assertThat(auth.authenticateBearer(null)).isEmpty();
        assertThat(auth.authenticateBearer("   ")).isEmpty();
        assertThat(auth.authenticateBearer("unknown_token")).isEmpty();
        when(tokenService.authenticate("vdu_valid")).thenReturn(Optional.empty());
        when(exchangeService.authenticate("vdc_valid")).thenReturn(Optional.empty());
        assertThat(auth.authenticateBearer(" vdu_valid ")).isEmpty();
        assertThat(auth.authenticateBearer(" vdc_valid ")).isEmpty();
        verify(tokenService).authenticate("vdu_valid");
        verify(exchangeService).authenticate("vdc_valid");

        // requireLive for ci:<tokenId>
        AuthorId ciAuthor = AuthorId.of("ci:ct_1");
        CiToken liveMsToken = new CiToken("ct_1", "DEMO", "ms_1", "t", "vdu_12345678", "h", CiToken.UPLOAD_SCOPE,
                ACTOR.value(), NOW, NOW.plusSeconds(3600), null, null, null);
        when(ciTokens.findById("ct_1")).thenReturn(Optional.of(liveMsToken));
        auth.requireLive(ciAuthor, "ct_1", "DEMO", "ms_1", Scope.TEST_UPLOAD);
        auth.requireLive(ciAuthor, "ct_1", "DEMO", null, Scope.TEST_UPLOAD);

        assertThatThrownBy(() -> auth.requireLive(ciAuthor, "ct_1", "OTHER", "ms_1", Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);
        assertThatThrownBy(() -> auth.requireLive(ciAuthor, "ct_1", "DEMO", "ms_1", Scope.TEST_SYNC))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);
        assertThatThrownBy(() -> auth.requireLive(ciAuthor, "ct_1", "DEMO", "ms_wrong", Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);

        CiToken noMsToken = new CiToken("ct_2", "DEMO", null, "t", "vdu_12345678", "h", CiToken.UPLOAD_SCOPE,
                ACTOR.value(), NOW, NOW.plusSeconds(3600), null, null, null);
        when(ciTokens.findById("ct_2")).thenReturn(Optional.of(noMsToken));
        auth.requireLive(AuthorId.of("ci:ct_2"), "ct_2", "DEMO", "ms_any", Scope.TEST_UPLOAD);

        CiToken expiredToken = new CiToken("ct_exp", "DEMO", null, "t", "vdu_12345678", "h", CiToken.UPLOAD_SCOPE,
                ACTOR.value(), NOW.minusSeconds(100), NOW.minusSeconds(1), null, null, null);
        when(ciTokens.findById("ct_exp")).thenReturn(Optional.of(expiredToken));
        assertThatThrownBy(() -> auth.requireLive(AuthorId.of("ci:ct_exp"), "ct_exp", "DEMO", null, Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);

        // requireLive for ci-oidc:<trustId>
        AuthorId oidcAuthor = AuthorId.of("ci-oidc:tp_1");
        PolicyRow activeSyncRow = new PolicyRow("tp_1", "DEMO", "CI", "https://idp.example", "aud", "sub*",
                JsonDocument.of("[]"), 1, 0, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(oidcTrusts.findById("tp_1")).thenReturn(Optional.of(activeSyncRow));

        // without the exchange token the caller is refused, however open the policy is
        for (@Nullable String missing : new @Nullable String[] {null, "", "  "}) {
            assertThatThrownBy(() -> auth.requireLive(oidcAuthor, missing, "DEMO", null, Scope.TEST_UPLOAD))
                    .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code())
                    .isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);
        }

        // Wrong project or non-CI scope refused
        when(ciExchanges.findById("cx_all")).thenReturn(Optional.of(new CiExchangeToken("cx_all", "tp_1", "DEMO", "h",
                CiExchangeToken.UPLOAD_AND_SYNC, "sub", null, null, NOW, NOW.plusSeconds(300), null)));
        auth.requireLive(oidcAuthor, "cx_all", "DEMO", null, Scope.TEST_SYNC);
        assertThatThrownBy(() -> auth.requireLive(oidcAuthor, "cx_all", "OTHER", null, Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);
        assertThatThrownBy(() -> auth.requireLive(oidcAuthor, "cx_all", "DEMO", null, Scope.READ))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);

        // Exchange credentialId verification: live upload-only vs sync, wrong trustId, expired exchange, paused policy
        CiExchangeToken uploadOnlyEx = new CiExchangeToken("cx_up", "tp_1", "DEMO", "h", CiExchangeToken.UPLOAD_ONLY,
                "sub", null, null, NOW, NOW.plusSeconds(300), null);
        when(ciExchanges.findById("cx_up")).thenReturn(Optional.of(uploadOnlyEx));
        auth.requireLive(oidcAuthor, "cx_up", "DEMO", null, Scope.TEST_UPLOAD);
        assertThatThrownBy(() -> auth.requireLive(oidcAuthor, "cx_up", "DEMO", null, Scope.TEST_SYNC))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);

        CiExchangeToken wrongTrustEx = new CiExchangeToken("cx_wrong", "tp_other", "DEMO", "h",
                CiExchangeToken.UPLOAD_AND_SYNC, "sub", null, null, NOW, NOW.plusSeconds(300), null);
        when(ciExchanges.findById("cx_wrong")).thenReturn(Optional.of(wrongTrustEx));
        assertThatThrownBy(() -> auth.requireLive(oidcAuthor, "cx_wrong", "DEMO", null, Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);

        CiExchangeToken expiredEx = new CiExchangeToken("cx_exp", "tp_1", "DEMO", "h",
                CiExchangeToken.UPLOAD_AND_SYNC, "sub", null, null, NOW.minusSeconds(100), NOW.minusSeconds(1), null);
        when(ciExchanges.findById("cx_exp")).thenReturn(Optional.of(expiredEx));
        assertThatThrownBy(() -> auth.requireLive(oidcAuthor, "cx_exp", "DEMO", null, Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);

        PolicyRow pausedRow = new PolicyRow("tp_paused", "DEMO", "CI", "https://idp.example", "aud", "sub*",
                JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.PAUSED, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(oidcTrusts.findById("tp_paused")).thenReturn(Optional.of(pausedRow));
        assertThatThrownBy(() -> auth.requireLive(AuthorId.of("ci-oidc:tp_paused"), null, "DEMO", null, Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);

        // Active policy with allowSyncFlag=0 narrows exchange token's allowSync to false in requireLive
        PolicyRow activeNoSyncRow = new PolicyRow("tp_nosync", "DEMO", "CI", "https://idp.example", "aud", "sub*",
                JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(oidcTrusts.findById("tp_nosync")).thenReturn(Optional.of(activeNoSyncRow));
        CiExchangeToken syncExForNoSyncPol = new CiExchangeToken("cx_ns", "tp_nosync", "DEMO", "h",
                CiExchangeToken.UPLOAD_AND_SYNC, "sub", null, null, NOW, NOW.plusSeconds(300), null);
        when(ciExchanges.findById("cx_ns")).thenReturn(Optional.of(syncExForNoSyncPol));
        assertThatThrownBy(() -> auth.requireLive(AuthorId.of("ci-oidc:tp_nosync"), "cx_ns", "DEMO", null, Scope.TEST_SYNC))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_SCOPE_FORBIDDEN);

        // Non-CI author prefix rejected
        assertThatThrownBy(() -> auth.requireLive(AuthorId.of("oauth:abc123"), null, "DEMO", null, Scope.TEST_UPLOAD))
                .isInstanceOf(TrustException.class).extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6014")
    @Test
    @DisplayName("CiTokenService validates issuance, revocation races, listing bounds, and authentication boundaries")
    void ciTokenServiceBoundaries() {
        CiTokenRepository tokens = mock(CiTokenRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        OwnerAuditRepository auditRepo = mock(OwnerAuditRepository.class);
        IdAllocator ids = mock(IdAllocator.class);
        when(ids.next(Counter.OWNER_AUDIT)).thenReturn(1L, 2L, 3L, 4L);
        OwnerAuditWriter audit = new OwnerAuditWriter(auditRepo, ids, FIXED_CLOCK);
        CiTokenService service = new CiTokenService(tokens, projects, milestones, audit, FIXED_CLOCK, new SecureRandom());

        assertThatThrownBy(() -> service.issue(null, ACTOR)).satisfies(refusal("ci_token", ValidationReason.REQUIRED));
        when(projects.existsById(ProjectId.of("MISSING"))).thenReturn(false);
        assertThatThrownBy(() -> service.issue(new IssueCommand("MISSING", null, "label", 30), ACTOR))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project", "MISSING"));

        when(projects.existsById(ProjectId.of("DEMO"))).thenReturn(true);
        when(milestones.findById("DEMO", "ms_missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", "ms_missing", "label", 30), ACTOR))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "milestone", "ms_missing"));

        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", "  ", "", 30), ACTOR))
                .satisfies(refusal("label", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", null, "  ", 30), ACTOR))
                .satisfies(refusal("label", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", null, Character.toString(0x3164), 30), ACTOR))
                .satisfies(refusal("label", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", null, "ci\u202Elabel", 30), ACTOR))
                .satisfies(refusal("label", ValidationReason.CONTAINS_CONTROL_CHAR, "U+202E"));
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", null, "x".repeat(121), 30), ACTOR))
                .satisfies(refusal("label", ValidationReason.MUST_BE_AT_MOST_CHARS, "120"));
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", null, "ok", 0), ACTOR))
                .satisfies(refusal("ttl_days", ValidationReason.OUT_OF_RANGE, "1", "90"));
        assertThatThrownBy(() -> service.issue(new IssueCommand("DEMO", null, "ok", 91), ACTOR))
                .satisfies(refusal("ttl_days", ValidationReason.OUT_OF_RANGE, "1", "90"));

        // Default TTL when null + milestone lookup & null-milestone issuance + listByProject
        when(milestones.findById("DEMO", "ms_1"))
                .thenReturn(Optional.of(new MilestoneRepository.Stored("ms_1", "1.0", "", MilestoneStatus.ACTIVE, 1L, 0L)));
        IssuedToken issued = service.issue(new IssueCommand("DEMO", " ms_1 ", "nightly", null), ACTOR);
        assertThat(issued.token().milestoneId()).isEqualTo("ms_1");
        assertThat(issued.token().expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(CiTokenService.DEFAULT_TTL_DAYS)));
        IssuedToken projWide = service.issue(new IssueCommand("DEMO", null, "proj-wide", 7), ACTOR);
        assertThat(projWide.token().milestoneId()).isNull();
        when(tokens.listByProject("DEMO")).thenReturn(List.of(issued.token()));
        assertThat(service.listByProject("DEMO")).containsExactly(issued.token());

        // Revoke validation, already revoked, and concurrent revoke failure
        assertThatThrownBy(() -> service.revoke(null, ACTOR)).satisfies(refusal("token_id", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.revoke("  ", ACTOR)).satisfies(refusal("token_id", ValidationReason.REQUIRED));
        CiToken alreadyRevoked = new CiToken("ct_rev", "DEMO", null, "l", "vdu_12345678", "h", CiToken.UPLOAD_SCOPE,
                ACTOR.value(), NOW, NOW.plusSeconds(3600), null, NOW, ACTOR.value());
        when(tokens.findById("ct_rev")).thenReturn(Optional.of(alreadyRevoked));
        assertThatThrownBy(() -> service.revoke("ct_rev", ACTOR))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "ci_token", "ct_rev"));

        when(tokens.findById(issued.token().id())).thenReturn(Optional.of(issued.token()));
        when(tokens.revoke(eq(issued.token().id()), any(), eq(ACTOR.value()))).thenReturn(false);
        assertThatThrownBy(() -> service.revoke(issued.token().id(), ACTOR))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "ci_token", issued.token().id()));

        // findById / listAll bounds
        assertThat(service.findById(null)).isEmpty();
        assertThat(service.findById("  ")).isEmpty();
        when(tokens.listAll(anyInt())).thenReturn(List.of());
        service.listAll(0);
        verify(tokens).listAll(1);
        service.listAll(999);
        verify(tokens).listAll(500);

        // authenticate boundaries
        assertThat(service.authenticate(null)).isEmpty();
        assertThat(service.authenticate("bad_prefix_0123456789012345")).isEmpty();
        assertThat(service.authenticate("vdu_short")).isEmpty();
        String unknownRaw = "vdu_0123456789abcdef0123456789";
        when(tokens.findByTokenHash(Sha256.ofText(unknownRaw).hex())).thenReturn(Optional.empty());
        assertThat(service.authenticate(unknownRaw)).isEmpty();

        String raw = issued.rawToken();
        when(tokens.findByTokenHash(Sha256.ofText(raw).hex())).thenReturn(Optional.of(issued.token()));
        when(tokens.touchLastUsed(eq(issued.token().id()), any())).thenReturn(false);
        assertThat(service.authenticate(raw)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6015")
    @Test
    @DisplayName("CiOidcExchangeService is non-transactional and enforces input validation, TTL clamping, replay, mid-flight policy changes, rate limit, and auth liveness")
    void ciOidcExchangeServiceBoundaries() {
        // CiOidcExchangeService MUST NOT carry @Transactional so remote JWKS HTTP I/O never holds a DB connection
        assertThat(CiOidcExchangeService.class.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class)).isFalse();
        for (java.lang.reflect.Method method : CiOidcExchangeService.class.getDeclaredMethods()) {
            assertThat(method.isAnnotationPresent(
                    org.springframework.transaction.annotation.Transactional.class)).isFalse();
        }
        assertThat(CiOidcExchangeSteps.class.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class)).isTrue();

        OidcTrustService trustService = mock(OidcTrustService.class);
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        OidcJwtVerifier verifier = mock(OidcJwtVerifier.class);
        OidcJtiRepository jtis = mock(OidcJtiRepository.class);
        CiExchangeTokenRepository exchanges = mock(CiExchangeTokenRepository.class);
        TestClock clock = new TestClock(NOW);
        CiOidcExchangeSteps steps = new CiOidcExchangeSteps(trustService, trusts, jtis, exchanges);
        CiOidcExchangeService service = new CiOidcExchangeService(steps, verifier, clock, new SecureRandom());

        // Blank projectId, bad JWT, blank issuer, empty candidates
        assertThatThrownBy(() -> service.exchange(null, "jwt", null))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));
        assertThatThrownBy(() -> service.exchange("   ", "jwt", null))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));
        when(verifier.parseStructure("bad")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.exchange("DEMO", "bad", null))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));

        ParsedJwt blankIss = new ParsedJwt(OidcJwsAlgorithm.RS256, "k1", "a.b", "sig", Map.of("iss", "   "));
        when(verifier.parseStructure("blank-iss")).thenReturn(Optional.of(blankIss));
        assertThatThrownBy(() -> service.exchange("DEMO", "blank-iss", null))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));

        ParsedJwt noIss = new ParsedJwt(OidcJwsAlgorithm.RS256, "k1", "a.b", "sig", Map.of());
        when(verifier.parseStructure("no-iss")).thenReturn(Optional.of(noIss));
        assertThatThrownBy(() -> service.exchange("DEMO", "no-iss", null))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));

        ParsedJwt validParsed = new ParsedJwt(OidcJwsAlgorithm.RS256, "k1", "a.b", "sig",
                Map.of("iss", "https://idp.example"));
        when(verifier.parseStructure("good")).thenReturn(Optional.of(validParsed));
        when(trustService.listActiveByProjectAndIssuer("DEMO", "https://idp.example")).thenReturn(List.of());
        assertThatThrownBy(() -> service.exchange("DEMO", "good", null))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));

        // TTL clamping (min 60s, max 3600s, default 900s) + upload-only vs sync scopes
        OidcTrustPolicy uploadPol = new OidcTrustPolicy("tp_up", "DEMO", "Up", "https://idp.example", "aud",
                "repo:acme/*", List.of(), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        PolicyRow liveUploadRow = new PolicyRow("tp_up", "DEMO", "Up", "https://idp.example", "aud",
                "repo:acme/*", JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW,
                ACTOR.value(), NOW);
        when(trustService.listActiveByProjectAndIssuer("DEMO", "https://idp.example")).thenReturn(List.of(uploadPol));
        when(trusts.holdActive("tp_up")).thenReturn(true);
        when(trusts.findById("tp_up")).thenReturn(Optional.of(liveUploadRow));
        when(verifier.verifyAgainst(validParsed, uploadPol))
                .thenReturn(Optional.of(new VerifiedToken("repo:acme/a", null, null, "jti-h", NOW.plusSeconds(600))));
        when(jtis.consume(eq("tp_up"), eq("jti-h"), any(), any())).thenReturn(true);

        ExchangeResult minTtl = service.exchange("DEMO", "good", 10);
        assertThat(minTtl.expiresInSeconds()).isEqualTo(CiOidcExchangeService.MIN_TTL_SECONDS);
        assertThat(minTtl.scopes()).containsExactly(Scope.TEST_UPLOAD.token());

        ExchangeResult maxTtl = service.exchange("DEMO", "good", 99_999);
        assertThat(maxTtl.expiresInSeconds()).isEqualTo(CiOidcExchangeService.MAX_TTL_SECONDS);

        assertThat(service.exchange("DEMO", "good", null).expiresInSeconds()).as("no requested lifetime")
                .isEqualTo(CiOidcExchangeService.DEFAULT_TTL_SECONDS);

        // A policy that is paused, revoked or gone between HTTP verification and commitExchange cannot be held: rejected cleanly
        when(trusts.holdActive("tp_up")).thenReturn(false);
        assertThatThrownBy(() -> service.exchange("DEMO", "good", 900))
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code())
                .isEqualTo(TrustCode.CI_OIDC_REJECTED);

        // A policy that is active but was changed since it verified the token stores nothing, and the token is not used up
        when(trusts.holdActive("tp_up")).thenReturn(true);
        when(trusts.findById("tp_up")).thenReturn(Optional.of(new PolicyRow("tp_up", "DEMO", "Up", "https://idp.example", "aud",
                "repo:acme/release", JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 1L, ACTOR.value(), NOW,
                ACTOR.value(), NOW)));
        clearInvocations(jtis, exchanges);
        assertThatThrownBy(() -> service.exchange("DEMO", "good", 900)).satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));
        verify(jtis, never()).consume(any(), any(), any(), any());
        verify(exchanges, never()).insert(any());
        when(trusts.findById("tp_up")).thenReturn(Optional.of(liveUploadRow));

        // JTI replay returns empty from commitExchange -> CI_OIDC_REJECTED
        when(jtis.consume(eq("tp_up"), eq("jti-h"), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.exchange("DEMO", "good", 900))
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code())
                .isEqualTo(TrustCode.CI_OIDC_REJECTED);
        when(jtis.consume(eq("tp_up"), eq("jti-h"), any(), any())).thenReturn(true);

        // Rate limit window cleanup after 61 seconds + 60/min limit enforcement of verified exchanges
        clock.advance(Duration.ofSeconds(61));
        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            service.exchange("DEMO", "good", 900);
        }
        assertThatThrownBy(() -> service.exchange("DEMO", "good", 900))
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code())
                .isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED);

        // A token that another policy does not verify is refused without being counted: only the policy above is tracked
        OidcTrustPolicy other = new OidcTrustPolicy("tp_m", "DEMO", "M", "https://idp.example", "aud",
                "repo:acme/*", List.of(), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trustService.listActiveByProjectAndIssuer("DEMO", "https://idp.example")).thenReturn(List.of(other));
        when(verifier.verifyAgainst(validParsed, other)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.exchange("DEMO", "good", 900))
                .satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));
        assertThat(service.trackedPolicies()).isOne();

        // authenticate boundaries
        assertThat(service.authenticate(null)).isEmpty();
        assertThat(service.authenticate("bad_01234567890123456789")).isEmpty();
        assertThat(service.authenticate("vdc_short")).isEmpty();

        String rawUnknown = "vdc_unknown0123456789abcdef0123";
        when(exchanges.findByTokenHash(Sha256.ofText(rawUnknown).hex())).thenReturn(Optional.empty());
        assertThat(service.authenticate(rawUnknown)).isEmpty();

        String rawMissingPolicy = "vdc_nopolicy0123456789abcdef012";
        CiExchangeToken exNoPolicy = new CiExchangeToken("cx_1", "tp_gone", "DEMO", Sha256.ofText(rawMissingPolicy).hex(),
                CiExchangeToken.UPLOAD_AND_SYNC, "sub", null, null, clock.instant(), clock.instant().plusSeconds(300), null);
        when(exchanges.findByTokenHash(exNoPolicy.tokenHash())).thenReturn(Optional.of(exNoPolicy));
        when(trusts.findById("tp_gone")).thenReturn(Optional.empty());
        assertThat(service.authenticate(rawMissingPolicy)).isEmpty();

        // Active policy with allowSyncFlag=0 narrows exchange token's allowSync to false
        String rawNarrow = "vdc_narrow0123456789abcdef01234";
        CiExchangeToken exNarrow = new CiExchangeToken("cx_2", "tp_nosync", "DEMO", Sha256.ofText(rawNarrow).hex(),
                CiExchangeToken.UPLOAD_AND_SYNC, "sub", null, null, clock.instant(), clock.instant().plusSeconds(300), null);
        when(exchanges.findByTokenHash(exNarrow.tokenHash())).thenReturn(Optional.of(exNarrow));
        PolicyRow activeNoSync = new PolicyRow("tp_nosync", "DEMO", "CI", "https://idp.example", "aud", "sub*",
                JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trusts.findById("tp_nosync")).thenReturn(Optional.of(activeNoSync));
        CiCaller narrowedCaller = service.authenticate(rawNarrow).orElseThrow();
        assertThat(narrowedCaller.allowSync()).isFalse();

        // Paused policy rejects authenticate even if exchange token itself is still live
        String rawPaused = "vdc_paused0123456789abcdef01234";
        CiExchangeToken exPaused = new CiExchangeToken("cx_3", "tp_paused", "DEMO", Sha256.ofText(rawPaused).hex(),
                CiExchangeToken.UPLOAD_ONLY, "sub", null, null, clock.instant(), clock.instant().plusSeconds(300), null);
        when(exchanges.findByTokenHash(exPaused.tokenHash())).thenReturn(Optional.of(exPaused));
        PolicyRow pausedAuthRow = new PolicyRow("tp_paused", "DEMO", "CI", "https://idp.example", "aud", "sub*",
                JsonDocument.of("[]"), 0, 1, null, null, OidcTrustState.PAUSED, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trusts.findById("tp_paused")).thenReturn(Optional.of(pausedAuthRow));
        assertThat(service.authenticate(rawPaused)).isEmpty();

        // Upload-only token under allowSyncFlag=1 policy keeps allowSync=false
        String rawUploadOnly = "vdc_uponly0123456789abcdef01234";
        CiExchangeToken exUpOnly = new CiExchangeToken("cx_4", "tp_sync", "DEMO", Sha256.ofText(rawUploadOnly).hex(),
                CiExchangeToken.UPLOAD_ONLY, "sub", null, null, clock.instant(), clock.instant().plusSeconds(300), null);
        when(exchanges.findByTokenHash(exUpOnly.tokenHash())).thenReturn(Optional.of(exUpOnly));
        PolicyRow activeSyncRow = new PolicyRow("tp_sync", "DEMO", "CI", "https://idp.example", "aud", "sub*",
                JsonDocument.of("[]"), 0, 1, null, null, OidcTrustState.ACTIVE, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trusts.findById("tp_sync")).thenReturn(Optional.of(activeSyncRow));
        assertThat(service.authenticate(rawUploadOnly).orElseThrow().allowSync()).isFalse();
    }
}
