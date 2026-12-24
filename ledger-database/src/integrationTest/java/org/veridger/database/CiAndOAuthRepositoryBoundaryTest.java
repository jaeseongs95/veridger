// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.CiTokenRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.FamilyFilter;
import org.veridger.database.repository.OidcJtiRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.OidcTrustRepository.PolicyRow;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;

/**
 * Real PostgreSQL 18 boundary tests for CI & OAuth repositories: {@link OidcTrustRepository},
 * {@link OidcJtiRepository}, {@link CiExchangeTokenRepository}, {@link CiTokenRepository},
 * {@link OAuthTokenRepository}, {@link OAuthPendingConsentRepository}, and {@link OAuthClientRepository}.
 */
@VeridgerKind("INT")
@DatabaseTest
class CiAndOAuthRepositoryBoundaryTest {

    private static final Instant START = Instant.parse("2026-12-10T10:00:00Z");

    private LedgerTestContext ctx;
    private ProjectRepository projects;
    private OidcTrustRepository trusts;
    private OidcJtiRepository jtis;
    private CiExchangeTokenRepository exchanges;
    private CiTokenRepository ciTokens;
    private OAuthClientRepository clients;
    private OAuthTokenRepository oauthTokens;
    private OAuthPendingConsentRepository pendingConsents;
    private LedgerSessionRepository sessions;
    private SessionGrantRepository grants;
    private IdAllocator ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        projects = ctx.bean(ProjectRepository.class);
        trusts = ctx.bean(OidcTrustRepository.class);
        jtis = ctx.bean(OidcJtiRepository.class);
        exchanges = ctx.bean(CiExchangeTokenRepository.class);
        ciTokens = ctx.bean(CiTokenRepository.class);
        clients = ctx.bean(OAuthClientRepository.class);
        oauthTokens = ctx.bean(OAuthTokenRepository.class);
        pendingConsents = ctx.bean(OAuthPendingConsentRepository.class);
        sessions = ctx.bean(LedgerSessionRepository.class);
        grants = ctx.bean(SessionGrantRepository.class);
        ids = ctx.bean(IdAllocator.class);
    }

    private ProjectId createProject(String suffix) {
        ProjectId pid = ProjectId.of("CI_" + suffix);
        LedgerTestContext.asVoid(AuthorId.OWNER, () -> ctx.txVoid(() ->
                projects.insert(Project.open(pid, ProjectCode.of("C" + suffix), "Project " + suffix))));
        return pid;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0366")
    @Test
    @DisplayName("OidcTrustRepository, OidcJtiRepository, CiExchangeTokenRepository, and CiTokenRepository enforce optimistic locking, replay, and batch pruning")
    void ciRepositoriesLifecycleAndBoundaries() {
        ProjectId pid = createProject("OIDC");
        String issuer = "https://idp-" + UUID.randomUUID() + ".example";
        String policyId = "tp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        assertThat(trusts.hasActivePolicyForIssuer(issuer)).isFalse();
        assertThat(trusts.hasActivePrivateJwksPolicyForIssuer(issuer)).isFalse();

        PolicyRow row = new PolicyRow(policyId, pid.value(), "Main CI", issuer, "veridger:demo", "repo:acme/*",
                JsonDocument.of("[]"), 0, 1, "ref", "sha", OidcTrustState.ACTIVE, 0L, "owner", START, "owner", START);
        ctx.txVoid(() -> trusts.insert(row));

        assertThat(trusts.hasActivePolicyForIssuer(issuer)).isTrue();
        assertThat(trusts.hasActivePrivateJwksPolicyForIssuer(issuer)).isTrue();
        assertThat(trusts.findById(policyId)).contains(row);
        assertThat(trusts.listByProject(pid.value())).extracting(PolicyRow::id).contains(policyId);
        assertThat(trusts.listActiveByProjectAndIssuer(pid.value(), issuer)).extracting(PolicyRow::id).contains(policyId);
        assertThat(trusts.listAll(50)).extracting(PolicyRow::id).contains(policyId);

        // Optimistic lock update: wrong expected version returns false, matching version succeeds and increments
        PolicyRow updated = new PolicyRow(policyId, pid.value(), "Main CI v2", issuer, "veridger:demo", "repo:acme/*",
                JsonDocument.of("[]"), 1, 0, "ref", "sha", OidcTrustState.ACTIVE, 1L, "owner", START, "owner",
                START.plusSeconds(30));
        assertThat(ctx.tx(() -> trusts.update(updated, 99L))).isFalse();
        assertThat(ctx.tx(() -> trusts.update(updated, 0L))).isTrue();
        assertThat(trusts.hasActivePrivateJwksPolicyForIssuer(issuer)).isFalse();

        // State update with wrong version fails, matching version succeeds
        assertThat(ctx.tx(() -> trusts.updateState(policyId, OidcTrustState.PAUSED, 0L, "owner", START.plusSeconds(60))))
                .isFalse();
        assertThat(ctx.tx(() -> trusts.updateState(policyId, OidcTrustState.PAUSED, 1L, "owner", START.plusSeconds(60))))
                .isTrue();
        assertThat(trusts.hasActivePolicyForIssuer(issuer)).isFalse();

        // OidcJtiRepository: consume once, replay false, pruneExpired(0) -> 0, pruneExpired deletes expired only
        String jtiExpired = Sha256.ofText("jti-exp-" + UUID.randomUUID()).hex();
        String jtiLive = Sha256.ofText("jti-live-" + UUID.randomUUID()).hex();
        assertThat(ctx.tx(() -> jtis.consume(policyId, jtiExpired, START.plusSeconds(10), START))).isTrue();
        assertThat(ctx.tx(() -> jtis.consume(policyId, jtiExpired, START.plusSeconds(10), START))).isFalse();
        assertThat(ctx.tx(() -> jtis.consume(policyId, jtiLive, START.plusSeconds(600), START))).isTrue();
        // a replay leaves the transaction usable: the read after it, in the same transaction, answers
        assertThat(ctx.tx(() -> {
            assertThat(jtis.consume(policyId, jtiLive, START.plusSeconds(600), START)).isFalse();
            return trusts.findById(policyId).orElseThrow().id();
        })).isEqualTo(policyId);
        assertThat(ctx.tx(() -> jtis.pruneExpired(START.plusSeconds(60), 0))).isZero();
        assertThat(ctx.tx(() -> jtis.pruneExpired(START.plusSeconds(60), 10))).isEqualTo(1);

        // CiExchangeTokenRepository: insert, findById/Hash, revokeByTrustId, pruneExpired(0) & pruneExpired(>0)
        String exId1 = "cx_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String exId2 = "cx_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        CiExchangeToken ex1 = new CiExchangeToken(exId1, policyId, pid.value(), Sha256.ofText("t1-" + exId1).hex(),
                CiExchangeToken.UPLOAD_ONLY, "sub1", "refs/heads/main", "abc", START, START.plusSeconds(30), null);
        CiExchangeToken ex2 = new CiExchangeToken(exId2, policyId, pid.value(), Sha256.ofText("t2-" + exId2).hex(),
                CiExchangeToken.UPLOAD_AND_SYNC, "sub2", null, null, START, START.plusSeconds(3600), null);
        ctx.txVoid(() -> {
            exchanges.insert(ex1);
            exchanges.insert(ex2);
        });
        assertThat(exchanges.findById(exId1)).contains(ex1);
        assertThat(exchanges.findByTokenHash(ex1.tokenHash())).contains(ex1);
        assertThat(ctx.tx(() -> exchanges.pruneExpired(START.plusSeconds(120), 0))).isZero();
        assertThat(ctx.tx(() -> exchanges.pruneExpired(START.plusSeconds(120), 10))).isEqualTo(1);
        assertThat(ctx.tx(() -> exchanges.revokeByTrustId(policyId, START.plusSeconds(120)))).isEqualTo(1);
        assertThat(ctx.tx(() -> exchanges.pruneExpired(START.plusSeconds(200), 10))).isEqualTo(1);

        // CiTokenRepository: touchLastUsed & revoke both true and false branches
        String ctId = "ct_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        CiToken ciTok = new CiToken(ctId, pid.value(), null, "nightly", "vdu_12345678",
                Sha256.ofText("vdu-" + ctId).hex(), CiToken.UPLOAD_SCOPE, "owner", START, START.plusSeconds(300),
                null, null, null);
        ctx.txVoid(() -> ciTokens.insert(ciTok));
        assertThat(ctx.tx(() -> ciTokens.touchLastUsed(ctId, START.plusSeconds(10)))).isTrue();
        assertThat(ctx.tx(() -> ciTokens.touchLastUsed(ctId, START.plusSeconds(500)))).isFalse();
        assertThat(ctx.tx(() -> ciTokens.revoke(ctId, START.plusSeconds(20), "owner"))).isTrue();
        assertThat(ctx.tx(() -> ciTokens.revoke(ctId, START.plusSeconds(25), "owner"))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9528")
    @Test
    @DisplayName("an exchange token that is revoked after the clock was set back is revoked, at the time it was made")
    void anExchangeTokenIsRevokedAlthoughTheClockWentBack() {
        ProjectId pid = createProject("BACK");
        String policyId = "tp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String id = "cx_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ctx.txVoid(() -> {
            trusts.insert(new PolicyRow(policyId, pid.value(), "Set back", "https://idp-" + policyId + ".example", "veridger:demo",
                    "repo:acme/*", JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, "owner", START, "owner", START));
            exchanges.insert(new CiExchangeToken(id, policyId, pid.value(), Sha256.ofText(id).hex(), CiExchangeToken.UPLOAD_ONLY,
                    "sub", null, null, START, START.plusSeconds(30), null));
        });

        assertThat(ctx.tx(() -> exchanges.revokeByTrustId(policyId, START.minusSeconds(1)))).isEqualTo(1);

        assertThat(exchanges.findById(id).orElseThrow().revokedAt()).isEqualTo(START);
        // the other test of the exchange tokens counts the expired rows of the whole table
        assertThat(ctx.tx(() -> exchanges.pruneExpired(START.plusSeconds(60), 10))).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0367")
    @Test
    @DisplayName("OAuthTokenRepository, OAuthPendingConsentRepository, and OAuthClientRepository cover project filters, zero-batch guards, and revoked-DCR immediate pruning")
    void oauthRepositoriesBoundaryPaths() {
        ProjectId pid = createProject("OAUTH");
        String cidLiveDcr = "oc_live_" + UUID.randomUUID().toString().substring(0, 8);
        String cidRevDcr = "oc_rev_" + UUID.randomUUID().toString().substring(0, 8);
        String cidManual = "oc_man_" + UUID.randomUUID().toString().substring(0, 8);

        ctx.txVoid(() -> {
            clients.insert(new ClientRow(cidLiveDcr, null, "Unused Live DCR",
                    JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"), OAuthRegistrationKind.DCR,
                    OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null));
            clients.insert(new ClientRow(cidRevDcr, null, "Unused Revoked DCR",
                    JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"), OAuthRegistrationKind.DCR,
                    OAuthClientAuthMethod.NONE, START, "dcr:anonymous", START.plusSeconds(5), "owner"));
            clients.insert(new ClientRow(cidManual, null, "Manual Client",
                    JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"), OAuthRegistrationKind.MANUAL,
                    OAuthClientAuthMethod.NONE, START, "owner", null, null));
        });

        // deleteUnusedDynamicImmediate: batchSize <= 0 returns 0; positive batch deletes both live and revoked unused DCR clients
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamicImmediate(0))).isZero();
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamicImmediate(10))).isGreaterThanOrEqualTo(2);
        assertThat(clients.findByClientId(cidLiveDcr)).isEmpty();
        assertThat(clients.findByClientId(cidRevDcr)).isEmpty();
        assertThat(clients.findByClientId(cidManual)).isPresent();

        // Pending consent consume replay & batchSize <= 0 guard
        String consentId = "ocn_" + UUID.randomUUID().toString().substring(0, 12);
        ctx.txVoid(() -> pendingConsents.insert(new OAuthPendingConsent(consentId, cidManual, "passkey:owner",
                "http://127.0.0.1:8080/cb", "st", "challenge", "https://mcp.example/mcp", "mcp:tools",
                START, START.plusSeconds(600), null)));
        assertThat(ctx.tx(() -> pendingConsents.consume(consentId, "passkey:owner", START.plusSeconds(10)))).isTrue();
        assertThat(ctx.tx(() -> pendingConsents.consume(consentId, "passkey:owner", START.plusSeconds(15)))).isFalse();
        assertThat(ctx.tx(() -> pendingConsents.pruneExpiredOrConsumed(START.plusSeconds(20), 0))).isZero();
        assertThat(ctx.tx(() -> pendingConsents.pruneExpiredOrConsumed(START.plusSeconds(20), 10))).isGreaterThanOrEqualTo(1);

        // OAuthTokenRepository.familyPageFiltered with projectId filter (both liveOnly=false and liveOnly=true) + revokeAllLiveFamilies
        AuthorId author = AuthorId.of("oauth:f" + UUID.randomUUID().toString().replace("-", "").substring(0, 10));
        String famId = "fam_" + UUID.randomUUID().toString().substring(0, 10);
        ctx.txVoid(() -> {
            sessions.insert(author, 1L, null, true, null);
            long grantId = ids.next(Counter.SESSION_GRANT);
            grants.insert(SessionGrant.issue(grantId, author, pid, Scope.READ, AuthorId.OWNER, START, null, "test", 1L));
            oauthTokens.insertFamily(new OAuthTokenFamily(famId, cidManual, author, "owner",
                    "https://mcp.example/mcp", "mcp:tools", START, START, START.plusSeconds(3600), null, null, null));
        });

        List<OAuthTokenFamily> byProjectAll = oauthTokens.familyPageFiltered(
                new FamilyFilter(false, null, null, pid.value(), null), START.plusSeconds(10), null, 10);
        assertThat(byProjectAll).extracting(OAuthTokenFamily::familyId).contains(famId);

        List<OAuthTokenFamily> byProjectLive = oauthTokens.familyPageFiltered(
                new FamilyFilter(true, cidManual, author.value(), pid.value(), START.minusSeconds(1)),
                START.plusSeconds(10), null, 10);
        assertThat(byProjectLive).extracting(OAuthTokenFamily::familyId).contains(famId);

        assertThat(ctx.tx(() -> oauthTokens.revokeAllLiveFamilies(START.plusSeconds(30), "owner",
                OAuthRevocationReason.OWNER_REVOKED))).isGreaterThanOrEqualTo(1);
    }
}
