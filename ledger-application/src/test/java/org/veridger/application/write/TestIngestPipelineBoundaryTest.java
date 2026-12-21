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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.write.TestIngestSteps.ChunkRecorded;
import org.veridger.application.write.TestIngestSteps.ManifestStart;
import org.veridger.application.write.TestIngestSteps.Start;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.domain.value.TestCaseKey;

class TestIngestPipelineBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");
    private static final AuthorId CI_AUTHOR = AuthorId.of("ci-oidc:run-1");
    private static final CiCaller CI_CALLER = new CiCaller(CI_AUTHOR, "cred-1", "P1", "M1", true, "sub", "ref", "sha", true);
    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"t\"}\n";

    private static TestIngestRepository.Ingest ingest(String id, String runId, TestIngestFormat fmt, TestIngestState state,
            long size, String sha, String createdBy, Instant purgeAfter) {
        return new TestIngestRepository.Ingest(id, "P1", "M1", runId, sha, size, fmt, "2", state, null, null,
                createdBy, NOW, purgeAfter);
    }

    private static TestRunRepository.Run run(String id, TestRunState state, int expectedShards) {
        return new TestRunRepository.Run(id, "P1", "M1", 1, "rk", "sha", "env",
                TestRunSource.LOCAL, null, null, null, expectedShards, state, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
    }

    private static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String entity,
            String id) {
        assertThatThrownBy(call).isInstanceOfSatisfying(LookupException.class, e -> {
            assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
            assertThat(e.args()).containsExactly(entity, id);
        });
    }

    @Test
    void testIngestStepsTransferGuardsAndDuplicateChunks() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs, new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);

        String sha = Sha256.ofText("chunk").hex();
        TestIngestRepository.Ingest staged = ingest("ing-1", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestIngestRepository.Ingest parsed = ingest("ing-parsed", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.PARSED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestRunRepository.Run openRun = run("ACME-TR-0001", TestRunState.OPEN, 1);
        TestRunRepository.Run sealedRun = run("ACME-TR-0001", TestRunState.SEALED, 1);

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
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));

        // insertChunk race returns false -> ARTIFACT_CHUNK_CONFLICT.
        when(ingests.insertChunk(eq("ing-1"), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> steps.record(AUTHOR, "ing-1", 1, 10, Sha256.of(otherSha),
                new TestIngestStore.Stored("0".repeat(32), "k1")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));

        // writable rejects non-OPEN run.
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));
        assertThatThrownBy(() -> steps.plan(AUTHOR, "ing-1", 1, 10, Sha256.of(otherSha)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));
    }

    @Test
    void testIngestStepsStartAndManifestGuards() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs, new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);

        String sha = Sha256.ofText("chunk").hex();
        TestIngestRepository.Ingest staged = ingest("ing-1", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestRunRepository.Run sealedRun = run("ACME-TR-0001", TestRunState.SEALED, 1);
        TestRunRepository.Run abandonedRun = run("ACME-TR-0001", TestRunState.ABANDONED, 1);
        when(ingests.find("ing-1")).thenReturn(Optional.of(staged));
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));

        // loadStart: SEALED + STAGED -> read=true; ABANDONED + STAGED -> TEST_INGEST_STATE; wrong project -> NOT_FOUND.
        when(gate.verifyAuthor("tok", "op")).thenReturn(AUTHOR);
        assertThat(steps.start("tok", "op", ProjectId.of("P1"), "ing-1").read()).isTrue();
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(abandonedRun));
        assertThatThrownBy(() -> steps.start("tok", "op", ProjectId.of("P1"), "ing-1"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));
        assertNotFound(() -> steps.start("tok", "op", ProjectId.of("P2"), "ing-1"), "test_ingest", "ing-1");

        // startManifestAsCi: incomplete bytes -> ARTIFACT_INCOMPLETE; complete bytes -> ManifestStart; wrong author -> NOT_FOUND.
        TestIngestRepository.Ingest ciManifest = ingest("ing-m", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, 50, sha, CI_AUTHOR.value(), NOW.plusSeconds(60));
        when(ingests.find("ing-m")).thenReturn(Optional.of(ciManifest));
        when(ingests.received("ing-m")).thenReturn(new TestIngestRepository.Received(10, 1, sha));
        assertThatThrownBy(() -> steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-m"))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_INCOMPLETE));
        when(ingests.received("ing-m")).thenReturn(new TestIngestRepository.Received(50, 1, sha));
        ManifestStart mStart = steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-m");
        assertThat(mStart.file().id()).isEqualTo("ing-m");
        assertNotFound(() -> steps.startManifest("tok", "op", ProjectId.of("P1"), "ing-m"), "test_ingest", "ing-m");

        // failManifest when already PARSED does nothing.
        TestIngestRepository.Ingest parsedManifest = ingest("ing-mp", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.PARSED, 50, sha, AUTHOR.value(), NOW.plusSeconds(60));
        when(ingests.find("ing-mp")).thenReturn(Optional.of(parsedManifest));
        steps.failManifest(new ManifestStart(AUTHOR, parsedManifest), IngestProblem.NO_CASES, 1);
        verify(ingests, never()).markFailed(eq("ing-mp"), any(), any(), any(), any());
    }

    @Test
    void testIngestStepsResolveRejectsUnlinkedOrCrossProjectCases() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs, new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);
        TestRunRepository.Run openRun = run("ACME-TR-0001", TestRunState.OPEN, 1);

        // resolve: case exists in catalog but not linked to milestone -> NOT_IN_PLAN; caseId in another project -> NOT_IN_PLAN.
        TestCaseKey key = TestCaseKey.of("pkg.A.t1()", "test_ref");
        when(cases.casesByRefHash(eq("P1"), any())).thenReturn(Map.of(key.hash(),
                new TestCaseRepository.Case("ACME-TC-UNIT-0001", "P1", "UNIT", 1, 1, "t1", "p1", null, null, null,
                        TestCasePriority.P2, key.value(), key.hash(), key.hash(), "junit5", null, null, null,
                        TestCaseState.ACTIVE, 1L, AUTHOR.value(), NOW, AUTHOR.value(), NOW)));
        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any())).thenReturn(Map.of());
        assertThatThrownBy(() -> steps.resolve(openRun,
                List.of(new TestRecord.ResultLine(key, null, TestOutcome.PASS, false, 1, 1L, null, 2))))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.NOT_IN_PLAN));

        when(cases.cases(List.of("OTHER-TC-UNIT-0001"))).thenReturn(Map.of("OTHER-TC-UNIT-0001",
                new TestCaseRepository.Case("OTHER-TC-UNIT-0001", "P2", "UNIT", 1, 1, "o1", "p1", null, null, null,
                        null, null, null, "title:1", null, null, null, null, TestCaseState.ACTIVE, 1L, AUTHOR.value(),
                        NOW, AUTHOR.value(), NOW)));
        assertThatThrownBy(() -> steps.resolve(openRun,
                List.of(new TestRecord.ResultLine(null, "OTHER-TC-UNIT-0001", TestOutcome.PASS, false, 1, 1L, null, 2))))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.NOT_IN_PLAN));
    }

    @Test
    void testIngestStepsShardsSealingFencingAndPurging() {
        WriteGate gate = mock(WriteGate.class);
        CiAuthService ciAuth = mock(CiAuthService.class);
        Rows rows = mock(Rows.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestIngestSteps steps = new TestIngestSteps(gate, ciAuth, rows, ingests, runs, new TestResultRows(cases),
                TestIngestProperties.defaults(), CLOCK);

        String sha = Sha256.ofText("chunk").hex();
        String otherSha = Sha256.ofText("other").hex();
        TestIngestRepository.Ingest staged = ingest("ing-1", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, 100, sha, AUTHOR.value(), NOW.plusSeconds(60));
        TestRunRepository.Run openRun = run("ACME-TR-0001", TestRunState.OPEN, 1);
        TestRunRepository.Run sealedRun = run("ACME-TR-0001", TestRunState.SEALED, 1);
        TestRunRepository.Run abandonedRun = run("ACME-TR-0001", TestRunState.ABANDONED, 1);
        when(ingests.find("ing-1")).thenReturn(Optional.of(staged));

        // shardsFit, writeShard, seal, writableRun, end edge cases.
        Start openStart = new Start(AUTHOR, staged, openRun, false);
        TestRunRepository.Shard s1 = new TestRunRepository.Shard(1, sha, 2);
        TestRunRepository.Shard s1Diff = new TestRunRepository.Shard(1, otherSha, 2);

        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(sealedRun));
        assertThat(steps.shardsFit(openStart, List.of(s1))).isTrue();
        // writeShard on SEALED with matching shard -> no-op; with differing shard -> CONCURRENT_MODIFICATION.
        when(runs.shardsOf("ACME-TR-0001")).thenReturn(List.of(s1));
        steps.writeShard(openStart, s1, List.of());
        assertThatThrownBy(() -> steps.writeShard(openStart, s1Diff, List.of()))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        // seal on SEALED: matching counts -> no-op; mismatched expectedShards or shards count -> CONCURRENT_MODIFICATION.
        when(runs.shards("ACME-TR-0001")).thenReturn(1);
        steps.seal(openStart, 1);
        assertThatThrownBy(() -> steps.seal(openStart, 2))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        // seal on OPEN: wrong shard count -> CONCURRENT_MODIFICATION; move returns false -> IllegalStateException.
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(openRun));
        when(runs.shards("ACME-TR-0001")).thenReturn(0);
        assertThatThrownBy(() -> steps.seal(openStart, 1))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        when(runs.shards("ACME-TR-0001")).thenReturn(1);
        when(runs.move(openRun, TestRunState.SEALED, 1)).thenReturn(false);
        assertThatThrownBy(() -> steps.seal(openStart, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the run changed under its project lock: ACME-TR-0001");

        // writableRun on ABANDONED throws TEST_INGEST_STATE; end on non-OPEN skips markFailed.
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(abandonedRun));
        assertThatThrownBy(() -> steps.shardsFit(openStart, List.of(s1)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));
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

    @Test
    void testManifestServiceRejectsInvalidCommandsAndFormatsWithExactReasons() throws Exception {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestSyncService publisher = mock(TestSyncService.class);
        TestManifestService manifestSvc = new TestManifestService(steps, store, publisher);

        TestSyncCommand badNullId = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, null, null, null, "r");
        TestSyncCommand badWithCases = new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                List.of(new TestSyncCommand.CaseInput("UNIT", "a", "T", "P", null, null, null, null, null, null, null, false)),
                null, null, "ing-1", null, "r");
        TestSyncCommand badWithUpload = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "MANIFEST_NDJSON"), "ing-1", null, "r");
        for (TestSyncCommand bad : List.of(badNullId, badWithCases, badWithUpload)) {
            assertThatThrownBy(() -> manifestSvc.sync("actor", bad))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.issues().getFirst().path()).isEqualTo("cases");
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
                    });
            assertThatThrownBy(() -> manifestSvc.syncAsCi(CI_CALLER, bad))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.issues().getFirst().path()).isEqualTo("cases");
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
                    });
        }

        byte[] validManifest = (HEADER
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.t1()\",\"title\":\"T1\",\"purpose\":\"P1\",\"tags\":[\"smoke\"]}\n"
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.t2()\",\"title\":\"T2\",\"purpose\":\"P2\"}\n").getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest mIngest = ingest("ing-m", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, validManifest.length, Sha256.ofBytes(validManifest).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-m"))
                .thenReturn(new ManifestStart(CI_AUTHOR, mIngest));
        when(steps.chunks("ing-m")).thenReturn(List.of(
                new TestIngestRepository.Chunk(0, "0".repeat(32), "k1", validManifest.length,
                        Sha256.ofBytes(validManifest).hex())));
        when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(validManifest));
        TestSyncResult expectedSync = mock(TestSyncResult.class);
        when(publisher.syncAsCi(eq(CI_CALLER), any())).thenReturn(expectedSync);
        TestSyncCommand ciSyncCmd = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, null, "ing-m", null, "r");
        assertThat(manifestSvc.syncAsCi(CI_CALLER, ciSyncCmd)).isSameAs(expectedSync);

        // Wrong format (XML for manifest) -> failManifest(WRONG_FORMAT) + TEST_FILE_INVALID.
        byte[] xmlBytes = "<testsuite/>".getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest badXmlIngest = ingest("ing-xml", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, xmlBytes.length, Sha256.ofBytes(xmlBytes).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        ManifestStart xmlStart = new ManifestStart(CI_AUTHOR, badXmlIngest);
        when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-xml")).thenReturn(xmlStart);
        when(steps.chunks("ing-xml")).thenReturn(List.of());
        when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(xmlBytes));
        assertThatThrownBy(() -> manifestSvc.syncAsCi(CI_CALLER,
                new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, null, "ing-xml", null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly(IngestProblem.WRONG_FORMAT.name(), "1");
                });
        verify(steps).failManifest(xmlStart, IngestProblem.WRONG_FORMAT, 1L);

        // Empty header-only manifest -> failManifest(NO_CASES) + TEST_FILE_INVALID.
        byte[] emptyManifest = HEADER.getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest emptyIng = ingest("ing-empty", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, emptyManifest.length, Sha256.ofBytes(emptyManifest).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        ManifestStart emptyStart = new ManifestStart(CI_AUTHOR, emptyIng);
        when(steps.startManifestAsCi(CI_CALLER, ProjectId.of("P1"), "ing-empty")).thenReturn(emptyStart);
        when(steps.chunks("ing-empty")).thenReturn(List.of());
        when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(emptyManifest));
        assertThatThrownBy(() -> manifestSvc.syncAsCi(CI_CALLER,
                new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, null, "ing-empty", null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly(IngestProblem.NO_CASES.name(), "1");
                });
        verify(steps).failManifest(emptyStart, IngestProblem.NO_CASES, 1L);
    }

    @Test
    void testIngestServiceRejectsInvalidResultFormatsWithExactReasonsAndProblems() throws Exception {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestSyncService publisher = mock(TestSyncService.class);
        TestIngestService ingestSvc = new TestIngestService(steps, store, TestIngestProperties.defaults(), publisher);

        TestResultsCommand badResNull = new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, null, "r");
        TestResultsCommand badResBoth = new TestResultsCommand("op", "P1", "M1", null, null, null,
                List.of(new TestResultsCommand.ResultInput(null, "k", "PASS", false, 1, 1L, null)), null, "ing-1", "r");
        TestResultsCommand badResUp = new TestResultsCommand("op", "P1", "M1", null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "TEST_NDJSON"), "ing-1", "r");
        for (TestResultsCommand bad : List.of(badResNull, badResBoth, badResUp)) {
            assertThatThrownBy(() -> ingestSvc.publish("actor", bad))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.issues().getFirst().path()).isEqualTo("ingest_id");
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
                    });
            assertThatThrownBy(() -> ingestSvc.publishAsCi(CI_CALLER, bad))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.issues().getFirst().path()).isEqualTo("ingest_id");
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF);
                    });
        }

        // publishAsCi when start.read() == true skips read/write and calls publisher.resultsAsCi directly.
        byte[] emptyManifest = HEADER.getBytes(StandardCharsets.UTF_8);
        TestRunRepository.Run sealedRun = run("ACME-TR-0001", TestRunState.SEALED, 1);
        TestIngestRepository.Ingest resIng = ingest("ing-r", "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                TestIngestState.STAGED, emptyManifest.length, Sha256.ofBytes(emptyManifest).hex(), CI_AUTHOR.value(),
                NOW.plusSeconds(60));
        when(steps.startAsCi(CI_CALLER, ProjectId.of("P1"), "ing-r")).thenReturn(new Start(CI_AUTHOR, resIng, sealedRun, true));
        TestResultsResult expectedRes = mock(TestResultsResult.class);
        when(publisher.resultsAsCi(eq(CI_CALLER), any())).thenReturn(expectedRes);
        assertThat(ingestSvc.publishAsCi(CI_CALLER,
                new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-r", "r"))).isSameAs(expectedRes);

        // parse errors in TestIngestService: each rejected shape asserts exact TEST_FILE_INVALID + IngestProblem code.
        TestRunRepository.Run openRun = run("ACME-TR-0001", TestRunState.OPEN, 1);
        TestIngestRepository.Ingest xmlDeclared = ingest("ing-x", "ACME-TR-0001", TestIngestFormat.JUNIT_XML,
                TestIngestState.STAGED, emptyManifest.length, Sha256.ofBytes(emptyManifest).hex(), AUTHOR.value(),
                NOW.plusSeconds(60));
        Start xmlStart = new Start(AUTHOR, xmlDeclared, openRun, false);
        when(steps.start("actor", "op", ProjectId.of("P1"), "ing-x")).thenReturn(xmlStart);
        when(steps.chunks("ing-x")).thenReturn(List.of());
        when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(emptyManifest));
        assertThatThrownBy(() -> ingestSvc.publish("actor",
                new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-x", "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly(IngestProblem.WRONG_FORMAT.name(), "1");
                });
        verify(steps).fail(xmlStart, IngestProblem.WRONG_FORMAT, 1L);

        byte[] xmlBytes = "<testsuite/>".getBytes(StandardCharsets.UTF_8);
        byte[] caseNdjson = (HEADER
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a.b\",\"title\":\"T\",\"purpose\":\"P\"}\n")
                .getBytes(StandardCharsets.UTF_8);
        record BadCase(String id, byte[] bytes, IngestProblem expected, long expectedLine) {
        }
        for (BadCase bad : List.of(
                new BadCase("ing-xml-as-ndjson", xmlBytes, IngestProblem.WRONG_FORMAT, 1L),
                new BadCase("ing-case-as-result", caseNdjson, IngestProblem.NOT_RESULTS, 2L),
                new BadCase("ing-empty-results", emptyManifest, IngestProblem.NO_RESULTS, 1L))) {
            TestIngestRepository.Ingest ndjsonDeclared = ingest(bad.id(), "ACME-TR-0001", TestIngestFormat.TEST_NDJSON,
                    TestIngestState.STAGED, bad.bytes().length, Sha256.ofBytes(bad.bytes()).hex(), AUTHOR.value(),
                    NOW.plusSeconds(60));
            Start st = new Start(AUTHOR, ndjsonDeclared, openRun, false);
            when(steps.start("actor", "op", ProjectId.of("P1"), bad.id())).thenReturn(st);
            when(steps.chunks(bad.id())).thenReturn(List.of());
            when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(bad.bytes()));
            assertThatThrownBy(() -> ingestSvc.publish("actor",
                    new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, bad.id(), "r")))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_FILE_INVALID);
                        assertThat(e.issues().getFirst().reasonArgs()).containsExactly(bad.expected().name(),
                                Long.toString(bad.expectedLine()));
                    });
            verify(steps).fail(st, bad.expected(), bad.expectedLine());
        }
    }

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
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, null, chunkSha))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, new byte[0], chunkSha))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, new byte[AttachmentProperties.CHUNK_BYTES + 1], chunkSha))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, "not-hex"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_LOWER_CASE_HEX));
        assertThatThrownBy(() -> flow.receive(AUTHOR, "ing-1", 0, chunk, Sha256.ofText("wrong").hex()))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CHUNK_HASH_MISMATCH));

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
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));
    }

    @Test
    void testIngestReaperRoomFlowsAndChunkStoreCoverGuards() throws Exception {
        TestIngestSteps steps = mock(TestIngestSteps.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestSyncService publisher = mock(TestSyncService.class);
        TestIngestRepository.Ingest mIngest = ingest("ing-m", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, 10, Sha256.ofText("m").hex(), CI_AUTHOR.value(), NOW.plusSeconds(60));

        TestIngestReaper reaper = new TestIngestReaper(steps, store, TestIngestProperties.defaults(), CLOCK);
        when(steps.due(NOW, TestIngestReaper.BATCH)).thenReturn(List.of(mIngest));
        when(steps.fence("ing-m", NOW)).thenReturn(false);
        when(store.list()).thenReturn(List.of());
        assertThat(reaper.reap()).isZero();
        verify(steps, never()).purge("ing-m");

        TestIngestRepository roomIngests = mock(TestIngestRepository.class);
        UploadStagingRepository gateRow = mock(UploadStagingRepository.class);
        TestIngestRoom room = new TestIngestRoom(roomIngests, gateRow, TestIngestProperties.defaults(), CLOCK);
        when(roomIngests.stagedInProject("P1", NOW)).thenReturn(0);
        when(roomIngests.stagedByAuthor(AUTHOR.value(), NOW)).thenReturn(4);
        assertThatThrownBy(() -> room.require("P1", AUTHOR.value(), 10))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_LIMIT));

        var emptyBeans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        ObjectProvider<TestManifestService> noManifest = emptyBeans.getBeanProvider(TestManifestService.class);
        TestSyncFlow syncFlow = new TestSyncFlow(publisher, noManifest);
        TestSyncResult expectedSync = mock(TestSyncResult.class);
        TestSyncCommand badWithUpload = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "MANIFEST_NDJSON"), "ing-1", null, "r");
        TestSyncCommand ciSyncCmd = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, null, "ing-m", null, "r");
        when(publisher.sync("a", badWithUpload)).thenReturn(expectedSync);
        assertThat(syncFlow.sync("a", badWithUpload)).isSameAs(expectedSync);
        assertThatThrownBy(() -> syncFlow.sync("a", ciSyncCmd))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF));

        ObjectProvider<TestIngestService> noIngest = emptyBeans.getBeanProvider(TestIngestService.class);
        TestResultsFlow resultsFlow = new TestResultsFlow(publisher, noIngest);
        TestResultsResult expectedRes = mock(TestResultsResult.class);
        TestResultsCommand badResUp = new TestResultsCommand("op", "P1", "M1", null, null, null, null,
                new TestResultsCommand.UploadInput(10L, Sha256.ofText("x").hex(), "TEST_NDJSON"), "ing-1", "r");
        when(publisher.results("a", badResUp)).thenReturn(expectedRes);
        assertThat(resultsFlow.record("a", badResUp)).isSameAs(expectedRes);

        AttachmentStore attStore = mock(AttachmentStore.class);
        AttachmentStore subStore = mock(AttachmentStore.class);
        when(attStore.folder(TestIngestStore.FOLDER)).thenReturn(subStore);
        doAnswer(inv -> {
            OutputStream out = inv.getArgument(2);
            out.write(new byte[] { 'A', 'B' });
            return null;
        }).when(subStore).stream(eq(StorageKey.of("b".repeat(32))), eq("k1"), any());
        TestIngestStore realIngestStore = new TestIngestStore(attStore, mock(AttachmentKeys.class), mock(StorageKeys.class));
        try (InputStream in = realIngestStore.open(List.of(new TestIngestStore.Stored("b".repeat(32), "k1")))) {
            assertThat(in.read(new byte[4], 0, 0)).isZero();
            assertThat(in.read()).isEqualTo('A');
            assertThat(in.read()).isEqualTo('B');
            assertThat(in.read()).isEqualTo(-1);
        }
    }

    @Test
    void testManifestServiceFailsStagedFileOnContentRejectionsAndPreservesCallerErrors() {
        byte[] manifestBytes = (HEADER
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a.b\",\"title\":\"T\",\"purpose\":\"P\"}\n")
                .getBytes(StandardCharsets.UTF_8);
        TestIngestRepository.Ingest mIngest = ingest("ing-mf", null, TestIngestFormat.MANIFEST_NDJSON,
                TestIngestState.STAGED, manifestBytes.length, Sha256.ofBytes(manifestBytes).hex(), AUTHOR.value(),
                NOW.plusSeconds(60));
        TestIngestSteps.ManifestStart start = new TestIngestSteps.ManifestStart(AUTHOR, mIngest);
        TestIngestSteps.ManifestStart ciStart = new TestIngestSteps.ManifestStart(CI_AUTHOR, mIngest);
        TestSyncCommand cmd = new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null, null, "ing-mf",
                null, "r");

        // 1. ValidationException on cases[0].kind, TEST_CASE_UNMET_PROTECTED, and TEST_SCOPE_REDUCED -> failManifest(BAD_FIELD)
        for (ValidationException ex : List.of(
                ValidationException.invalid("cases[0].kind", ValidationReason.NOT_AN_EDITABLE_FIELD_OF, "test_case"),
                ValidationException.invalid("unlink_missing", ValidationReason.TEST_CASE_UNMET_PROTECTED, "c1"),
                ValidationException.invalid("cases", ValidationReason.TEST_SCOPE_REDUCED, "c1"))) {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(manifestBytes));
            when(publisher.sync(eq("actor"), any())).thenThrow(ex);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.sync("actor", cmd)).isSameAs(ex);
            verify(steps).failManifest(start, IngestProblem.BAD_FIELD, 0);
        }

        // 2. Non-content ValidationException (caller argument) -> must NOT failManifest
        {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(manifestBytes));
            ValidationException callerErr = ValidationException.invalid("milestone_id", ValidationReason.REQUIRED);
            when(publisher.sync(eq("actor"), any())).thenThrow(callerErr);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.sync("actor", cmd)).isSameAs(callerErr);
            verify(steps, never()).failManifest(any(), any(), anyLong());
        }

        // 3. ConflictCode.DUPLICATE_KEY -> failManifest(KEY_TWICE); other ConflictCode -> must NOT failManifest
        {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(manifestBytes));
            ConflictException dup = new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("a.b"));
            when(publisher.sync(eq("actor"), any())).thenThrow(dup);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.sync("actor", cmd)).isSameAs(dup);
            verify(steps).failManifest(start, IngestProblem.KEY_TWICE, 0);
        }
        {
            TestIngestSteps steps = mock(TestIngestSteps.class);
            TestIngestStore store = mock(TestIngestStore.class);
            TestSyncService publisher = mock(TestSyncService.class);
            when(steps.startManifest("actor", "op", ProjectId.of("P1"), "ing-mf")).thenReturn(start);
            when(steps.chunks("ing-mf")).thenReturn(List.of());
            when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(manifestBytes));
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
            when(store.open(any())).thenAnswer(inv -> new ByteArrayInputStream(manifestBytes));
            ValidationException kindMismatch = ValidationException.invalid("cases[0].kind",
                    ValidationReason.NOT_AN_EDITABLE_FIELD_OF, "test_case");
            when(publisher.syncAsCi(eq(CI_CALLER), any())).thenThrow(kindMismatch);
            TestManifestService svc = new TestManifestService(steps, store, publisher);
            assertThatThrownBy(() -> svc.syncAsCi(CI_CALLER, cmd)).isSameAs(kindMismatch);
            verify(steps).failManifest(ciStart, IngestProblem.BAD_FIELD, 0);
        }
    }
}
