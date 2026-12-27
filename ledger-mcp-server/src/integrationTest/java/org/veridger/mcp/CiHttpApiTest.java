// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcKeySource;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.json.LedgerJson;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.Sha256;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.StubOidcKeys;
import org.veridger.mcp.support.TestCaseCalls;
import org.veridger.mcp.support.TransferHttp;
import org.veridger.mcp.support.TransferHttp.Chunk;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end HTTP verification of {@code /api/ci/**} endpoints: file staging, chunked transfer via
 * {@code /tests/ingest-chunk}, publish via {@code /api/ci/tests/results}, immediate mid-upload revocation enforcement,
 * cross-surface isolation rejecting CI credentials on {@code /mcp} and {@code /api/ci/tests/sync}, and the sync of an
 * OIDC credential that a protected trust policy allows to sync.
 */
@VeridgerKind("INT")
@McpServerTest
@RequiredArgsConstructor
class CiHttpApiTest {

    private static final String OIDC_ISSUER = "https://oidc.example.test";
    private static final String OIDC_AUDIENCE = "veridger:test-server";

    private final HttpClient http = HttpClient.newHttpClient();

    private final Environment environment;
    private final JsonMapper mapper;
    private final LedgerJson ledgerJson;
    private final ProjectAttributeService attrs;
    private final MilestoneService milestones;
    private final CiTokenService ciTokens;
    private final OidcTrustService trusts;
    private final CiOidcExchangeService exchanges;
    private final StubOidcKeys oidcKeys;
    private final Clock clock;

    private URI url(String path) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + path);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9652")
    @Test
    @DisplayName("CI upload token stages file, uploads chunks via /tests/ingest-chunk, publishes via /api/ci/tests/results, fails mid-upload when revoked, and is rejected on /mcp and /api/ci/tests/sync")
    void ciTokenChunkUploadMidRevokeAndIsolation(McpSession session, Scenario scenario, RawHttp rawHttp,
            TransferHttp transfer) throws Exception {
        attrs.set(scenario.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)),
                null, TestOwners.OWNER);
        milestones.add(scenario.projectId(), "ci-http-m1", null);
        String msId = milestones.list(scenario.projectId(), true).stream()
                .filter(m -> "ci-http-m1".equals(m.name())).findFirst().orElseThrow().id();
        String caseId = TestCaseCalls.create(session, scenario.projectId(), "UNIT", "CI HTTP case", "milestone_ids",
                List.of(msId));

        // 1. Issue CI upload token
        CiTokenService.IssuedToken issued = ciTokens.issue(
                new CiTokenService.IssueCommand(scenario.projectId(), msId, "http-runner", 14), TestOwners.OWNER);
        String bearer = "Bearer " + issued.rawToken();

        // 2. Rejected on /mcp
        assertThat(rawHttp.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                Header.bearer(issued.rawToken())).status()).isEqualTo(401);

        // 3. Rejected on /api/ci/tests/sync (upload token only grants test_upload)
        HttpResponse<String> syncRefused = postJson("/api/ci/tests/sync", bearer, Map.of(
                "operation_key", "ci-http-op-1",
                "project_id", scenario.projectId(),
                "milestone_id", msId,
                "suite", "backend",
                "tests", List.of(TestCaseCalls.test("ci.http()", "UNIT", caseId))));
        assertThat(syncRefused.statusCode()).isEqualTo(403);
        assertThat(syncRefused.body()).contains("CI_SCOPE_FORBIDDEN");

        // 4. Stage JUnit XML results file via /api/ci/tests/ingest
        byte[] junitXml = junitXml(caseId);
        String sha256 = Sha256.ofBytes(junitXml).hex();
        HttpResponse<String> staged = postJson("/api/ci/tests/ingest", bearer, Map.of(
                "operation_key", "ci-http-op-2",
                "project_id", scenario.projectId(),
                "milestone_id", msId,
                "run_key", "ci-http-run-1",
                "environment", "ci-linux",
                "format", "JUNIT_XML",
                "size", junitXml.length,
                "sha256", sha256));
        assertThat(staged.statusCode()).isEqualTo(200);
        JsonNode stageJson = mapper.readTree(staged.body());
        String ingestId = stageJson.get("ingest_id").asString();
        String ticket = stageJson.get("upload_ticket").asString();
        assertThat(ingestId).isNotBlank();
        assertThat(ticket).isNotBlank();

        // 5. Upload chunk via /tests/ingest-chunk using signed ticket
        HttpResponse<String> chunkResp = transfer.post(ticket, Chunk.ofTestFile(ingestId, 0, junitXml));
        assertThat(chunkResp.statusCode()).isEqualTo(200);

        // 6. Publish via /api/ci/tests/results
        HttpResponse<String> published = postJson("/api/ci/tests/results", bearer, Map.of(
                "operation_key", "ci-http-op-3",
                "project_id", scenario.projectId(),
                "milestone_id", msId,
                "ingest_id", ingestId));
        assertThat(published.statusCode()).isEqualTo(200);
        JsonNode pubJson = mapper.readTree(published.body());
        assertThat(pubJson.get("pass").asInt()).isEqualTo(1);
        assertThat(pubJson.get("state").asString()).isEqualTo("PUBLISHED");
        assertThat(pubJson.get("author").asString()).isEqualTo("ci:" + issued.token().id());

        // 7. Mid-upload revocation: stage a second file, revoke token BEFORE uploading chunk -> chunk AND publish fail!
        HttpResponse<String> staged2 = postJson("/api/ci/tests/ingest", bearer, Map.of(
                "operation_key", "ci-http-op-4",
                "project_id", scenario.projectId(),
                "milestone_id", msId,
                "run_key", "ci-http-run-revoked",
                "format", "JUNIT_XML",
                "size", junitXml.length,
                "sha256", sha256));
        assertThat(staged2.statusCode()).isEqualTo(200);
        JsonNode stage2Json = mapper.readTree(staged2.body());
        String ingestId2 = stage2Json.get("ingest_id").asString();
        String ticket2 = stage2Json.get("upload_ticket").asString();

        ciTokens.revoke(issued.token().id(), TestOwners.OWNER);

        HttpResponse<String> chunkAfterRevoke = transfer.post(ticket2, Chunk.ofTestFile(ingestId2, 0, junitXml));
        assertThat(chunkAfterRevoke.statusCode()).isEqualTo(401);
        assertThat(chunkAfterRevoke.body()).contains("CI_CREDENTIAL_INVALID");

        HttpResponse<String> publishAfterRevoke = postJson("/api/ci/tests/results", bearer, Map.of(
                "operation_key", "ci-http-op-5",
                "project_id", scenario.projectId(),
                "milestone_id", msId,
                "ingest_id", ingestId2));
        assertThat(publishAfterRevoke.statusCode()).isEqualTo(401);
        assertThat(publishAfterRevoke.body()).contains("CI_CREDENTIAL_INVALID");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9653")
    @Test
    @DisplayName("CI HTTP endpoints return 400 VALIDATION_FAILED on null elements in results, their parts and tests, and on unknown ingest kind")
    void ciEndpointsRejectNullArrayElementsAndUnknownIngestKind(McpSession session, Scenario scenario,
            TransferHttp transfer) throws Exception {
        attrs.set(scenario.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)),
                null, TestOwners.OWNER);
        milestones.add(scenario.projectId(), "ci-http-val-m1", null);
        String msId = milestones.list(scenario.projectId(), true).stream()
                .filter(m -> "ci-http-val-m1".equals(m.name())).findFirst().orElseThrow().id();
        String caseId = TestCaseCalls.create(session, scenario.projectId(), "UNIT", "CI validation case", "milestone_ids",
                List.of(msId));

        CiTokenService.IssuedToken issued = ciTokens.issue(
                new CiTokenService.IssueCommand(scenario.projectId(), msId, "val-runner", 14), TestOwners.OWNER);
        String bearer = "Bearer " + issued.rawToken();
        String projectId = scenario.projectId();

        // Null array elements -> HTTP 400 VALIDATION_FAILED (never 500 NPE)
        HttpResponse<String> nullResult = postRawJson("/api/ci/tests/results", bearer,
                "{\"operation_key\":\"" + UUID.randomUUID() + "\",\"project_id\":\"" + projectId + "\",\"milestone_id\":\"" + msId + "\",\"results\":[null]}");
        assertThat(nullResult.statusCode()).isEqualTo(400);
        assertThat(nullResult.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(nullResult.body()).contains("VALIDATION_FAILED", "results[0]");

        HttpResponse<String> nullTest = postRawJson("/api/ci/tests/sync", bearer,
                "{\"operation_key\":\"" + UUID.randomUUID() + "\",\"project_id\":\"" + projectId + "\",\"milestone_id\":\"" + msId + "\",\"suite\":\"backend\",\"tests\":[null]}");
        assertThat(nullTest.statusCode()).isEqualTo(400);
        assertThat(nullTest.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(nullTest.body()).contains("VALIDATION_FAILED", "tests[0]");

        HttpResponse<String> nullPart = postRawJson("/api/ci/tests/results", bearer,
                "{\"operation_key\":\"" + UUID.randomUUID() + "\",\"project_id\":\"" + projectId + "\",\"milestone_id\":\"" + msId
                        + "\",\"results\":[{\"case_id\":\"" + caseId + "\",\"outcome\":\"PASS\",\"parts\":[null]}]}");
        assertThat(nullPart.statusCode()).isEqualTo(400);
        assertThat(nullPart.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(nullPart.body()).contains("VALIDATION_FAILED", "results[0].parts[0]");

        // Unknown / typo ingest kinds -> HTTP 400 VALIDATION_FAILED (no silent fallback to results)
        byte[] junitXml = junitXml(caseId);
        String sha256 = Sha256.ofBytes(junitXml).hex();
        for (String badKind : List.of("bogus_kind", "manfiest")) {
            HttpResponse<String> badIngest = postJson("/api/ci/tests/ingest", bearer, Map.of(
                "operation_key", "ci-http-op-6",
                    "project_id", projectId,
                    "milestone_id", msId,
                    "kind", badKind,
                    "run_key", "ci-bad-kind-" + badKind,
                    "format", "JUNIT_XML",
                    "size", junitXml.length,
                    "sha256", sha256));
            assertThat(badIngest.statusCode()).as("kind=%s", badKind).isEqualTo(400);
            assertThat(badIngest.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(badIngest.body()).as("kind=%s", badKind).contains("VALIDATION_FAILED", badKind);
        }

        // Explicit kind="results" and blank kind="   " both stage results ingests (publish first to free the per-project staging slot)
        HttpResponse<String> explicitResults = postJson("/api/ci/tests/ingest", bearer, Map.of(
                "operation_key", "ci-http-op-7",
                "project_id", projectId,
                "milestone_id", msId,
                "kind", "results",
                "run_key", "ci-good-kind-results-" + UUID.randomUUID(),
                "format", "JUNIT_XML",
                "size", junitXml.length,
                "sha256", sha256));
        assertThat(explicitResults.statusCode()).isEqualTo(200);
        JsonNode explicitJson = mapper.readTree(explicitResults.body());
        String explicitIngestId = explicitJson.get("ingest_id").asString();
        assertThat(transfer.post(explicitJson.get("upload_ticket").asString(),
                Chunk.ofTestFile(explicitIngestId, 0, junitXml)).statusCode()).isEqualTo(200);
        assertThat(postJson("/api/ci/tests/results", bearer, Map.of(
                "operation_key", "ci-http-op-8",
                "project_id", projectId,
                "milestone_id", msId,
                "ingest_id", explicitIngestId)).statusCode()).isEqualTo(200);

        HttpResponse<String> blankKind = postJson("/api/ci/tests/ingest", bearer, Map.of(
                "operation_key", "ci-http-op-9",
                "project_id", projectId,
                "milestone_id", msId,
                "kind", "   ",
                "run_key", "ci-good-kind-blank-" + UUID.randomUUID(),
                "format", "JUNIT_XML",
                "size", junitXml.length,
                "sha256", sha256));
        assertThat(blankKind.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(blankKind.body()).get("ingest_id").asString()).isNotBlank()
                .isNotEqualTo(explicitIngestId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9654")
    @Test
    @DisplayName("CI ingest refuses a request without operation_key with 400 VALIDATION_FAILED, and a retry with the same key "
            + "replays the staged file instead of staging a second one")
    void ciIngestNeedsTheCallersKeyAndARetryReplays(McpSession session, Scenario scenario) throws Exception {
        attrs.set(scenario.projectId(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)),
                null, TestOwners.OWNER);
        milestones.add(scenario.projectId(), "ci-http-key-m1", null);
        String msId = milestones.list(scenario.projectId(), true).stream()
                .filter(m -> "ci-http-key-m1".equals(m.name())).findFirst().orElseThrow().id();
        String caseId = TestCaseCalls.create(session, scenario.projectId(), "UNIT", "CI key case", "milestone_ids",
                List.of(msId));
        String bearer = "Bearer " + ciTokens.issue(
                new CiTokenService.IssueCommand(scenario.projectId(), msId, "key-runner", 14), TestOwners.OWNER).rawToken();
        byte[] junitXml = junitXml(caseId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id", scenario.projectId());
        body.put("milestone_id", msId);
        body.put("format", "JUNIT_XML");
        body.put("size", junitXml.length);
        body.put("sha256", Sha256.ofBytes(junitXml).hex());

        HttpResponse<String> keyless = postJson("/api/ci/tests/ingest", bearer, body);
        assertThat(keyless.statusCode()).isEqualTo(400);
        assertThat(keyless.headers().allValues("Set-Cookie")).as("a request of the CI starts no session").isEmpty();
        assertThat(keyless.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(mapper.readTree(keyless.body()).get("code").asString()).isEqualTo("VALIDATION_FAILED");
        assertThat(keyless.body()).contains("operation_key");

        body.put("operation_key", "ci-run-" + UUID.randomUUID());
        HttpResponse<String> first = postJson("/api/ci/tests/ingest", bearer, body);
        HttpResponse<String> retry = postJson("/api/ci/tests/ingest", bearer, body);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(retry.body()).get("ingest_id").asString())
                .isEqualTo(mapper.readTree(first.body()).get("ingest_id").asString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9655")
    @Test
    @DisplayName("an OIDC credential allowed to sync posts to /api/ci/tests/sync: every field of a test is stored as sent, "
            + "the cases link to the union of milestone_id, milestone, milestone_ids and milestones, a disabled test counts "
            + "its disabled links, and /api/ci/tests/ingest stages a manifest for the same kind of union")
    void anOidcSyncStoresEveryFieldAndLinksEveryMilestone(McpSession session, Scenario scenario) throws Exception {
        String project = scenario.projectId();
        attrs.set(project, List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        Map<String, String> ids = new LinkedHashMap<>();
        for (String name : List.of("ci-sync-a", "ci-sync-b", "ci-sync-c", "ci-sync-d")) {
            milestones.add(project, name, null);
            ids.put(name, milestones.list(project, true).stream().filter(m -> name.equals(m.name())).findFirst()
                    .orElseThrow().id());
        }
        String bearer = "Bearer " + oidcSyncToken(project);
        String caseId = TestCaseCalls.create(session, project, "SEC", "CI title");
        String offId = TestCaseCalls.create(session, project, "UNIT", "CI off title");

        Map<String, Object> full = TestCaseCalls.test("ci.sync.full()", "SEC", caseId);
        full.put("framework", "ci-fw");
        full.put("path", "src/CiSyncTest.java");
        full.put("disabled", false);
        Map<String, Object> off = TestCaseCalls.test("ci.sync.off()", "UNIT", offId);
        off.put("disabled", true);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operation_key", "ci-sync-" + UUID.randomUUID());
        body.put("project_id", project);
        body.put("milestone_id", ids.get("ci-sync-a"));
        body.put("milestone", "ci-sync-b");
        body.put("milestone_ids", List.of(ids.get("ci-sync-c")));
        body.put("milestones", List.of("ci-sync-d"));
        body.put("source_ref", "refs/heads/main");
        body.put("suite", "backend");
        body.put("tests", List.of(full, off, TestCaseCalls.test("ci.sync.listed()", "UNIT")));

        HttpResponse<String> synced = postJson("/api/ci/tests/sync", bearer, body);

        assertThat(synced.statusCode()).as(synced.body()).isEqualTo(200);
        assertThat(synced.headers().firstValue("Cache-Control")).contains("no-store");
        JsonNode answer = mapper.readTree(synced.body());
        assertThat(answer.get("project_id").asString()).isEqualTo(project);
        assertThat(answer.get("milestone_ids").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrderElementsOf(ids.values());
        assertThat(answer.get("suite").asString()).isEqualTo("backend");
        assertThat(answer.get("tests").asInt()).isEqualTo(3);
        assertThat(answer.get("linked_cases").asInt()).isEqualTo(2);
        assertThat(answer.get("unnumbered").asInt()).isEqualTo(1);
        assertThat(answer.get("unnumbered_tests").path(0).path("name").asString()).isEqualTo("ci.sync.listed()");
        assertThat(answer.get("unnumbered_tests").path(0).path("kind").asString()).isEqualTo("UNIT");
        assertThat(answer.get("unlinked_cases").asInt()).isZero();
        assertThat(answer.get("cases_without_test").isEmpty()).isTrue();
        assertThat(answer.get("milestone_linked").asInt()).as("two cases in each of four milestones").isEqualTo(8);
        assertThat(answer.get("milestone_disabled").asInt()).as("the four links of the disabled test").isEqualTo(4);
        assertThat(answer.get("author").asString()).startsWith("ci-oidc:");

        TestOutputs.Case stored = TestCaseCalls.read(session, project, caseId);
        assertThat(stored.title()).as("a sync leaves the case as its author wrote it").isEqualTo("CI title");
        assertThat(stored.version()).isZero();
        assertThat(stored.test()).isEqualTo(new TestOutputs.Test("ci.sync.full()", "backend", "ci-fw",
                "src/CiSyncTest.java", false));
        assertThat(stored.milestoneIds()).containsExactlyInAnyOrderElementsOf(ids.values());

        // a manifest file is staged for the union of the milestone keys as well
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("operation_key", "ci-manifest-" + UUID.randomUUID());
        manifest.put("project_id", project);
        manifest.put("kind", "manifest");
        manifest.put("milestone_id", ids.get("ci-sync-a"));
        manifest.put("milestone_ids", List.of(ids.get("ci-sync-c")));
        manifest.put("milestones", List.of("ci-sync-d"));
        manifest.put("size", 64);
        manifest.put("sha256", "b".repeat(64));
        HttpResponse<String> staged = postJson("/api/ci/tests/ingest", bearer, manifest);
        assertThat(staged.statusCode()).as(staged.body()).isEqualTo(200);
        JsonNode stagedJson = mapper.readTree(staged.body());
        assertThat(stagedJson.get("ingest_id").asString()).isNotBlank();
        assertThat(stagedJson.get("milestone_ids").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrder(ids.get("ci-sync-a"), ids.get("ci-sync-c"), ids.get("ci-sync-d"));
    }

    /** A credential of an OIDC trust policy of the project that allows test_sync (a protected exact claim rule). */
    private String oidcSyncToken(String project) throws Exception {
        trusts.create(new OidcTrustService.SavePolicyCommand(project, "ci sync", OIDC_ISSUER, OIDC_AUDIENCE,
                "job:release-*", List.of(new OidcClaimRule("branch", OidcClaimMatch.EXACT, "main", 1)), true, false,
                "branch", "sha", OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        oidcKeys.put(OIDC_ISSUER, (_, _, _) -> List.of(
                new OidcKeySource.VerificationKey("rsa-1", "RS256", pair.getPublic())));
        Instant now = clock.instant();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", OIDC_ISSUER);
        claims.put("aud", OIDC_AUDIENCE);
        claims.put("sub", "job:release-1");
        claims.put("branch", "main");
        claims.put("sha", "deadbeef");
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", now.plusSeconds(300).getEpochSecond());
        claims.put("jti", "ci-http-" + UUID.randomUUID());
        String header = b64Url(ledgerJson.write(Map.of("alg", "RS256", "kid", "rsa-1", "typ", "JWT")).text()
                .getBytes(StandardCharsets.UTF_8));
        String payload = b64Url(ledgerJson.write(claims).text().getBytes(StandardCharsets.UTF_8));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(pair.getPrivate());
        signature.update((header + "." + payload).getBytes(StandardCharsets.US_ASCII));
        String jwt = header + "." + payload + "." + b64Url(signature.sign());
        CiOidcExchangeService.ExchangeResult exchanged = exchanges.exchange(project, jwt, null);
        assertThat(exchanged.scopes()).contains("test_sync");
        return exchanged.accessToken();
    }

    private static String b64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private HttpResponse<String> postJson(String path, String authorization, Map<String, Object> body)
            throws Exception {
        return postRawJson(path, authorization, ledgerJson.write(body).text());
    }

    private HttpResponse<String> postRawJson(String path, String authorization, String payload) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(url(path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9656")
    @Test
    @DisplayName("a CI run sends the manifest v3 of its suite and then a results file v3: each case gets its test, and in a project "
            + "that counts the results of CI (test_ci_gate) one goes from NOT_RUN to met and the one with a failing part to FAIL; "
            + "without that attribute both stay NOT_RUN; a manifest with an unknown number is refused and links no test")
    void aManifestAndAResultsFileMoveTheStandingOfACase(McpSession session, Scenario scenario, TransferHttp transfer)
            throws Exception {
        String project = scenario.projectId();
        TestCaseCalls.enable(scenario);
        String msId = TestCaseCalls.milestone(scenario, "ci-run-m1");
        String passing = TestCaseCalls.create(session, project, "UNIT", "passing case");
        String failing = TestCaseCalls.create(session, project, "UNIT", "failing case");
        String bearer = "Bearer " + oidcSyncToken(project);
        String header = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"ci\",\"suite\":\"backend\",\"variant\":\"linux\"}\n";

        String manifestTests = "{\"format_version\":3,\"kind\":\"test\",\"name\":\"demo.A.passes()\",\"case_kind\":\"UNIT\",\"case_ids\":[\""
                + passing + "\"]}\n{\"format_version\":3,\"kind\":\"test\",\"name\":\"demo.A.fails()\",\"case_kind\":\"UNIT\",\"case_ids\":[\"";
        HttpResponse<String> unknown = sendAndApply(transfer, bearer, project, msId, "manifest", "MANIFEST_NDJSON",
                "/api/ci/tests/sync", header + manifestTests + scenario.code() + "-TC-UNIT-9999\"]}\n");
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(mapper.readTree(unknown.body()).path("code").asString()).isEqualTo("VALIDATION_FAILED");
        assertThat(unknown.body()).as("the number that the project does not have").contains(scenario.code() + "-TC-UNIT-9999");
        assertThat(TestCaseCalls.read(session, project, passing).test()).isNull();

        HttpResponse<String> synced = sendAndApply(transfer, bearer, project, msId, "manifest", "MANIFEST_NDJSON",
                "/api/ci/tests/sync", header + manifestTests + failing + "\"]}\n");
        assertThat(synced.statusCode()).as(synced.body()).isEqualTo(200);
        assertThat(mapper.readTree(synced.body()).path("linked_cases").asInt()).isEqualTo(2);
        assertThat(Objects.requireNonNull(TestCaseCalls.read(session, project, passing).test()).name())
                .isEqualTo("demo.A.passes()");
        assertThat(gaps(session, project, msId)).containsOnly(Map.entry(passing, "NOT_RUN"), Map.entry(failing, "NOT_RUN"));

        HttpResponse<String> published = sendAndApply(transfer, bearer, project, msId, "results", "TEST_NDJSON",
                "/api/ci/tests/results", header + "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + passing
                        + "\",\"outcome\":\"PASS\"}\n{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + failing
                        + "\",\"outcome\":\"FAIL\",\"part_count\":2,\"parts\":[{\"name\":\"[1] a\",\"outcome\":\"PASS\"},"
                        + "{\"name\":\"[2] b\",\"outcome\":\"FAIL\",\"message\":\"expected b\"}]}\n");
        assertThat(published.statusCode()).as(published.body()).isEqualTo(200);
        assertThat(gaps(session, project, msId)).as("results of CI do not count unless the project says so")
                .containsOnly(Map.entry(passing, "NOT_RUN"), Map.entry(failing, "NOT_RUN"));
        TestCaseCalls.attribute(scenario, "test_ci_gate", true);
        assertThat(gaps(session, project, msId)).containsOnly(Map.entry(failing, "FAIL"));
        assertThat(session.ok("ledger_tests", Map.of("project", project, "unmet_only", true, "id",
                mapper.readTree(published.body()).path("run_id").asString()), TestOutputs.Tests.class).results())
                .singleElement().satisfies(result -> assertThat(result.unmetParts()).containsExactly(
                        new TestOutputs.Part("linux", "[2] b", "FAIL", false, null, "expected b")));
    }

    /** Stages the file, sends its bytes with the ticket and applies it at {@code path}; the answer to the last call. */
    private HttpResponse<String> sendAndApply(TransferHttp transfer, String bearer, String project, String milestoneId,
            String kind, String format, String path, String text) throws Exception {
        byte[] file = text.getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> staged = postJson("/api/ci/tests/ingest", bearer, Map.of("operation_key", Calls.freshKey(),
                "project_id", project, "milestone_id", milestoneId, "kind", kind, "format", format, "size", file.length,
                "sha256", Sha256.ofBytes(file).hex()));
        assertThat(staged.statusCode()).as(staged.body()).isEqualTo(200);
        JsonNode answer = mapper.readTree(staged.body());
        String ingestId = answer.get("ingest_id").asString();
        assertThat(transfer.post(answer.get("upload_ticket").asString(), Chunk.ofTestFile(ingestId, 0, file)).statusCode())
                .isEqualTo(200);
        return postJson(path, bearer, Map.of("operation_key", Calls.freshKey(), "project_id", project, "milestone_id",
                milestoneId, "ingest_id", ingestId));
    }

    /** The unmet cases of the milestone, each with where it stands. */
    private static Map<String, String> gaps(McpSession session, String project, String milestoneId) {
        Map<String, String> standings = new LinkedHashMap<>();
        Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "view", "gaps", "milestone_id",
                milestoneId), TestOutputs.Tests.class).gaps()).forEach(gap -> standings.put(gap.caseId(), gap.standing()));
        return standings;
    }

    /** A JUnit XML file with the passing test of one case, whose number stands in the property that the server reads. */
    private static byte[] junitXml(String caseId) {
        return ("<testsuite name=\"ci\"><testcase classname=\"ci\" name=\"http\"><properties><property name=\"veridger.case_id\""
                + " value=\"" + caseId + "\"/></properties></testcase></testsuite>").getBytes(StandardCharsets.UTF_8);
    }
}
