// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.testformat.IngestProblem;
import org.veridger.testing.TestOwners;

/** The steps that write a file of a pipeline, each at the moment at which the trust policy of the pipeline is paused. */
@VeridgerKind("INT")
@AttachmentContext
class CiIngestRevocationTest {

    private static final String MILESTONE = "ci-files";
    private static final String CASE = "acme::one";

    private static OidcTrustPolicy policy(Scenario s) {
        return s.bean(OidcTrustService.class).create(new OidcTrustService.SavePolicyCommand(s.projectId(), "pipeline",
                "https://oidc-files.example.test", "veridger:files", "job:build-*",
                List.of(new OidcClaimRule("branch", OidcClaimMatch.EXACT, "main", 1)), true, false, null, null,
                OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });
    }

    /** The caller of a live exchange token of {@code policy} that may also sync. */
    private static CiCaller exchanged(Scenario s, OidcTrustPolicy policy) {
        Instant now = s.bean(Clock.class).instant();
        String id = "cx_" + Scenario.uuid();
        CiExchangeToken token = new CiExchangeToken(id, policy.id(), s.projectId(), Sha256.ofText(id).hex(),
                CiExchangeToken.UPLOAD_AND_SYNC, "job:build-1", null, null, now, now.plusSeconds(900), null);
        s.ctx().txVoid(() -> s.bean(CiExchangeTokenRepository.class).insert(token));
        return new CiCaller(token.authorId(), id, s.projectId(), null, true, "job:build-1", null, null, true);
    }

    /** {@code write} starts while the pause of the policy is done and not committed yet; afterward the policy is active again. */
    private static void refusedBehindThePause(Scenario s, OidcTrustPolicy policy, String what, ThrowingCallable write)
            throws Exception {
        OidcTrustService policies = s.bean(OidcTrustService.class);
        long version = policies.findById(policy.id()).orElseThrow().version();
        HeldTransaction<OidcTrustPolicy> pause = HeldTransaction.start(s.ctx(),
                () -> policies.setState(policy.id(), OidcTrustState.PAUSED, version, TestOwners.OWNER, () -> { }));
        assertThat(pause.commitAgainst(write)).as(what).contains(TrustCode.CI_CREDENTIAL_INVALID);
        policies.setState(policy.id(), OidcTrustState.ACTIVE, version + 1, TestOwners.OWNER, () -> { });
    }

    private static UploadInput upload(byte[] bytes, String format) {
        return new UploadInput((long) bytes.length, Sha256.ofBytes(bytes).hex(), format);
    }

    private static long count(Scenario s, String sql, String id) {
        return s.ctx().jdbc().sql(sql).param(id).query(Long.class).single();
    }

    private static String state(Scenario s, String table, String id) {
        return s.ctx().jdbc().sql("SELECT state FROM " + table + " WHERE id = ?").param(id).query(String.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10258")
    @Test
    @DisplayName("a file of a pipeline takes no chunk, no shard, no seal and no failure once the pause of the trust policy is done")
    void noStepOfAFileWritesBehindThePauseOfThePolicy(Scenario s) throws Exception {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, CASE);
        String milestoneId = s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id();
        OidcTrustPolicy policy = policy(s);
        // a pause ends the exchange tokens of the policy, so what follows one is done with a token of its own
        Supplier<CiCaller> pipeline = () -> exchanged(s, policy);
        AuthorId author = pipeline.get().authorId();
        TestIngestSteps steps = s.bean(TestIngestSteps.class);
        TestIngestFlow flow = s.bean(TestIngestFlow.class);

        byte[] results = ("{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-runner\",\"suite\":\"backend\"}\n"
                + "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + TestRuns.caseId(s, CASE)
                + "\",\"outcome\":\"PASS\"}\n").getBytes(StandardCharsets.UTF_8);
        String sha = Sha256.ofBytes(results).hex();
        var begun = s.bean(TestSyncService.class).resultsAsCi(pipeline.get(), new TestResultsCommand(Scenario.uuid(), s.projectId(),
                milestoneId, null, null, "linux", null, upload(results, "TEST_NDJSON"), null, Scenario.REASON));
        String file = Objects.requireNonNull(begun.upload()).ingestId();

        String credential = pipeline.get().credentialId();
        refusedBehindThePause(s, policy, "a chunk", () -> flow.receive(author, file, 0, results, sha, credential));
        assertThat(count(s, "SELECT COUNT(*) FROM test_ingest_file WHERE ingest_id = ?", file)).isZero();
        flow.receive(author, file, 0, results, sha, pipeline.get().credentialId());

        Supplier<TestIngestSteps.Start> started = () -> steps.startAsCi(pipeline.get(), ProjectId.of(s.projectId()), file);
        List<TestRunRepository.CaseResult> rows = List.of(new TestRunRepository.CaseResult(TestRuns.caseId(s, CASE),
                TestCaseResult.single(null, TestOutcome.PASS, false, 1, null, null)));
        TestRunRepository.Shard shard = new TestRunRepository.Shard(1, TestResultRows.shardDigest(rows), rows.size());
        TestIngestSteps.Start sharding = started.get();
        refusedBehindThePause(s, policy, "a shard", () -> steps.writeShard(sharding, shard, rows));
        assertThat(count(s, "SELECT COUNT(*) FROM test_result WHERE run_id = ?", begun.runId())).isZero();
        steps.writeShard(started.get(), shard, rows);
        TestIngestSteps.Start sealing = started.get();
        refusedBehindThePause(s, policy, "the seal", () -> steps.seal(sealing, 1, null));
        TestIngestSteps.Start failing = started.get();
        refusedBehindThePause(s, policy, "a failed file", () -> steps.fail(failing, IngestProblem.NO_RESULTS, 1));
        TestIngestSteps.Start leaving = started.get();
        refusedBehindThePause(s, policy, "a run given up", () -> steps.giveUp(leaving));
        assertThat(state(s, "test_run", begun.runId())).isEqualTo("OPEN");
        assertThat(state(s, "test_ingest", file)).isEqualTo("STAGED");
        // a project stages one file at a time
        steps.giveUp(started.get());

        byte[] manifest = "{}\n".getBytes(StandardCharsets.UTF_8);
        String manifestFile = Objects.requireNonNull(s.bean(TestSyncService.class).syncAsCi(pipeline.get(),
                new TestSyncCommand(Scenario.uuid(), s.projectId(), milestoneId, null, null, null, null, null,
                        upload(manifest, "MANIFEST_NDJSON"), null, "main", Scenario.REASON)).upload()).ingestId();
        flow.receive(author, manifestFile, 0, manifest, Sha256.ofBytes(manifest).hex(), pipeline.get().credentialId());
        TestIngestSteps.ManifestStart manifestStart = steps.startManifestAsCi(pipeline.get(), ProjectId.of(s.projectId()),
                manifestFile);
        refusedBehindThePause(s, policy, "a failed manifest",
                () -> steps.failManifest(manifestStart, IngestProblem.UNKNOWN_SYNTAX, 1));
        assertThat(state(s, "test_ingest", manifestFile)).isEqualTo("STAGED");
    }
}
