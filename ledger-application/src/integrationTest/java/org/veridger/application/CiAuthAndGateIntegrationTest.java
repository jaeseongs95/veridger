// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.apptest.StubOidcKeys;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcKeySource;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;

/**
 * End-to-end PG18 tests for project CI upload tokens, vendor-neutral OIDC trust policies, RS256/ES256 JWT exchange,
 * jti replay refusal, and test_ci_gate=N/Y test gate enforcement.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CiAuthAndGateIntegrationTest {

    /** The sync of a suite that a pipeline sends for the milestone. */
    private static TestSyncCommand suite(Scenario s, String milestoneId, List<TestInput> tests) {
        return new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), milestoneId, null, null, null, "backend",
                tests, "main", Scenario.REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0024")
    @Test
    @DisplayName("CI upload token: hash-only storage, milestone/project scoping, test_sync refusal, immediate revoke, and test_ci_gate toggle")
    void uploadTokenScopingRevokeAndCiGateToggle(Scenario s) {
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.ensureMilestone("ci-v1");
        s.ensureMilestone("ci-v2");
        MilestoneRepository msRepo = s.bean(MilestoneRepository.class);
        String ms1 = msRepo.readiness(s.projectId(), true).stream().filter(r -> "ci-v1".equals(r.name())).findFirst()
                .orElseThrow().id();
        String ms2 = msRepo.readiness(s.projectId(), true).stream().filter(r -> "ci-v2".equals(r.name())).findFirst()
                .orElseThrow().id();

        TestSyncService testSync = s.bean(TestSyncService.class);
        TestRuns.sync(s, "ci-v1", "suite::case1");

        SaveService saves = s.bean(SaveService.class);
        String taskId = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("CI gated task")), Scenario.REASON, "ci-v1")).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", taskId, null, "CASE", TestRuns.caseId(s, "suite::case1"))));

        // Issue milestone-scoped CI upload token on ms1
        CiTokenService ciTokens = s.bean(CiTokenService.class);
        CiTokenService.IssuedToken issued = ciTokens.issue(
                new CiTokenService.IssueCommand(s.projectId(), ms1, "nightly runner", 30), TestOwners.OWNER);
        assertThat(issued.rawToken()).startsWith(CiToken.PREFIX);
        assertThat(issued.token().tokenPrefix()).startsWith(CiToken.PREFIX).hasSize(12);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ci_token WHERE token_hash = ? OR token_prefix = ?").param(issued.rawToken()).param(issued.rawToken()).query(Long.class).single()).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT operation FROM owner_audit WHERE subject = ?")
                .param(issued.token().id() + "|" + s.projectId()).query(String.class).list()).containsExactly("CI_TOKEN_ISSUE");

        // Authenticate and verify last_used_at updates
        CiAuthService ciAuth = s.bean(CiAuthService.class);
        CiCaller caller = ciAuth.authenticateBearer(issued.rawToken()).orElseThrow();
        assertThat(caller.authorId().value()).isEqualTo("ci:" + issued.token().id());
        assertThat(ciTokens.findById(issued.token().id()).orElseThrow().lastUsedAt()).isNotNull();

        // Refused on test_sync
        List<TestInput> second = TestRuns.tests(s, "suite::case2");
        Expect.fails(() -> testSync.syncAsCi(caller, suite(s, ms1, second)), TrustCode.CI_SCOPE_FORBIDDEN);

        // Refused on another milestone (ms2)
        Expect.fails(() -> testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms2, null, "rk-other-ms", "ci-env",
                List.of(TestRuns.result(s, "suite::case1", "PASS")),
                Scenario.REASON)), TrustCode.CI_SCOPE_FORBIDDEN);

        // Refused on another project
        String otherProject = s.bean(ProjectService.class).add(new ProjectCommand(
                "other-" + UUID.randomUUID().toString().substring(0, 6),
                "OT" + UUID.randomUUID().toString().substring(0, 3).toUpperCase(Locale.ROOT), "Other", null, List.of()),
                TestOwners.OWNER).id().value();
        Expect.fails(() -> testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                otherProject, ms1, null, "rk-other-proj", "ci-env",
                List.of(TestRuns.result(s, "suite::case1", "PASS")),
                Scenario.REASON)), TrustCode.CI_SCOPE_FORBIDDEN);

        // Upload PASS on ms1 via CI token
        var ciRes = testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null, "ci-run-1", "linux-runner",
                List.of(TestRuns.result(s, "suite::case1", "PASS")),
                Scenario.REASON));
        assertThat(ciRes.pass()).isEqualTo(1);
        assertThat(ciRes.author()).isEqualTo("ci:" + issued.token().id());
        TestRunRepository.Run storedRun = s.bean(TestRunRepository.class).run(ciRes.runId()).orElseThrow();
        assertThat(storedRun.source()).isEqualTo(TestRunSource.CI);

        // Default test_ci_gate=N: CI run is recorded and visible, but does NOT satisfy TestStandings or TestGate!
        TestStandings standings = s.bean(TestStandings.class);
        assertThat(standings.of(s.projectId(), ms1).values().iterator().next().satisfied()).isFalse();
        TransitionService transitions = s.bean(TransitionService.class);
        Expect.fails(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                taskId, s.task(taskId).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null)), TransitionCode.TESTS_INCOMPLETE);

        // Flip test_ci_gate=Y -> CI PASS now satisfies TestStandings and TestGate!
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_ci_gate", List.of("Y"), null)), null, TestOwners.OWNER);
        assertThat(standings.of(s.projectId(), ms1).values().iterator().next().satisfied()).isTrue();
        var completed = transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                taskId, s.task(taskId).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null));
        assertThat(completed.to()).isEqualTo("COMPLETED");

        // Flip test_ci_gate back to N -> standings exclude CI run again immediately
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_ci_gate", List.of("N"), null)), null, TestOwners.OWNER);
        assertThat(standings.of(s.projectId(), ms1).values().iterator().next().satisfied()).isFalse();

        // Immediate revoke stops all further requests
        ciTokens.revoke(issued.token().id(), TestOwners.OWNER);
        assertThat(ciAuth.authenticateBearer(issued.rawToken())).isEmpty();
        Expect.fails(() -> testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null, "ci-run-after-revoke", "linux-runner",
                List.of(TestRuns.result(s, "suite::case1", "PASS")),
                Scenario.REASON)), TrustCode.CI_CREDENTIAL_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10083")
    @Test
    @DisplayName("a CI write that meets the revocation of its upload token or of its trust policy writes nothing once the revocation "
            + "is done")
    void aCiWriteBehindTheRevocationOfItsCredentialWritesNothing(Scenario s) throws Exception {
        s.bean(ProjectAttributeService.class).set(s.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)),
                null, TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync");
        s.ensureMilestone("ci-race");
        String milestone = s.bean(MilestoneRepository.class).readiness(s.projectId(), true).getFirst().id();
        TestRuns.sync(s, "ci-race", "suite::case1");

        CiTokenService tokens = s.bean(CiTokenService.class);
        CiTokenService.IssuedToken issued = tokens.issue(
                new CiTokenService.IssueCommand(s.projectId(), milestone, "runner", 30), TestOwners.OWNER);
        CiCaller uploader = s.bean(CiAuthService.class).authenticateBearer(issued.rawToken()).orElseThrow();
        refusedBehind(s, uploader, milestone, () -> tokens.revoke(issued.token().id(), TestOwners.OWNER));

        OidcTrustService policies = s.bean(OidcTrustService.class);
        OidcTrustPolicy policy = policies.create(new OidcTrustService.SavePolicyCommand(s.projectId(), "pipeline",
                "https://oidc-race.example.test", "veridger:race-test", "job:build-*", List.of(), false, false, null, null,
                OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });
        // the policy accepts another subject: the token issued for the old one ends, and a new label ends nothing
        CiCaller first = exchanged(s, policy);
        OidcTrustPolicy renamed = policies.update(policy.id(), new OidcTrustService.SavePolicyCommand(s.projectId(), "renamed",
                policy.issuer(), policy.audience(), policy.subjectPattern(), List.of(), false, false, null, null, null),
                policy.version(), TestOwners.OWNER, () -> { });
        s.bean(CiAuthService.class).requireLive(first.authorId(), first.credentialId(), s.projectId(), milestone, Scope.TEST_UPLOAD);
        refusedBehind(s, first, milestone, () -> policies.update(policy.id(), new OidcTrustService.SavePolicyCommand(s.projectId(),
                "renamed", policy.issuer(), policy.audience(), "job:release-*", List.of(), false, false, null, null, null),
                renamed.version(), TestOwners.OWNER, () -> { }));

        CiCaller second = exchanged(s, policy);
        refusedBehind(s, second, milestone, () -> policies.setState(policy.id(), OidcTrustState.REVOKED, renamed.version() + 1,
                TestOwners.OWNER, () -> { }));
    }

    /** The caller of a new live exchange token of {@code policy}. */
    private static CiCaller exchanged(Scenario s, OidcTrustPolicy policy) {
        Instant now = s.bean(Clock.class).instant();
        String id = "cx_" + Scenario.uuid();
        CiExchangeToken exchanged = new CiExchangeToken(id, policy.id(), s.projectId(), Sha256.ofText(id).hex(),
                CiExchangeToken.UPLOAD_ONLY, "job:build-1", null, null, now, now.plusSeconds(900), null);
        s.ctx().txVoid(() -> s.bean(CiExchangeTokenRepository.class).insert(exchanged));
        return new CiCaller(exchanged.authorId(), exchanged.id(), s.projectId(), null, false, "job:build-1", null, null, true);
    }

    /** An upload of {@code caller} that starts while {@code revocation} is done and not committed yet leaves nothing behind. */
    private static void refusedBehind(Scenario s, CiCaller caller, String milestone, Runnable revocation) throws Exception {
        String key = Scenario.uuid();
        HeldTransaction<Boolean> revoked = HeldTransaction.start(s.ctx(), () -> {
            revocation.run();
            return true;
        });
        assertThat(revoked.commitAgainst(() -> s.bean(TestSyncService.class).resultsAsCi(caller, new TestResultsCommand(key,
                s.projectId(), milestone, null, key, "ci-env", List.of(TestRuns.result(s, "suite::case1", "PASS")),
                Scenario.REASON)))).as(caller.authorId().value()).contains(TrustCode.CI_CREDENTIAL_INVALID);
        assertThat(s.testRunCountInProject()).isZero();
        assertThat(s.requestReceiptCountForKey(key)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10259")
    @Test
    @DisplayName("an exchange that meets the pause or a narrower version of its trust policy issues no token, so none is live afterwards")
    void anExchangeBehindThePauseOfItsPolicyIssuesNothing(Scenario s) throws Exception {
        String issuer = "https://oidc-pause.example.test";
        OidcTrustService policies = s.bean(OidcTrustService.class);
        OidcTrustPolicy policy = policies.create(new OidcTrustService.SavePolicyCommand(s.projectId(), "pipeline", issuer,
                "veridger:pause", "job:build-*", List.of(), false, false, null, null, OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keys = generator.generateKeyPair();
        s.bean(StubOidcKeys.class).put(issuer,
                (_, _, _) -> List.of(new OidcKeySource.VerificationKey("ec-p1", "ES256", keys.getPublic())));
        Instant now = s.bean(Clock.class).instant();
        String jwt = signJwt(s.bean(LedgerJson.class), "ES256", "ec-p1", keys.getPrivate(), Map.of("iss", issuer, "aud",
                "veridger:pause", "sub", "job:build-1", "iat", now.getEpochSecond(), "exp",
                now.plusSeconds(300).getEpochSecond(), "jti", "j-pause-1"));

        HeldTransaction<OidcTrustPolicy> pause = HeldTransaction.start(s.ctx(),
                () -> policies.setState(policy.id(), OidcTrustState.PAUSED, policy.version(), TestOwners.OWNER, () -> { }));
        assertThat(pause.commitAgainst(() -> s.bean(CiOidcExchangeService.class).exchange(s.projectId(), jwt, null)))
                .contains(TrustCode.CI_OIDC_REJECTED);
        assertThat(exchangesOf(s, policy)).isZero();

        // the same for a policy that stays active and accepts another subject from now on
        OidcTrustPolicy again = policies.setState(policy.id(), OidcTrustState.ACTIVE, policy.version() + 1, TestOwners.OWNER,
                () -> { });
        HeldTransaction<OidcTrustPolicy> narrowed = HeldTransaction.start(s.ctx(),
                () -> policies.update(policy.id(), new OidcTrustService.SavePolicyCommand(s.projectId(), "pipeline", issuer,
                        "veridger:pause", "job:release-*", List.of(), false, false, null, null, null), again.version(),
                        TestOwners.OWNER, () -> { }));
        assertThat(narrowed.commitAgainst(() -> s.bean(CiOidcExchangeService.class).exchange(s.projectId(), jwt, null)))
                .contains(TrustCode.CI_OIDC_REJECTED);
        assertThat(exchangesOf(s, policy)).isZero();
    }

    private static long exchangesOf(Scenario s, OidcTrustPolicy policy) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ci_exchange WHERE trust_id = ?").param(policy.id())
                .query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0027")
    @Test
    @DisplayName("OIDC trust policy validation, RS256/ES256 verification, jti replay refusal, the pause and return of a "
            + "policy, and CI metadata recording")
    void oidcPolicyVerificationAndExchange(Scenario s) throws Exception {
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        // the author writes the cases that the pipeline then links
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync");
        s.ensureMilestone("oidc-v1");
        String ms1 = s.bean(MilestoneRepository.class).readiness(s.projectId(), true).stream()
                .filter(r -> "oidc-v1".equals(r.name())).findFirst().orElseThrow().id();

        OidcTrustService trustService = s.bean(OidcTrustService.class);
        String issuer = "https://oidc.example.test";
        String aud = "veridger:test-server";

        // Wildcard-only subject with no claim rules -> rejected
        Expect.refused(() -> trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(), "too broad",
                issuer, aud, "*", List.of(), false, false, null, null, OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { }),
                "subject_pattern", ValidationReason.CI_OIDC_POLICY_TOO_BROAD);

        // allowSync without protected EXACT claim rule -> rejected (even with GLOB rule!)
        Expect.refused(() -> trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(), "sync no prot",
                issuer, aud, "job:build-*", List.of(new OidcClaimRule("branch", OidcClaimMatch.GLOB, "release/*", 0)),
                true, false, null, null, OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { }), "allow_sync",
                ValidationReason.CI_OIDC_SYNC_REQUIRES_PROTECTED);

        // Valid policy with protected EXACT claim rule -> allows test_sync and maps ref/commit from generic claims
        OidcTrustPolicy policy = trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(),
                "release pipeline", issuer, aud, "job:release-*",
                List.of(new OidcClaimRule("branch", OidcClaimMatch.EXACT, "main", 1)),
                true, false, "branch", "sha", OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });
        assertThat(policy.allowsSync()).isTrue();

        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair rsaPair = rsaGen.generateKeyPair();
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecPair = ecGen.generateKeyPair();

        AtomicBoolean txActiveDuringKeyResolution = new AtomicBoolean(true);
        OidcKeySource stubKeys = (_, _, _) -> {
            txActiveDuringKeyResolution.set(TransactionSynchronizationManager.isActualTransactionActive());
            return List.of(
                    new OidcKeySource.VerificationKey("rsa-1", "RS256", rsaPair.getPublic()),
                    new OidcKeySource.VerificationKey("ec-1", "ES256", ecPair.getPublic()));
        };
        LedgerJson json = s.bean(LedgerJson.class);
        s.bean(StubOidcKeys.class).put(issuer, stubKeys);
        CiOidcExchangeService exchange = s.bean(CiOidcExchangeService.class);

        Instant now = s.bean(Clock.class).instant();
        // Reject alg=none
        String noneJwt = unsignedJwt(json, Map.of("alg", "none"), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "main", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-none"));
        Expect.fails(() -> exchange.exchange(s.projectId(), noneJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Reject lifetime > 1h
        String tooLongJwt = signJwt(json, "RS256", "rsa-1", rsaPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "main", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(3601).getEpochSecond(), "jti", "j-long"));
        Expect.fails(() -> exchange.exchange(s.projectId(), tooLongJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Reject expired > 5m skew
        String expiredJwt = signJwt(json, "RS256", "rsa-1", rsaPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "main", "iat", now.minusSeconds(1000).getEpochSecond(),
                "exp", now.minusSeconds(301).getEpochSecond(), "jti", "j-exp"));
        Expect.fails(() -> exchange.exchange(s.projectId(), expiredJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Reject wrong claim value
        String wrongClaimJwt = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "feature", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-claim"));
        Expect.fails(() -> exchange.exchange(s.projectId(), wrongClaimJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Valid RS256 exchange -> vdc_ token, and replay of same jti is rejected!
        String rsJwt = signJwt(json, "RS256", "rsa-1", rsaPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-42", "branch", "main", "sha", "deadbeef1234",
                "iat", now.getEpochSecond(), "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-unique-1"));
        var exchangedRs = exchange.exchange(s.projectId(), rsJwt, 1800);
        assertThat(txActiveDuringKeyResolution.get())
                .as("OIDC key resolution (remote HTTP discovery/JWKS) must execute outside any DB transaction")
                .isFalse();
        assertThat(exchangedRs.accessToken()).startsWith("vdc_");
        assertThat(exchangedRs.expiresInSeconds()).isEqualTo(1800);
        assertThat(exchangedRs.scopes()).containsExactly("test_upload", "test_sync");
        Expect.fails(() -> exchange.exchange(s.projectId(), rsJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Valid ES256 exchange -> syncs manifest and records CI metadata on test_run!
        String esJwt = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-99", "branch", "main", "sha", "cafebabe5678",
                "iat", now.getEpochSecond(), "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-unique-2"));
        var exchangedEs = exchange.exchange(s.projectId(), esJwt, null);
        CiCaller oidcCaller = s.bean(CiAuthService.class).authenticateBearer(exchangedEs.accessToken()).orElseThrow();
        assertThat(oidcCaller.authorId().value()).isEqualTo("ci-oidc:" + policy.id());
        assertThat(oidcCaller.allowSync()).isTrue();

        TestSyncService testSync = s.bean(TestSyncService.class);
        testSync.syncAsCi(oidcCaller, suite(s, ms1, TestRuns.tests(s, "oidc::case1")));
        var runRes = testSync.resultsAsCi(oidcCaller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null, "oidc-run-1", "ci-oidc",
                List.of(TestRuns.result(s, "oidc::case1", "PASS")),
                Scenario.REASON));
        TestRunRepository.Run run = s.bean(TestRunRepository.class).run(runRes.runId()).orElseThrow();
        assertThat(run.source()).isEqualTo(TestRunSource.CI);
        assertThat(run.ciSubject()).isEqualTo("job:release-99");
        assertThat(run.ciRef()).isEqualTo("main");
        assertThat(run.ciCommit()).isEqualTo("cafebabe5678");

        // a CI caller turns off the test of an unmet case as an author does, and the milestone shows who did it
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_ci_gate", List.of("Y"), null)), null, TestOwners.OWNER);
        testSync.syncAsCi(oidcCaller, suite(s, ms1, TestRuns.tests(s, "oidc::case1", "oidc::case2")));
        List<TestInput> secondOff = List.of(TestRuns.test(s, "oidc::case1", false), TestRuns.test(s, "oidc::case2", true));
        testSync.syncAsCi(oidcCaller, suite(s, ms1, secondOff));
        String second = TestRuns.caseId(s, "oidc::case2");
        assertThat(s.bean(TestScopeDropRepository.class).ofMilestone(ms1, List.of(second)))
                .singleElement().extracting(TestScopeDropRepository.Drop::droppedBy).isEqualTo("ci-oidc:" + policy.id());

        // Pausing the policy immediately invalidates issued vdc_ tokens
        trustService.setState(policy.id(), OidcTrustState.PAUSED, policy.version(), TestOwners.OWNER, () -> { });
        assertThat(s.bean(CiAuthService.class).authenticateBearer(exchangedEs.accessToken())).isEmpty();

        // A policy that is active again takes tokens again
        trustService.setState(policy.id(), OidcTrustState.ACTIVE, policy.version() + 1, TestOwners.OWNER, () -> { });
        String afterThePause = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-99", "branch", "main", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-unique-3"));
        assertThat(exchange.exchange(s.projectId(), afterThePause, null).accessToken()).startsWith("vdc_");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0026")
    @Test
    @DisplayName("jti-less OIDC JWT rejects padded and flipped-trailing-bit Base64URL replay variants without issuing a second token")
    void jtiLessOidcJwtRejectsNonCanonicalBase64UrlReplay(Scenario s) throws Exception {
        OidcTrustService trustService = s.bean(OidcTrustService.class);
        String issuer = "https://oidc-replay.example.test";
        String aud = "veridger:replay-test";
        OidcTrustPolicy policy = trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(),
                "replay policy", issuer, aud, "job:build-*", List.of(), false, false, null, null,
                OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });

        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecPair = ecGen.generateKeyPair();

        OidcKeySource stubKeys = (_, _, _) -> List.of(
                new OidcKeySource.VerificationKey("ec-r1", "ES256", ecPair.getPublic()));
        LedgerJson json = s.bean(LedgerJson.class);
        s.bean(StubOidcKeys.class).put(issuer, stubKeys);
        CiOidcExchangeService exchange = s.bean(CiOidcExchangeService.class);

        Instant now = s.bean(Clock.class).instant();
        // jti-less ES256 JWT: 64-byte signature encodes to 86 Base64URL chars with 4 unused low bits
        String canonicalJwt = signJwt(json, "ES256", "ec-r1", ecPair.getPrivate(), Map.of(
                "iss", issuer, "aud", aud, "sub", "job:build-1",
                "iat", now.getEpochSecond(), "exp", now.plusSeconds(300).getEpochSecond()));

        var first = exchange.exchange(s.projectId(), canonicalJwt, null);
        assertThat(first.accessToken()).startsWith("vdc_");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ci_exchange WHERE trust_id = ?").param(policy.id()).query(Long.class).single()).isEqualTo(1L);

        // Exact replay is refused
        Expect.fails(() -> exchange.exchange(s.projectId(), canonicalJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Padded signature variant (==) is refused and emits no second vdc_ token
        String paddedJwt = canonicalJwt + "==";
        Expect.fails(() -> exchange.exchange(s.projectId(), paddedJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Non-zero unused trailing bit in last ES256 signature character is refused and emits no second vdc_ token
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        char lastChar = canonicalJwt.charAt(canonicalJwt.length() - 1);
        char mutatedChar = alphabet.charAt(alphabet.indexOf(lastChar) ^ 0x01);
        String trailingBitJwt = canonicalJwt.substring(0, canonicalJwt.length() - 1) + mutatedChar;
        Expect.fails(() -> exchange.exchange(s.projectId(), trailingBitJwt, null), TrustCode.CI_OIDC_REJECTED);

        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ci_exchange WHERE trust_id = ?").param(policy.id()).query(Long.class).single()).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0025")
    @Test
    @DisplayName("ProjectService.edit refreshes test standings and milestone close gate when test_ci_gate toggles Y->N and N->Y")
    void projectServiceEditRefreshesTestStandingsInBothDirections(Scenario s) {
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        ProjectService projects = s.bean(ProjectService.class);
        ProjectRepository projectRepo = s.bean(ProjectRepository.class);
        MilestoneService milestones = s.bean(MilestoneService.class);
        CiTokenService ciTokens = s.bean(CiTokenService.class);
        CiAuthService ciAuth = s.bean(CiAuthService.class);
        TestSyncService testSync = s.bean(TestSyncService.class);

        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload");
        s.ensureMilestone("ms-edit");
        String msId = milestones.readiness(s.projectId(), true).stream()
                .filter(r -> "ms-edit".equals(r.name())).findFirst().orElseThrow().id();
        // a closed issue makes ms-edit READY_TO_CLOSE whenever tests_unmet == 0 (never EMPTY); it is closed before the project asks for tests
        SaveResult closed = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("closed work")), Scenario.REASON, "ms-edit"));
        s.deliver(Scenario.AUTHOR, closed.id(), Scenario.ref('a'));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("issue", closed.id(), 2, "VERIFIED", Scenario.EVIDENCE)));
        attrs.set(s.projectId(), List.of(
                ProjectAttrInput.single(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrInput.single(ProjectAttrDef.TEST_CI_GATE, "Y")), null, TestOwners.OWNER);

        TestRuns.sync(s, "ms-edit", List.of(TestRuns.test(s, "suite::ciOnly", false),
                TestRuns.test(s, "suite::disabledInGate", true)));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ? AND milestone_id = ? "
                + "AND disabled_flag = 1").param(s.projectId()).param(msId).query(Long.class).single()).isEqualTo(1L);
        assertThat(s.bean(TestStandings.class).of(s.projectId(), msId)).hasSize(1);

        CiTokenService.IssuedToken issued = ciTokens.issue(
                new CiTokenService.IssueCommand(s.projectId(), msId, "ci-runner", 7), TestOwners.OWNER);
        CiCaller ciCaller = ciAuth.authenticateBearer(issued.rawToken()).orElseThrow();
        testSync.resultsAsCi(ciCaller, new TestResultsCommand(UUID.randomUUID().toString(), s.projectId(), msId, null,
                "ci-only-run", "ci-env",
                List.of(TestRuns.result(s, "suite::ciOnly", "PASS")), Scenario.REASON));

        // With test_ci_gate=Y and CI PASS only, tests_unmet == 0 and milestone is READY_TO_CLOSE
        MilestoneService.Readiness before = milestones.readiness(s.projectId(), true).stream()
                .filter(r -> msId.equals(r.id())).findFirst().orElseThrow();
        assertThat(before.testsUnmet()).isZero();
        assertThat(before.readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);

        // Toggle test_ci_gate Y -> N via ProjectService.edit: tests_unmet MUST rise to 1 and close(force=false) MUST fail!
        Project cur1 = projectRepo.findById(ProjectId.of(s.projectId())).orElseThrow();
        projects.edit(new EditCommand(cur1.id().value(), cur1.displayName(), cur1.title(), cur1.isActive(),
                cur1.version(), List.of(ProjectAttrInput.single(ProjectAttrDef.TEST_CI_GATE, "N"))), TestOwners.OWNER);
        MilestoneService.Readiness afterOff = milestones.readiness(s.projectId(), true).stream()
                .filter(r -> msId.equals(r.id())).findFirst().orElseThrow();
        assertThat(afterOff.testsUnmet()).isEqualTo(1L);
        assertThat(afterOff.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
        Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, false,
                TestOwners.OWNER), TransitionCode.MILESTONE_NOT_READY);

        // Toggle test_ci_gate N -> Y via ProjectService.edit: tests_unmet MUST drop back to 0 and close(force=false) MUST succeed!
        Project cur2 = projectRepo.findById(ProjectId.of(s.projectId())).orElseThrow();
        projects.edit(new EditCommand(cur2.id().value(), cur2.displayName(), cur2.title(), cur2.isActive(),
                cur2.version(), List.of(ProjectAttrInput.single(ProjectAttrDef.TEST_CI_GATE, "Y"))), TestOwners.OWNER);
        MilestoneService.Readiness afterOn = milestones.readiness(s.projectId(), true).stream()
                .filter(r -> msId.equals(r.id())).findFirst().orElseThrow();
        assertThat(afterOn.testsUnmet()).isZero();
        assertThat(afterOn.readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, false, TestOwners.OWNER))
                .isTrue();
    }

    private static String unsignedJwt(LedgerJson json, Map<String, Object> header, Map<String, Object> payload) {
        String h = b64Url(json.write(header).text().getBytes(StandardCharsets.UTF_8));
        String p = b64Url(json.write(payload).text().getBytes(StandardCharsets.UTF_8));
        return h + "." + p + ".nosig";
    }

    private static String signJwt(LedgerJson json, String alg, String kid, PrivateKey key,
            Map<String, Object> payload) throws Exception {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", alg);
        header.put("kid", kid);
        header.put("typ", "JWT");
        String h = b64Url(json.write(header).text().getBytes(StandardCharsets.UTF_8));
        String p = b64Url(json.write(payload).text().getBytes(StandardCharsets.UTF_8));
        String signingInput = h + "." + p;
        Signature sig = Signature.getInstance("RS256".equals(alg) ? "SHA256withRSA" : "SHA256withECDSAinP1363Format");
        sig.initSign(key);
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + b64Url(sig.sign());
    }

    private static String b64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
