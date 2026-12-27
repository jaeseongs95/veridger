// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.TestIngestSteps.ChunkRecorded;
import org.veridger.application.write.TestIngestSteps.ManifestStart;
import org.veridger.application.write.TestIngestSteps.Start;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunCoverageRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.TestRecord;

@VeridgerKind("UNIT")
class TestIngestPipelineBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");
    private static final AuthorId CI_AUTHOR = AuthorId.of("ci-oidc:run-1");
    private static final CiCaller CI_CALLER = new CiCaller(CI_AUTHOR, "cred-1", "P1", "M1", true, "sub", "ref", "sha", true);
    private static final String HEADER = "{\"format_version\":3,\"kind\":\"header\",\"suite\":\"backend\",\"tool\":\"t\"}\n";
    private static final String TEST_LINE = "{\"format_version\":3,\"kind\":\"test\",\"case_kind\":\"UNIT\",\"name\":\"a.b\","
            + "\"case_ids\":[\"ACME-TC-UNIT-0001\"]}\n";

    private static TestIngestRepository.Ingest ingest(String id, @Nullable String runId, TestIngestFormat fmt,
            TestIngestState state, long size, String sha, String createdBy, Instant purgeAfter) {
        return new TestIngestRepository.Ingest(id, "P1", "M1", runId, sha, size, fmt, "2", state, null, null,
                createdBy, NOW, purgeAfter);
    }

    private static TestRunRepository.Run run(TestRunState state) {
        return new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk", "sha", "env",
                TestRunSource.LOCAL, null, null, null, 1, state, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
    }

    private static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String id) {
        assertThatThrownBy(call).isInstanceOfSatisfying(LookupException.class, e -> {
            assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
            assertThat(e.args()).containsExactly("test_ingest", id);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7735")
    @Test
    void testIngestStepsTransferGuardsAndDuplicateChunks() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs,
                mock(TestRunCoverageRepository.class), new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);

        String sha = Sha256.ofText("chunk").hex();
        TestIngestRepository.Ingest staged = ingest("ing-1", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestIngestRepository.Ingest parsed = ingest("ing-parsed", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.PARSED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestRunRepository.Run openRun = run(TestRunState.OPEN);
        TestRunRepository.Run sealedRun = run(TestRunState.SEALED);

        // 2-arg progress (non-STAGED reports byteSize), 5-arg plan, 6-arg record.
        when(ingests.find("ing-parsed")).thenReturn(Optional.of(parsed));
        when(ingests.received("ing-parsed")).thenReturn(new TestIngestRepository.Received(0, 0, null));
        assertThat(steps.progress(AUTHOR, "ing-parsed").received()).isEqualTo(100L);

        when(ingests.find("ing-1")).thenReturn(Optional.of(staged));
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(openRun));
        when(ingests.received("ing-1")).thenReturn(new TestIngestRepository.Received(10, 1, sha));
        // Sequence == chunks - 1 with same sha -> idempotent resend (kept=false in record).
        assertThat(steps.plan(AUTHOR, "ing-1", 0, 10, Sha256.of(sha)).chunks()).isEqualTo(1);
        ChunkRecorded dupResend = steps.record(AUTHOR, "ing-1", 0, 10, Sha256.of(sha),
                new TestIngestStore.Stored("0".repeat(32), "k1"));
        assertThat(dupResend.kept()).isFalse();

        // Sequence == chunks - 1 with DIFFERENT sha -> ARTIFACT_CHUNK_CONFLICT.
        String otherSha = Sha256.ofText("other").hex();
        assertThatThrownBy(() -> steps.plan(AUTHOR, "ing-1", 0, 10, Sha256.of(otherSha)))
                .satisfies(failedWith(ConflictCode.ARTIFACT_CHUNK_CONFLICT, "1"));

        // insertChunk race returns false -> ARTIFACT_CHUNK_CONFLICT.
        when(ingests.insertChunk(eq("ing-1"), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> steps.record(AUTHOR, "ing-1", 1, 10, Sha256.of(otherSha),
                new TestIngestStore.Stored("0".repeat(32), "k1")))
                .satisfies(failedWith(ConflictCode.ARTIFACT_CHUNK_CONFLICT, "2"));

        // writable rejects non-OPEN run.
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));
        assertThatThrownBy(() -> steps.plan(AUTHOR, "ing-1", 1, 10, Sha256.of(otherSha)))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_STATE, "SEALED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7736")
    @Test
    void testIngestStepsStartAndManifestGuards() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs,
                mock(TestRunCoverageRepository.class), new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);

        String sha = Sha256.ofText("chunk").hex();
        TestIngestRepository.Ingest staged = ingest("ing-1", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestRunRepository.Run sealedRun = run(TestRunState.SEALED);
        TestRunRepository.Run abandonedRun = run(TestRunState.ABANDONED);
        when(ingests.find("ing-1")).thenReturn(Optional.of(staged));
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));

        // loadStart: SEALED + STAGED -> read=true; ABANDONED + STAGED -> TEST_INGEST_STATE; wrong project -> NOT_FOUND.
        when(gate.verifyAuthor("tok", "op")).thenReturn(AUTHOR);
        assertThat(steps.start("tok", "op", ProjectId.of("P1"), "ing-1").read()).isTrue();
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(abandonedRun));
        assertThatThrownBy(() -> steps.start("tok", "op", ProjectId.of("P1"), "ing-1"))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_STATE, "ABANDONED"));
        assertNotFound(() -> steps.start("tok", "op", ProjectId.of("P2"), "ing-1"), "ing-1");

        // startManifestAsCi: incomplete bytes -> ARTIFACT_INCOMPLETE; complete bytes -> ManifestStart; wrong author -> NOT_FOUND.
        TestIngestRepository.Ingest ciManifest = ingest("ing-m", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, 50, sha, CI_AUTHOR.value(), NOW.plusSeconds(60));
        when(ingests.find("ing-m")).thenReturn(Optional.of(ciManifest));
        when(ingests.received("ing-m")).thenReturn(new TestIngestRepository.Received(10, 1, sha));
        assertThatThrownBy(() -> steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-m"))
                .satisfies(failedWith(ConflictCode.ARTIFACT_INCOMPLETE, "ing-m"));
        when(ingests.received("ing-m")).thenReturn(new TestIngestRepository.Received(50, 1, sha));
        ManifestStart mStart = steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-m");
        assertThat(mStart.file().id()).isEqualTo("ing-m");
        assertNotFound(() -> steps.startManifest("tok", "op", ProjectId.of("P1"), "ing-m"), "ing-m");

        // failManifest when already PARSED does nothing.
        TestIngestRepository.Ingest parsedManifest = ingest("ing-mp", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.PARSED, 50, sha, AUTHOR.value(), NOW.plusSeconds(60));
        when(ingests.find("ing-mp")).thenReturn(Optional.of(parsedManifest));
        steps.failManifest(new ManifestStart(AUTHOR, null, parsedManifest), IngestProblem.NO_CASES, 1);
        verify(ingests, never()).markFailed(eq("ing-mp"), any(), any(), any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7737")
    @Test
    void testIngestStepsResolveRejectsUnlinkedOrCrossProjectCases() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs,
                mock(TestRunCoverageRepository.class), new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);
        TestRunRepository.Run openRun = run(TestRunState.OPEN);

        // resolve: case exists in catalog but not linked to milestone -> NOT_IN_PLAN; a case of another project -> NOT_IN_PLAN.
        when(cases.casesOfProject(eq("P1"), any()))
                .thenReturn(TestCases.byId(TestCases.active("ACME-TC-UNIT-0001", "P1")));
        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any())).thenReturn(Map.of());
        TestCaseResult pass = TestCaseResult.single(null, TestOutcome.PASS, false, 1, 1L, null);
        assertThatThrownBy(() -> steps.resolve(openRun,
                List.of(new TestRecord.ResultLine("ACME-TC-UNIT-0001", pass, 2))))
                .isInstanceOfSatisfying(IngestFormatException.class, e -> {
                    assertThat(e.problem()).isEqualTo(IngestProblem.NOT_IN_PLAN);
                    assertThat(e.line()).isEqualTo(2);
                });

        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any()))
                .thenReturn(TestCases.links("P1", "M1", List.of("OTHER-TC-UNIT-0001")));
        assertThatThrownBy(() -> steps.resolve(openRun,
                List.of(new TestRecord.ResultLine("OTHER-TC-UNIT-0001", pass, 7))))
                .isInstanceOfSatisfying(IngestFormatException.class, e -> {
                    assertThat(e.problem()).isEqualTo(IngestProblem.NOT_IN_PLAN);
                    assertThat(e.line()).isEqualTo(7);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7738")
    @Test
    void testIngestStepsShardsSealingFencingAndPurging() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs,
                mock(TestRunCoverageRepository.class), new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);

        String sha = Sha256.ofText("chunk").hex();
        String otherSha = Sha256.ofText("other").hex();
        TestIngestRepository.Ingest staged = ingest("ing-1", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestRunRepository.Run openRun = run(TestRunState.OPEN);
        TestRunRepository.Run sealedRun = run(TestRunState.SEALED);
        TestRunRepository.Run abandonedRun = run(TestRunState.ABANDONED);
        when(ingests.find("ing-1")).thenReturn(Optional.of(staged));

        // shardsFit, writeShard, seal, writableRun, end edge cases.
        Start openStart = new Start(AUTHOR, null, staged, openRun, false);
        TestRunRepository.Shard s1 = new TestRunRepository.Shard(1, sha, 2);
        TestRunRepository.Shard s1Diff = new TestRunRepository.Shard(1, otherSha, 2);

        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));
        assertThat(steps.shardsFit(openStart, List.of(s1))).isTrue();
        // writeShard on SEALED with matching shard -> no-op; with differing shard -> CONCURRENT_MODIFICATION.
        when(runs.shardsOf("ACME-TR-0001")).thenReturn(List.of(s1));
        steps.writeShard(openStart, s1, List.of());
        assertThatThrownBy(() -> steps.writeShard(openStart, s1Diff, List.of()))
                .satisfies(failedWith(ConflictCode.CONCURRENT_MODIFICATION, "test_run", "ACME-TR-0001"));
        // seal on SEALED: matching counts -> no-op; mismatched expectedShards or shards count -> CONCURRENT_MODIFICATION.
        when(runs.shards("ACME-TR-0001")).thenReturn(1);
        steps.seal(openStart, 1, null);
        assertThatThrownBy(() -> steps.seal(openStart, 2, null))
                .satisfies(failedWith(ConflictCode.CONCURRENT_MODIFICATION, "test_run", "ACME-TR-0001"));

        // seal on OPEN: wrong shard count -> CONCURRENT_MODIFICATION; move returns false -> IllegalStateException.
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(openRun));
        when(runs.shards("ACME-TR-0001")).thenReturn(0);
        assertThatThrownBy(() -> steps.seal(openStart, 1, null))
                .satisfies(failedWith(ConflictCode.CONCURRENT_MODIFICATION, "test_run", "ACME-TR-0001"));
        when(runs.shards("ACME-TR-0001")).thenReturn(1);
        when(runs.move(openRun, TestRunState.SEALED, 1)).thenReturn(false);
        assertThatThrownBy(() -> steps.seal(openStart, 1, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the run changed under its project lock: ACME-TR-0001");

        // writableRun on ABANDONED throws TEST_INGEST_STATE; end on non-OPEN skips markFailed.
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(abandonedRun));
        assertThatThrownBy(() -> steps.shardsFit(openStart, List.of(s1)))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_STATE, "ABANDONED"));
        steps.fail(openStart, IngestProblem.NO_RESULTS, 0);
        verify(ingests, never()).markFailed(eq("ing-1"), any(), any(), any(), any());

        // fence & purge edge cases.
        TestIngestRepository.Ingest purged = ingest("ing-purged", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.PURGED, 10, sha, AUTHOR.value(), NOW.minusSeconds(10));
        when(ingests.find("ing-purged")).thenReturn(Optional.of(purged));
        assertThat(steps.fence("ing-purged", NOW)).isFalse();
        steps.purge("ing-purged");
        verify(ingests, never()).markPurged("ing-purged");

        // fence on not-yet-due STAGED returns false; purge on STAGED throws IllegalStateException.
        assertThat(steps.fence("ing-1", NOW)).isFalse();
        assertThatThrownBy(() -> steps.purge("ing-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a staged file is purged only after it was given up: ing-1");

        // fence on due STAGED with SEALED run abandons the run.
        TestIngestRepository.Ingest dueStaged = ingest("ing-due", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 10, sha, AUTHOR.value(), NOW.minusSeconds(5));
        when(ingests.find("ing-due")).thenReturn(Optional.of(dueStaged));
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));
        assertThat(steps.fence("ing-due", NOW)).isTrue();
        verify(runs).move(sealedRun, TestRunState.ABANDONED, 1);
    }

    /** The sync of the staged file {@code ingestId}. */
    private static TestSyncCommand fromFile(@Nullable String ingestId) {
        return new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, ingestId, null, "r");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5833")
    @Test
    void testManifestServiceRejectsInvalidCommandsAndFormatsWithExactReasons() {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestSyncService publisher = mock(TestSyncService.class);
        TestManifestService manifestSvc = new TestManifestService(steps, store, publisher);

        TestSyncCommand badNullId = fromFile(null);
        TestSyncCommand badWithTests = new TestSyncCommand("op", "P1", "M1", null, null, null, "backend",
                List.of(new TestSyncCommand.TestInput("a", "UNIT", null, null, null, false)), null, "ing-1", null, "r");
        TestSyncCommand badWithUpload = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "MANIFEST_NDJSON"), "ing-1", null, "r");
        for (TestSyncCommand bad : List.of(badNullId, badWithTests, badWithUpload)) {
            assertThatThrownBy(() -> manifestSvc.sync("actor", bad))
                    .satisfies(refusal("tests", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                            "tests, upload", "ingest_id"));
            assertThatThrownBy(() -> manifestSvc.syncAsCi(CI_CALLER, bad))
                    .satisfies(refusal("tests", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                            "tests, upload", "ingest_id"));
        }

        byte[] validManifest = (HEADER + TEST_LINE + "{\"format_version\":3,\"kind\":\"test\",\"case_kind\":\"UNIT\","
                + "\"name\":\"a.c\",\"path\":\"src/A.java\",\"framework\":\"junit5\",\"disabled\":true}\n")
                .getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest mIngest = ingest("ing-m", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, validManifest.length, Sha256.ofBytes(validManifest).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-m"))
                .thenReturn(new ManifestStart(CI_AUTHOR, "cred-1", mIngest));
        when(steps.chunks("ing-m")).thenReturn(List.of(
                new TestIngestRepository.Chunk(0, "0".repeat(32), "k1", validManifest.length,
                        Sha256.ofBytes(validManifest).hex())));
        when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(validManifest));
        TestSyncResult expectedSync = mock(TestSyncResult.class);
        when(publisher.syncAsCi(CI_CALLER, fromFile("ing-m").withFile(new TestSyncCommand.FileTests("backend", List.of(
                new TestSyncCommand.TestInput("a.b", "UNIT", List.of("ACME-TC-UNIT-0001"), null, null, false),
                new TestSyncCommand.TestInput("a.c", "UNIT", List.of(), "junit5", "src/A.java", true))))))
                .thenReturn(expectedSync);
        assertThat(manifestSvc.syncAsCi(CI_CALLER, fromFile("ing-m"))).isSameAs(expectedSync);

        // Wrong format (XML for manifest) -> failManifest(WRONG_FORMAT) + TEST_FILE_INVALID.
        byte[] xmlBytes = "<testsuite/>".getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest badXmlIngest = ingest("ing-xml", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, xmlBytes.length, Sha256.ofBytes(xmlBytes).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        ManifestStart xmlStart = new ManifestStart(CI_AUTHOR, "cred-1", badXmlIngest);
        when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-xml")).thenReturn(xmlStart);
        when(steps.chunks("ing-xml")).thenReturn(List.of());
        when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(xmlBytes));
        assertThatThrownBy(() -> manifestSvc.syncAsCi(CI_CALLER, fromFile("ing-xml")))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_FILE_INVALID,
                        IngestProblem.WRONG_FORMAT.name(), "1"));
        verify(steps).failManifest(xmlStart, IngestProblem.WRONG_FORMAT, 1L);

        // Empty header-only manifest -> failManifest(NO_CASES) + TEST_FILE_INVALID.
        byte[] emptyManifest = HEADER.getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest emptyIng = ingest("ing-empty", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, emptyManifest.length, Sha256.ofBytes(emptyManifest).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        ManifestStart emptyStart = new ManifestStart(CI_AUTHOR, "cred-1", emptyIng);
        when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-empty")).thenReturn(emptyStart);
        when(steps.chunks("ing-empty")).thenReturn(List.of());
        when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(emptyManifest));
        assertThatThrownBy(() -> manifestSvc.syncAsCi(CI_CALLER, fromFile("ing-empty")))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_FILE_INVALID,
                        IngestProblem.NO_CASES.name(), "1"));
        verify(steps).failManifest(emptyStart, IngestProblem.NO_CASES, 1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5834")
    @Test
    void testIngestServiceRejectsInvalidResultFormatsWithExactReasonsAndProblems() {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestSyncService publisher = mock(TestSyncService.class);
        TestIngestService ingestSvc = new TestIngestService(steps, store, TestIngestProperties.defaults(), publisher);

        TestResultsCommand badResNull = new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, null, "r");
        TestResultsCommand badResBoth = new TestResultsCommand("op", "P1", "M1", null, null, null,
                List.of(new TestResultsCommand.ResultInput("ACME-TC-UNIT-0001", "PASS", false, 1, 1L, null, null)), null,
                "ing-1", "r");
        TestResultsCommand badResUp = new TestResultsCommand("op", "P1", "M1", null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "TEST_NDJSON"), "ing-1", "r");
        for (TestResultsCommand bad : List.of(badResNull, badResBoth, badResUp)) {
            assertThatThrownBy(() -> ingestSvc.publish("actor", bad))
                    .satisfies(refusal("ingest_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                            "results, upload", "ingest_id"));
            assertThatThrownBy(() -> ingestSvc.publishAsCi(CI_CALLER, bad))
                    .satisfies(refusal("ingest_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                            "results, upload", "ingest_id"));
        }

        // publishAsCi when start.read() == true skips read/write and calls publisher.resultsAsCi directly.
        byte[] emptyManifest = HEADER.getBytes(StandardCharsets.UTF_8);
        TestRunRepository.Run sealedRun = run(TestRunState.SEALED);
        TestIngestRepository.Ingest resIng = ingest("ing-r", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, emptyManifest.length, Sha256.ofBytes(emptyManifest).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        when(steps.startAsCi(CI_CALLER, ProjectId.of("P1"), "ing-r")).thenReturn(new Start(CI_AUTHOR, "cred-1", resIng, sealedRun, true));
        TestResultsResult expectedRes = mock(TestResultsResult.class);
        when(publisher.resultsAsCi(eq(CI_CALLER), any())).thenReturn(expectedRes);
        assertThat(ingestSvc.publishAsCi(CI_CALLER,
                new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-r", "r"))).isSameAs(expectedRes);

        // parse errors in TestIngestService: each rejected shape asserts exact TEST_FILE_INVALID + IngestProblem code.
        TestRunRepository.Run openRun = run(TestRunState.OPEN);
        TestIngestRepository.Ingest xmlDeclared = ingest("ing-x", "ACME-TR-0001", TestIngestFormat.JUNIT_XML,
                TestIngestState.STAGED, emptyManifest.length, Sha256.ofBytes(emptyManifest).hex(), AUTHOR.value(),
                NOW.plusSeconds(60));
        Start xmlStart = new Start(AUTHOR, null, xmlDeclared, openRun, false);
        when(steps.start("actor", "op", ProjectId.of("P1"), "ing-x")).thenReturn(xmlStart);
        when(steps.chunks("ing-x")).thenReturn(List.of());
        when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(emptyManifest));
        assertThatThrownBy(() -> ingestSvc.publish("actor",
                new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-x", "r")))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_FILE_INVALID,
                        IngestProblem.WRONG_FORMAT.name(), "1"));
        verify(steps).fail(xmlStart, IngestProblem.WRONG_FORMAT, 1L);

        byte[] xmlBytes = "<testsuite/>".getBytes(StandardCharsets.UTF_8);
        byte[] testNdjson = (HEADER + TEST_LINE).getBytes(StandardCharsets.UTF_8);
        record BadCase(String id, byte[] bytes, IngestProblem expected, long expectedLine) {
        }
        for (BadCase bad : List.of(
                new BadCase("ing-xml-as-ndjson", xmlBytes, IngestProblem.WRONG_FORMAT, 1L),
                new BadCase("ing-test-as-result", testNdjson, IngestProblem.NOT_RESULTS, 2L),
                new BadCase("ing-empty-results", emptyManifest, IngestProblem.NO_RESULTS, 1L))) {
            TestIngestRepository.Ingest ndjsonDeclared = ingest(bad.id(), "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                    TestIngestState.STAGED, bad.bytes().length, Sha256.ofBytes(bad.bytes()).hex(), AUTHOR.value(),
                    NOW.plusSeconds(60));
            Start st = new Start(AUTHOR, null, ndjsonDeclared, openRun, false);
            when(steps.start("actor", "op", ProjectId.of("P1"), bad.id())).thenReturn(st);
            when(steps.chunks(bad.id())).thenReturn(List.of());
            when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(bad.bytes()));
            assertThatThrownBy(() -> ingestSvc.publish("actor",
                    new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, bad.id(), "r")))
                    .satisfies(refusal("ingest_id", ValidationReason.TEST_FILE_INVALID,
                        bad.expected().name(), Long.toString(bad.expectedLine())));
            verify(steps).fail(st, bad.expected(), bad.expectedLine());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5835")
    @Test
    void testIngestFlowValidatesChunkBoundsHashAndCleansRejectedChunks() {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestFlow flow = new TestIngestFlow(steps, store);
        TestIngestFlow.Progress p0 = new TestIngestFlow.Progress("ing-1", "STAGED", 10, Sha256.ofText("x").hex(), 0, 0);
        when(steps.progress(AUTHOR, "ing-1", null)).thenReturn(p0);
        assertThat(flow.progress(AUTHOR, "ing-1")).isEqualTo(p0);

        byte[] chunk = "abc".getBytes(StandardCharsets.UTF_8);
        String chunkSha = Sha256.ofBytes(chunk).hex();
        String largest = Integer.toString(AttachmentProperties.CHUNK_BYTES);
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, null, chunkSha))
                .satisfies(refusal("file", ValidationReason.OUT_OF_RANGE, "1", largest));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, new byte[0], chunkSha))
                .satisfies(refusal("file", ValidationReason.OUT_OF_RANGE, "1", largest));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, new byte[AttachmentProperties.CHUNK_BYTES + 1], chunkSha))
                .satisfies(refusal("file", ValidationReason.OUT_OF_RANGE, "1", largest));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, null))
                .satisfies(refusal("chunkSha256", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, "not-hex"))
                .satisfies(refusal("chunkSha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, "64"));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, Sha256.ofText("wrong").hex()))
                .satisfies(failedWith(ConflictCode.CHUNK_HASH_MISMATCH));

        when(steps.plan(AUTHOR, "ing-1", 0, chunk.length, Sha256.of(chunkSha), null)).thenReturn(p0);
        TestIngestStore.Stored storedChunk = new TestIngestStore.Stored("a".repeat(32), "k1");
        when(store.write(chunk, Sha256.of(chunkSha))).thenReturn(storedChunk);
        when(steps.record(AUTHOR, "ing-1", 0, chunk.length, Sha256.of(chunkSha), storedChunk, null))
                .thenReturn(new ChunkRecorded(p0, false));
        assertThat(flow.receive(AUTHOR, "ing-1", 0, chunk, chunkSha)).isEqualTo(p0);
        verify(store).remove("a".repeat(32));

        when(steps.record(AUTHOR, "ing-1", 0, chunk.length, Sha256.of(chunkSha), storedChunk, null))
                .thenThrow(new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of("1")));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, chunkSha))
                .satisfies(failedWith(ConflictCode.ARTIFACT_CHUNK_CONFLICT, "1"));
        verify(store, times(2)).remove("a".repeat(32));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5836")
    @Test
    void theReaperPurgesNoFileThatIsNotDueAnyMore() {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestRepository.Ingest due = ingest("ing-m", null, TestIngestFormat.MANIFEST_NDJSON, TestIngestState.STAGED, 10,
                Sha256.ofText("m").hex(), CI_AUTHOR.value(), NOW.plusSeconds(60));
        TestIngestReaper reaper = new TestIngestReaper(steps, store, TestIngestProperties.defaults(), CLOCK);
        when(steps.due(NOW, TestIngestReaper.BATCH)).thenReturn(List.of(due));
        when(steps.fence("ing-m", NOW)).thenReturn(false);
        when(store.list()).thenReturn(List.of());

        assertThat(reaper.reap()).isZero();

        verify(steps, never()).purge("ing-m");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8046")
    @Test
    @DisplayName("a chunk file that cannot be deleted keeps its uploaded file due, and the other files are purged in the same run")
    void theReaperGoesOnPastAFileThatCannotBeDeleted() {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestReaper reaper = new TestIngestReaper(steps, store, TestIngestProperties.defaults(), CLOCK);
        String held = "a".repeat(32);
        String free = "b".repeat(32);
        String heldOrphan = "c".repeat(32);
        String freeOrphan = "d".repeat(32);
        when(steps.due(NOW, TestIngestReaper.BATCH)).thenReturn(List.of(read("ing-held"), read("ing-free")));
        when(steps.fence(any(), eq(NOW))).thenReturn(true);
        when(steps.chunks("ing-held")).thenReturn(List.of(chunk(held)));
        when(steps.chunks("ing-free")).thenReturn(List.of(chunk(free)));
        Instant old = NOW.minus(TestIngestProperties.defaults().abandonAfter()).minusSeconds(1);
        when(store.list()).thenReturn(List.of(new AttachmentStore.StoredFile(StorageKey.of(heldOrphan), old),
                new AttachmentStore.StoredFile(StorageKey.of(freeOrphan), old)));
        when(steps.unrecorded(List.of(heldOrphan, freeOrphan))).thenReturn(List.of(heldOrphan, freeOrphan));
        for (String stuck : List.of(held, heldOrphan)) {
            when(store.remove(stuck)).thenThrow(new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR, List.of()));
        }

        assertThat(reaper.reap()).isEqualTo(1);

        verify(steps, never()).purge("ing-held");
        verify(steps).purge("ing-free");
        verify(store).remove(free);
        verify(store).remove(freeOrphan);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d26-2")
    @Test
    @DisplayName("a chunk file that was found to have a row is not looked up again, and a run without another old file asks nothing")
    void theReaperAsksOnceAboutAChunkFileThatHasARow() {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestReaper reaper = new TestIngestReaper(steps, store, TestIngestProperties.defaults(), CLOCK);
        String kept = "a".repeat(32);
        String later = "b".repeat(32);
        Instant old = NOW.minus(TestIngestProperties.defaults().abandonAfter()).minusSeconds(1);
        AttachmentStore.StoredFile keptFile = new AttachmentStore.StoredFile(StorageKey.of(kept), old);
        when(steps.due(NOW, TestIngestReaper.BATCH)).thenReturn(List.of());
        when(store.list()).thenReturn(List.of(keptFile)).thenReturn(List.of(keptFile))
                .thenReturn(List.of(keptFile, new AttachmentStore.StoredFile(StorageKey.of(later), old)));
        when(steps.unrecorded(List.of(kept))).thenReturn(List.of());
        when(steps.unrecorded(List.of(later))).thenReturn(List.of(later));

        reaper.reap();
        reaper.reap();
        reaper.reap();

        verify(steps).unrecorded(List.of(kept));
        verify(steps).unrecorded(List.of(later));
        verify(steps, times(2)).unrecorded(any());
        verify(store).remove(later);
        verify(store, never()).remove(kept);
    }

    private static TestIngestRepository.Ingest read(String id) {
        return ingest(id, null, TestIngestFormat.MANIFEST_NDJSON, TestIngestState.PARSED, 10, Sha256.ofText(id).hex(),
                CI_AUTHOR.value(), NOW);
    }

    private static TestIngestRepository.Chunk chunk(String storageKey) {
        return new TestIngestRepository.Chunk(0, storageKey, "k1", 10, Sha256.ofText(storageKey).hex());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d11-6")
    @Test
    @DisplayName("a project with too many staged files takes no further one, whoever sends it")
    void theRoomRefusesAProjectWithTooManyStagedFiles() {
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestIngestRoom room = new TestIngestRoom(ingests, mock(), mock(UploadStagingRepository.class),
                TestIngestProperties.defaults());
        TestResultsOperation.Upload upload = new TestResultsOperation.Upload(10, Sha256.ofText("x"), TestIngestFormat.TEST_NDJSON);
        TestIngestRoom.Destination run = new TestIngestRoom.Destination("M1", "ACME-TR-0001", null);
        when(ingests.stagedInProject("P1", NOW)).thenReturn(TestIngestProperties.defaults().stagedPerProject());

        assertThatThrownBy(() -> room.stage("P1", AUTHOR.value(), upload, run, NOW))
                .satisfies(failedWith(ConflictCode.ARTIFACT_LIMIT, "test_ingest_project"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7740")
    @Test
    void aSyncOfAStagedFileIsRefusedWithoutAStoreAndAnUploadIsNot() {
        TestSyncService publisher = mock(TestSyncService.class);
        TestSyncFlow flow = new TestSyncFlow(publisher,
                new StaticListableBeanFactory().getBeanProvider(TestManifestService.class),
                new StaticListableBeanFactory().getBeanProvider(TestJobs.class));
        TestSyncResult expected = mock(TestSyncResult.class);
        TestSyncCommand withUpload = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "MANIFEST_NDJSON"), "ing-1", null, "r");
        when(publisher.sync("a", withUpload)).thenReturn(expected);

        assertThat(flow.sync("a", withUpload)).isSameAs(expected);
        assertThatThrownBy(() -> flow.sync("a", fromFile("ing-m")))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_OFF));
        assertThatThrownBy(() -> flow.sync("a", fromFile("ing-m"), true))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_OFF));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7741")
    @Test
    void resultsOfAStagedFileAreRefusedWithoutAStoreAndAnUploadIsNot() {
        TestSyncService publisher = mock(TestSyncService.class);
        TestResultsFlow flow = new TestResultsFlow(publisher,
                new StaticListableBeanFactory().getBeanProvider(TestIngestService.class),
                new StaticListableBeanFactory().getBeanProvider(TestJobs.class));
        TestResultsResult expected = mock(TestResultsResult.class);
        TestResultsCommand withUpload = new TestResultsCommand("op", "P1", "M1", null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "TEST_NDJSON"), "ing-1", "r");
        when(publisher.results("a", withUpload)).thenReturn(expected);

        assertThat(flow.record("a", withUpload)).isSameAs(expected);
        assertThatThrownBy(() -> flow.record("a",
                new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-r", "r")))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_OFF));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7742")
    @Test
    void theStoreReadsTheChunksOfAFileAsOneStream() throws Exception {
        AttachmentStore attachments = mock(AttachmentStore.class);
        AttachmentStore folder = mock(AttachmentStore.class);
        when(attachments.folder(TestIngestStore.FOLDER)).thenReturn(folder);
        doAnswer(inv -> {
            OutputStream out = inv.getArgument(2);
            out.write(new byte[] { 'A', 'B' });
            return null;
        }).when(folder).stream(eq(StorageKey.of("b".repeat(32))), eq("k1"), any());
        TestIngestStore store = new TestIngestStore(attachments, mock(AttachmentKeys.class), mock(StorageKeys.class));

        try (InputStream in = store.open(List.of(new TestIngestStore.Stored("b".repeat(32), "k1")))) {
            assertThat(in.read(new byte[4], 0, 0)).isZero();
            assertThat(in.read()).isEqualTo('A');
            assertThat(in.read()).isEqualTo('B');
            assertThat(in.read()).isEqualTo(-1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5837")
    @Test
    void testManifestServiceFailsStagedFileOnContentRejectionsAndPreservesCallerErrors() {
        byte[] manifestBytes = (HEADER + TEST_LINE).getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest mIngest = ingest("ing-mf", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, manifestBytes.length, Sha256.ofBytes(manifestBytes).hex(), AUTHOR.value(),
                NOW.plusSeconds(60));
        TestIngestSteps.ManifestStart start = new TestIngestSteps.ManifestStart(AUTHOR, null, mIngest);
        TestIngestSteps.ManifestStart ciStart = new TestIngestSteps.ManifestStart(CI_AUTHOR, "cred-1", mIngest);
        TestSyncCommand cmd = fromFile("ing-mf");

        // 1. A refusal of what the file holds (a field of a test, a number of no case) -> failManifest(BAD_FIELD)
        for (ValidationException ex : List.of(
                ValidationException.invalid("tests[0].case_kind", ValidationReason.UNKNOWN_VALUE, "FOO"),
                ValidationException.invalid("tests", ValidationReason.TEST_CASES_NOT_FOUND, "c1", "0"))) {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(manifestBytes));
            when(publisher.sync(eq("actor"), any())).thenThrow(ex);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.sync("actor", cmd)).isSameAs(ex);
            verify(steps).failManifest(start, IngestProblem.BAD_FIELD, 0);
        }

        // 2. A refusal of an argument or an option of the call says nothing of the file -> must NOT failManifest
        for (ValidationException callerErr : List.of(
                ValidationException.invalid("milestone_id", ValidationReason.REQUIRED),
                ValidationException.invalid("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0", "20"),
                ValidationException.invalid("source_ref", ValidationReason.MUST_BE_AT_MOST_CHARS, "200"))) {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(manifestBytes));
            when(publisher.sync(eq("actor"), any())).thenThrow(callerErr);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.sync("actor", cmd)).isSameAs(callerErr);
            verify(steps, never()).failManifest(any(), any(), anyLong());
        }

        // 3. A conflict says nothing of the file -> must NOT failManifest
        {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(manifestBytes));
            ConflictException opConflict = new ConflictException(ConflictCode.OPERATION_CONFLICT, List.of("op"));
            when(publisher.sync(eq("actor"), any())).thenThrow(opConflict);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.sync("actor", cmd)).isSameAs(opConflict);
            verify(steps, never()).failManifest(any(), any(), anyLong());
        }

        // 4. CI path syncAsCi also fails staged manifest on content rejection
        {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-mf")).thenReturn(ciStart);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(_ -> new ByteArrayInputStream(manifestBytes));
            ValidationException kindMismatch = ValidationException.invalid("tests[0].case_kind",
                    ValidationReason.UNKNOWN_VALUE, "FOO");
            when(publisher.syncAsCi(eq(CI_CALLER), any())).thenThrow(kindMismatch);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.syncAsCi(CI_CALLER, cmd)).isSameAs(kindMismatch);
            verify(steps).failManifest(ciStart, IngestProblem.BAD_FIELD, 0);
        }
    }
}
