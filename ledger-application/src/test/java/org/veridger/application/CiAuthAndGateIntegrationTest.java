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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcJwtVerifier;
import org.veridger.application.ci.OidcKeySource;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.OidcJtiRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.testing.TestOwners;

/**
 * End-to-end PG18 tests for project CI upload tokens, vendor-neutral OIDC trust policies, RS256/ES256 JWT exchange,
 * jti replay refusal, per-policy 60/min rate limit, and test_ci_gate=N/Y test gate enforcement.
 */
@LedgerServiceTest
class CiAuthAndGateIntegrationTest {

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
        testSync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), ms1, null,
                List.of(new CaseInput("suite::case1", "junit", "case1", "Test.java", List.of("fast"), false)),
                List.of(), "rev-1", Scenario.REASON));

        SaveService saves = s.bean(SaveService.class);
        String taskId = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("CI gated task")), Scenario.REASON, "ci-v1")).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestScope(
                s.projectId(), "task", taskId, "add", null, null, null, "KEY", "suite::case1", null, Scenario.REASON)));

        // Issue milestone-scoped CI upload token on ms1
        CiTokenService ciTokens = s.bean(CiTokenService.class);
        CiTokenService.IssuedToken issued = ciTokens.issue(
                new CiTokenService.IssueCommand(s.projectId(), ms1, "nightly runner", 30), TestOwners.OWNER);
        assertThat(issued.rawToken()).startsWith(CiToken.PREFIX);
        assertThat(issued.token().tokenPrefix()).startsWith(CiToken.PREFIX).hasSize(12);
        assertThat(s.count("SELECT COUNT(*) FROM test_ci_token WHERE token_hash = ? OR token_prefix = ?",
                issued.rawToken(), issued.rawToken())).isZero();
        assertThat(s.count("SELECT COUNT(*) FROM owner_audit WHERE operation = 'CI_TOKEN_ISSUE'")).isGreaterThanOrEqualTo(1);

        // Authenticate and verify last_used_at updates
        CiAuthService ciAuth = s.bean(CiAuthService.class);
        CiCaller caller = ciAuth.authenticateBearer(issued.rawToken()).orElseThrow();
        assertThat(caller.authorId().value()).isEqualTo("ci:" + issued.token().id());
        assertThat(ciTokens.findById(issued.token().id()).orElseThrow().lastUsedAt()).isNotNull();

        // Refused on test_sync
        Expect.failure(() -> testSync.syncAsCi(caller, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null,
                List.of(new CaseInput("suite::case2", "junit", "case2", "Test.java", null, false)),
                List.of(), null, Scenario.REASON)), TrustCode.CI_SCOPE_FORBIDDEN);

        // Refused on another milestone (ms2)
        Expect.failure(() -> testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms2, null, "rk-other-ms", "ci-env",
                List.of(new ResultInput(null, "suite::case1", "PASS", false, 1, 10L, null)),
                Scenario.REASON)), TrustCode.CI_SCOPE_FORBIDDEN);

        // Refused on another project
        String otherProject = s.bean(ProjectService.class).add(new ProjectCommand(
                "other-" + UUID.randomUUID().toString().substring(0, 6),
                "OT" + UUID.randomUUID().toString().substring(0, 3).toUpperCase(Locale.ROOT), "Other", null, List.of()),
                TestOwners.OWNER).id().value();
        Expect.failure(() -> testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                otherProject, ms1, null, "rk-other-proj", "ci-env",
                List.of(new ResultInput(null, "suite::case1", "PASS", false, 1, 10L, null)),
                Scenario.REASON)), TrustCode.CI_SCOPE_FORBIDDEN);

        // Upload PASS on ms1 via CI token
        var ciRes = testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null, "ci-run-1", "linux-runner",
                List.of(new ResultInput(null, "suite::case1", "PASS", false, 1, 42L, null)),
                Scenario.REASON));
        assertThat(ciRes.pass()).isEqualTo(1);
        assertThat(ciRes.author()).isEqualTo("ci:" + issued.token().id());
        TestRunRepository.Run storedRun = s.bean(TestRunRepository.class).run(ciRes.runId()).orElseThrow();
        assertThat(storedRun.source()).isEqualTo(TestRunSource.CI);

        // Default test_ci_gate=N: CI run is recorded and visible, but does NOT satisfy TestStandings or TestGate!
        TestStandings standings = s.bean(TestStandings.class);
        assertThat(standings.of(s.projectId(), ms1).values().iterator().next().satisfied()).isFalse();
        TransitionService transitions = s.bean(TransitionService.class);
        Expect.failure(() -> transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                taskId, s.task(taskId).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null)), TransitionCode.TESTS_INCOMPLETE);

        // Flip test_ci_gate=Y -> CI PASS now satisfies TestStandings and TestGate!
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_ci_gate", List.of("Y"), null)), null, TestOwners.OWNER);
        assertThat(standings.of(s.projectId(), ms1).values().iterator().next().satisfied()).isTrue();
        var completed = transitions.transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                taskId, s.task(taskId).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null));
        assertThat(completed.to()).isEqualTo("COMPLETED");

        // Flip test_ci_gate back to N -> standings exclude CI run again immediately
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_ci_gate", List.of("N"), null)), null, TestOwners.OWNER);
        assertThat(standings.of(s.projectId(), ms1).values().iterator().next().satisfied()).isFalse();

        // Immediate revoke stops all further requests
        ciTokens.revoke(issued.token().id(), TestOwners.OWNER);
        assertThat(ciAuth.authenticateBearer(issued.rawToken())).isEmpty();
        Expect.failure(() -> testSync.resultsAsCi(caller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null, "ci-run-after-revoke", "linux-runner",
                List.of(new ResultInput(null, "suite::case1", "PASS", false, 1, 10L, null)),
                Scenario.REASON)), TrustCode.CI_CREDENTIAL_INVALID);
    }

    @Test
    @DisplayName("OIDC trust policy validation, RS256/ES256 verification, jti replay refusal, 60/min per-policy limit, and CI metadata recording")
    void oidcPolicyVerificationExchangeAndRateLimit(Scenario s) throws Exception {
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        attrs.set(s.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.ensureMilestone("oidc-v1");
        String ms1 = s.bean(MilestoneRepository.class).readiness(s.projectId(), true).stream()
                .filter(r -> "oidc-v1".equals(r.name())).findFirst().orElseThrow().id();

        OidcTrustService trustService = s.bean(OidcTrustService.class);
        String issuer = "https://oidc.example.test";
        String aud = "veridger:test-server";

        // Wildcard-only subject with no claim rules -> rejected
        Expect.failure(() -> trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(), "too broad",
                issuer, aud, "*", List.of(), false, false, null, null, OidcTrustState.ACTIVE), TestOwners.OWNER),
                ValidationCode.VALIDATION_FAILED);

        // allowSync without protected EXACT claim rule -> rejected (even with GLOB rule!)
        Expect.failure(() -> trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(), "sync no prot",
                issuer, aud, "job:build-*", List.of(new OidcClaimRule("branch", OidcClaimMatch.GLOB, "release/*", 0)),
                true, false, null, null, OidcTrustState.ACTIVE), TestOwners.OWNER),
                ValidationCode.VALIDATION_FAILED);

        // Valid policy with protected EXACT claim rule -> allows test_sync and maps ref/commit from generic claims
        OidcTrustPolicy policy = trustService.create(new OidcTrustService.SavePolicyCommand(s.projectId(),
                "release pipeline", issuer, aud, "job:release-*",
                List.of(new OidcClaimRule("branch", OidcClaimMatch.EXACT, "main", 1)),
                true, false, "branch", "sha", OidcTrustState.ACTIVE), TestOwners.OWNER);
        assertThat(policy.allowsSync()).isTrue();

        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair rsaPair = rsaGen.generateKeyPair();
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecPair = ecGen.generateKeyPair();

        OidcKeySource stubKeys = (iss, kid, allowPriv) -> List.of(
                new OidcKeySource.VerificationKey("rsa-1", "RS256", rsaPair.getPublic()),
                new OidcKeySource.VerificationKey("ec-1", "ES256", ecPair.getPublic()));
        Clock clock = s.bean(Clock.class);
        LedgerJson json = s.bean(LedgerJson.class);
        OidcJwtVerifier verifier = new OidcJwtVerifier(stubKeys, json, clock);
        CiOidcExchangeService exchange = new CiOidcExchangeService(trustService, s.bean(OidcTrustRepository.class),
                verifier, s.bean(OidcJtiRepository.class), s.bean(CiExchangeTokenRepository.class), clock);

        Instant now = clock.instant();
        // Reject alg=none
        String noneJwt = unsignedJwt(json, Map.of("alg", "none"), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "main", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-none"));
        Expect.failure(() -> exchange.exchange(s.projectId(), noneJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Reject lifetime > 1h
        String tooLongJwt = signJwt(json, "RS256", "rsa-1", rsaPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "main", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(3601).getEpochSecond(), "jti", "j-long"));
        Expect.failure(() -> exchange.exchange(s.projectId(), tooLongJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Reject expired > 5m skew
        String expiredJwt = signJwt(json, "RS256", "rsa-1", rsaPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "main", "iat", now.minusSeconds(1000).getEpochSecond(),
                "exp", now.minusSeconds(301).getEpochSecond(), "jti", "j-exp"));
        Expect.failure(() -> exchange.exchange(s.projectId(), expiredJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Reject wrong claim value
        String wrongClaimJwt = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-1", "branch", "feature", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-claim"));
        Expect.failure(() -> exchange.exchange(s.projectId(), wrongClaimJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Valid RS256 exchange -> vdc_ token, and replay of same jti is rejected!
        String rsJwt = signJwt(json, "RS256", "rsa-1", rsaPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-42", "branch", "main", "sha", "deadbeef1234",
                "iat", now.getEpochSecond(), "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-unique-1"));
        var exchangedRs = exchange.exchange(s.projectId(), rsJwt, 1800);
        assertThat(exchangedRs.accessToken()).startsWith("vdc_");
        assertThat(exchangedRs.expiresInSeconds()).isEqualTo(1800);
        assertThat(exchangedRs.scopes()).containsExactly("test_upload", "test_sync");
        Expect.failure(() -> exchange.exchange(s.projectId(), rsJwt, null), TrustCode.CI_OIDC_REJECTED);

        // Valid ES256 exchange -> syncs manifest and records CI metadata on test_run!
        String esJwt = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-99", "branch", "main", "sha", "cafebabe5678",
                "iat", now.getEpochSecond(), "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-unique-2"));
        var exchangedEs = exchange.exchange(s.projectId(), esJwt, null);
        CiCaller oidcCaller = s.bean(CiAuthService.class).authenticateBearer(exchangedEs.accessToken()).orElseThrow();
        assertThat(oidcCaller.authorId().value()).isEqualTo("ci-oidc:" + policy.id());
        assertThat(oidcCaller.allowSync()).isTrue();

        TestSyncService testSync = s.bean(TestSyncService.class);
        testSync.syncAsCi(oidcCaller, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), ms1, null,
                List.of(new CaseInput("oidc::case1", "junit", "oidc case", "OidcTest.java", null, false)),
                List.of(), "main", Scenario.REASON));
        var runRes = testSync.resultsAsCi(oidcCaller, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), ms1, null, "oidc-run-1", "ci-oidc",
                List.of(new ResultInput(null, "oidc::case1", "PASS", false, 1, 5L, null)),
                Scenario.REASON));
        TestRunRepository.Run run = s.bean(TestRunRepository.class).run(runRes.runId()).orElseThrow();
        assertThat(run.source()).isEqualTo(TestRunSource.CI);
        assertThat(run.ciSubject()).isEqualTo("job:release-99");
        assertThat(run.ciRef()).isEqualTo("main");
        assertThat(run.ciCommit()).isEqualTo("cafebabe5678");

        // Pausing the policy immediately invalidates issued vdc_ tokens
        trustService.setState(policy.id(), OidcTrustState.PAUSED, policy.version(), TestOwners.OWNER);
        assertThat(s.bean(CiAuthService.class).authenticateBearer(exchangedEs.accessToken())).isEmpty();

        // Re-activate and verify 60/min per-policy rate limit (no IP limit)
        OidcTrustPolicy reactivated = trustService.setState(policy.id(), OidcTrustState.ACTIVE,
                policy.version() + 1, TestOwners.OWNER);
        CiOidcExchangeService freshExchange = new CiOidcExchangeService(trustService, s.bean(OidcTrustRepository.class),
                verifier, s.bean(OidcJtiRepository.class), s.bean(CiExchangeTokenRepository.class), clock);
        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            String jwt = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                    "sub", "job:release-rl", "branch", "main", "iat", now.getEpochSecond(),
                    "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-rl-" + i));
            assertThat(freshExchange.exchange(s.projectId(), jwt, null).accessToken()).startsWith("vdc_");
        }
        String jwt61 = signJwt(json, "ES256", "ec-1", ecPair.getPrivate(), Map.of("iss", issuer, "aud", aud,
                "sub", "job:release-rl", "branch", "main", "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(300).getEpochSecond(), "jti", "j-rl-61"));
        Expect.failure(() -> freshExchange.exchange(s.projectId(), jwt61, null), TrustCode.CI_OIDC_RATE_LIMITED);
        assertThat(reactivated.state()).isEqualTo(OidcTrustState.ACTIVE);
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
