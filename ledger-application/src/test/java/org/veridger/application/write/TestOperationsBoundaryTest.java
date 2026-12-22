// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Sha256;

class TestOperationsBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");
    private static final AuthorId REVIEWER = AuthorId.of("codex:reviewer-b");
    private static final String SHA = Sha256.ofText("payload").hex();

    private static WriteContext ctx(AuthorId author, Channel channel) {
        return new WriteContext(new GateSession(author, channel), Reason.of("valid boundary test reason"),
                OperationKey.parse(UUID.randomUUID().toString()));
    }

    private static Project project() {
        Project p = mock(Project.class);
        when(p.id()).thenReturn(ProjectId.of("P1"));
        when(p.code()).thenReturn(ProjectCode.of("ACME"));
        return p;
    }

    private static TestCaseRepository.Case tc(String id, @Nullable String testRef, TestCaseState state) {
        return new TestCaseRepository.Case(id, "P1", "UNIT", 1L, 1L, "Title " + id, "Purpose " + id, null, null, null,
                TestCasePriority.P2, testRef, testRef == null ? null : Sha256.ofText(testRef).hex(),
                testRef == null ? "title:" + id : Sha256.ofText(testRef).hex(), "junit5", null, null, null, state, 1L,
                AUTHOR.value(), NOW, AUTHOR.value(), NOW);
    }

    /** The case pkg.A.t1() with the tags given. */
    private static CaseInput caseInput(List<String> tags) {
        return new CaseInput("UNIT", "pkg.A.t1()", "Title", "Purpose", null, null, null, null, null, null, tags, false);
    }

    private static void assertValidation(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String path,
            ValidationReason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ValidationException.class, e -> {
            assertThat(e.issues().getFirst().path()).isEqualTo(path);
            assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
        });
    }

    @Test
    void testResultsOperationCoversUploadEntriesBeginReplayReopenAndPublishIngestErrors() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        java.util.concurrent.atomic.AtomicReference<@Nullable TestIngestStore> storeRef = new java.util.concurrent.atomic.AtomicReference<>();
        ObjectProvider<TestIngestStore> store = new ObjectProvider<>() {
            @Override
            public @Nullable TestIngestStore getIfAvailable() {
                return storeRef.get();
            }

            @Override
            public @Nullable TestIngestStore getIfUnique() {
                return storeRef.get();
            }
        };
        TestIngestRoom room = mock(TestIngestRoom.class);
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);

        TestResultsOperation op = new TestResultsOperation(gate, receipts, rows, ids, milestones, cases, runs,
                milestonePin, standings, history, CLOCK, ingests, store, TestIngestProperties.defaults(), room, ackGate,
                new TestResultRows(cases));

        // Static upload() validation bounds.
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(null, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(0L, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(IngestLimits.MAX_FILE_BYTES + 1, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(10L, null, "JUNIT_XML")),
                "upload.sha256", ValidationReason.REQUIRED);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(10L, "not-sha", "JUNIT_XML")),
                "upload.sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX);

        // source() covers CI, OAUTH, and LOCAL.
        assertThat(TestResultsOperation.source(AuthorId.of("ci:tok-1"))).isEqualTo(TestRunSource.CI);
        assertThat(TestResultsOperation.source(AuthorId.of(AuthorId.OAUTH_PREFIX + "sub-1"))).isEqualTo(TestRunSource.OAUTH);
        assertThat(TestResultsOperation.source(AUTHOR)).isEqualTo(TestRunSource.LOCAL);

        // prepare() entries validation: empty, > MAX_RESULTS, null item, bad attempts, negative duration, caseId vs testRef.
        assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, List.of(), "r")),
                "results", ValidationReason.MUST_HOLD_ITEMS);
        List<ResultInput> tooMany = Collections.nCopies(TestResultsOperation.MAX_RESULTS + 1,
                new ResultInput(null, "k", "PASS", false, 1, 1L, null));
        assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, tooMany, "r")),
                "results", ValidationReason.MUST_HOLD_ITEMS);
        assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null,
                Collections.singletonList(null), "r")),
                "results[0]", ValidationReason.REQUIRED);
        record BadResult(ResultInput input, String path, ValidationReason reason) {
        }
        for (BadResult bad : List.of(
                new BadResult(new ResultInput(null, "k", "PASS", false, 0, 1L, null),
                        "results[0].attempts", ValidationReason.OUT_OF_RANGE),
                new BadResult(new ResultInput(null, "k", "PASS", false, 101, 1L, null),
                        "results[0].attempts", ValidationReason.OUT_OF_RANGE),
                new BadResult(new ResultInput(null, "k", "PASS", true, 1, 1L, null),
                        "results[0].attempts", ValidationReason.OUT_OF_RANGE),
                new BadResult(new ResultInput(null, "k", "PASS", false, 1, -1L, null),
                        "results[0].duration_ms", ValidationReason.OUT_OF_RANGE))) {
            assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null,
                    List.of(bad.input()), "r")), bad.path(), bad.reason());
        }
        // a result names its case by case_id or by test_ref, never both and never neither: the rule of a file of results
        for (ResultInput twoWays : List.of(new ResultInput("ACME-TC-UNIT-0001", "pkg.A.t1()", "PASS", false, 1, 1L, null),
                new ResultInput(null, "  ", "PASS", false, 1, 1L, null))) {
            assertThatThrownBy(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null,
                    List.of(twoWays), "r"))).isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason())
                                    .isEqualTo(ValidationReason.MUST_BE_EXACTLY_ONE_OF));
        }

        // Valid prepare with caseId + blank caseId fallback to testRef + flaky null attempts -> defaults to 2.
        Project proj = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(proj);
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(runs.ensureSummary("P1", "M1")).thenReturn(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 0, 0L, 0L));
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.empty());
        var prepByCaseId = op.prepare(new TestResultsCommand("op", "P1", "M1", null, "rk-1", null,
                List.of(new ResultInput("ACME-TC-UNIT-0001", null, "PASS", true, null, 5L, null),
                        new ResultInput("   ", "pkg.A.t1()", "PASS", false, 1, 5L, null)), "r"));

        // Empty milestone -> TEST_MILESTONE_EMPTY.
        when(cases.milestoneLinks("P1", "M1")).thenReturn(Map.of());
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_MILESTONE_EMPTY));

        // Non-empty milestone, but reported case not linked -> TEST_CASE_NOT_IN_MILESTONE.
        when(cases.milestoneLinks("P1", "M1")).thenReturn(Map.of("ACME-TC-UNIT-0099",
                new TestCaseRepository.MilestoneLink("P1", "ACME-TC-UNIT-0099", "M1", false, 0L, AUTHOR.value(), NOW)));
        when(cases.casesByRefHash(eq("P1"), any())).thenReturn(Map.of());
        when(cases.cases(any())).thenReturn(Map.of());
        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any())).thenReturn(Map.of());
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.TEST_CASE_NOT_IN_MILESTONE));

        // execute() runKey reused across a different milestone -> TEST_RUN_KEY_REUSED.
        TestRunRepository.Run otherMsRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M2", 1,
                "rk-1", "any", null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.of(otherMsRun));
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED));

        // A published run of the same milestone whose stored digest is not the one of these results is a spent run key.
        TestRunRepository.Run otherDigest = new TestRunRepository.Run("ACME-TR-0003", "P1", "M1", 3,
                "rk-1", SHA, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.of(otherDigest));
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED));

        // begin() edge cases: store available, wrong milestone reuse, PURGED on PUBLISHED replay vs PURGED on OPEN refusal, reopen() race.
        storeRef.set(mock(TestIngestStore.class));
        UploadInput upInput = new UploadInput(20L, SHA, "TEST_NDJSON");
        String upDigest = TestResultsOperation.uploadDigest(new TestResultsOperation.Upload(20L, Sha256.of(SHA),
                TestIngestFormat.TEST_NDJSON), null);
        var prepBegin = op.prepare(new TestResultsCommand("op", "P1", "M1", null, "rk-up", null, null, upInput, null, "r"));

        // Reused runKey on different milestone -> TEST_RUN_KEY_REUSED.
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(otherMsRun));
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED));

        // PUBLISHED run with PURGED ingest & sameFile -> replayed cleanly!
        TestRunRepository.Run pubSame = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 2L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        TestIngestRepository.Ingest purgedFile = new TestIngestRepository.Ingest("ing-p", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.PURGED, null, null, AUTHOR.value(), NOW, NOW);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(pubSame));
        when(ingests.ofRun("ACME-TR-0002")).thenReturn(Optional.of(purgedFile));
        when(standings.of("P1", "M1")).thenReturn(Map.of());
        when(room.answer(purgedFile)).thenReturn(new WriteResult.TestResultsResult.Upload("ing-p", 20L, SHA,
                "TEST_NDJSON", 20L, "PURGED", null));
        assertThat(prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)).replayed()).isTrue();

        // OPEN run with PURGED ingest -> refused as TEST_RUN_KEY_REUSED!
        TestRunRepository.Run openSame = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED));

        // FAILED_IMPORT with 0 shards where runs.reopen returns false -> IllegalStateException.
        TestRunRepository.Run failedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(failedRun));
        when(runs.shards("ACME-TR-0002")).thenReturn(0);
        when(runs.reopen(failedRun, upDigest, null)).thenReturn(false);
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the run changed under its project lock: ACME-TR-0002");

        // publishIngest errors: OPEN+STAGED, SEALED+FAILED, SEALED missing shards.
        var prepPub = op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-pub", "r"));
        TestIngestRepository.Ingest stagedPub = new TestIngestRepository.Ingest("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.STAGED, null, null, AUTHOR.value(), NOW, NOW);
        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        TestRunRepository.Run sealedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 2, TestRunState.SEALED, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        TestIngestRepository.Ingest failedIng = new TestIngestRepository.Ingest("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.FAILED, 1L, "BAD", AUTHOR.value(), NOW, NOW);
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(sealedRun));
        when(ingests.find("ing-pub")).thenReturn(Optional.of(failedIng));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.shards("ACME-TR-0002")).thenReturn(1);
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a sealed run lacks shards: ACME-TR-0002");
    }

    @Test
    void testWaiverOperationCoversAllRequestWithdrawAndGuardBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestWaiverOperation op = new TestWaiverOperation(gate, receipts, rows, milestones, cases, waivers, history, CLOCK);

        String validUuid = UUID.randomUUID().toString();
        // prepare() rejections for REQUEST and WITHDRAW.
        record BadWaiver(TestWaiverCommand cmd, String path, ValidationReason reason) {
        }
        List<BadWaiver> badCommands = List.of(
                new BadWaiver(new TestWaiverCommand("op", "P1", null, "M1", null, null, "k", "FLAKY", null, null, "r"),
                        "action", ValidationReason.UNKNOWN_VALUE),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, null, null, "FLAKY", null, null, "r"),
                        "case_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", "k", "FLAKY", null, null, "r"),
                        "case_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", null, "FLAKY", validUuid, null, "r"),
                        "waiver_id", ValidationReason.EXISTS_ONLY_FOR),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", null, "FLAKY", null, 0L, "r"),
                        "expected_version", ValidationReason.EXISTS_ONLY_FOR),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", null, null, null, null, "r"),
                        "kind", ValidationReason.REQUIRED),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", null, "   ", null, null, "r"),
                        "kind", ValidationReason.REQUIRED),
                new BadWaiver(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", null, "FLAKY", null, null, "   "),
                        "reason", ValidationReason.REQUIRED),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, null, 0L, "r"),
                        "waiver_id", ValidationReason.REQUIRED),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, "   ", 0L, "r"),
                        "waiver_id", ValidationReason.REQUIRED),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, "not-a-uuid", 0L, "r"),
                        "waiver_id", ValidationReason.MUST_BE_UUID),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, validUuid, null, "r"),
                        "expected_version", ValidationReason.REQUIRED),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, "ACME-TC-UNIT-0001", null, null, validUuid, 0L, "r"),
                        "case_id", ValidationReason.EXISTS_ONLY_FOR),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, "k", null, validUuid, 0L, "r"),
                        "test_ref", ValidationReason.EXISTS_ONLY_FOR),
                new BadWaiver(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, "FLAKY", validUuid, 0L, "r"),
                        "kind", ValidationReason.EXISTS_ONLY_FOR));
        for (BadWaiver bad : badCommands) {
            assertValidation(() -> op.prepare(bad.cmd()), bad.path(), bad.reason());
        }

        // ask() by caseId: missing case, unlinked case, disabled member, standing waiver.
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        var askById = op.prepare(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-UNIT-0001", null,
                "FLAKY", null, null, "flaky in ci"));
        when(cases.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("test_case", "ACME-TC-UNIT-0001");
                });

        TestCaseRepository.Case kase = tc("ACME-TC-UNIT-0001", "pkg.A.t1()", TestCaseState.ACTIVE);
        when(cases.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(Optional.of(kase));
        when(cases.findMilestoneLink("P1", "ACME-TC-UNIT-0001", "M1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.TEST_CASE_NOT_IN_MILESTONE));

        when(cases.findMilestoneLink("P1", "ACME-TC-UNIT-0001", "M1")).thenReturn(Optional.of(
                new TestCaseRepository.MilestoneLink("P1", "ACME-TC-UNIT-0001", "M1", true, 0L, AUTHOR.value(), NOW)));
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.TEST_CASE_NOT_IN_MILESTONE));

        when(cases.findMilestoneLink("P1", "ACME-TC-UNIT-0001", "M1")).thenReturn(Optional.of(
                new TestCaseRepository.MilestoneLink("P1", "ACME-TC-UNIT-0001", "M1", false, 0L, AUTHOR.value(), NOW)));
        TestWaiverRepository.Waiver approved = new TestWaiverRepository.Waiver(validUuid, "P1", "M1", "ACME-TC-UNIT-0001",
                TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW,
                REVIEWER.value(), NOW, "ok", 1L);
        when(waivers.standing("P1", "M1", "ACME-TC-UNIT-0001")).thenReturn(Optional.of(approved));
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_WAIVER_STANDING));

        // withdraw() errors: invalid UUID preserves IllegalArgumentException cause, non-REQUESTED state, and decide() version conflict.
        assertThatThrownBy(() -> op.prepare(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null,
                "not-a-uuid", 0L, "cancel")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("waiver_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_UUID);
                })
                .hasCauseInstanceOf(IllegalArgumentException.class);
        var withdrawPrep = op.prepare(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null,
                validUuid, 0L, "cancel"));
        when(waivers.find(validUuid)).thenReturn(Optional.of(approved));
        assertThatThrownBy(() -> withdrawPrep.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_WAIVER_NOT_REQUESTED));

        TestWaiverRepository.Waiver requested = new TestWaiverRepository.Waiver(validUuid, "P1", "M1", "ACME-TC-UNIT-0001",
                TestWaiverKind.FLAKY, "r", TestWaiverState.REQUESTED, AUTHOR.value(), NOW,
                null, null, null, 0L);
        when(waivers.find(validUuid)).thenReturn(Optional.of(requested));
        when(waivers.decide(validUuid, 0L, TestWaiverState.WITHDRAWN, AUTHOR.value(), NOW, "cancel")).thenReturn(false);
        assertThatThrownBy(() -> withdrawPrep.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
    }

    @Test
    void testScopeOperationAndTestScopesCoverAllValidationSelectorLimitMilestoneAndReductionBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        TestMilestones milestones = mock(TestMilestones.class);
        MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestScopes scoping = mock(TestScopes.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestGate testGate = mock(TestGate.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestScopeOperation op = new TestScopeOperation(gate, receipts, rows, milestones, milestoneRows, scopes,
                scoping, runs, milestonePin, standings, testGate, history, CLOCK);

        // prepare() & owner() validation errors.
        record BadScope(TestScopeCommand cmd, String path, ValidationReason reason) {
        }
        List<BadScope> badScopeCmds = List.of(
                new BadScope(new TestScopeCommand("op", "P1", null, "ACME-I-0001", "add", null, null, null, "KEY", "a", null, null),
                        "entity", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "   ", "ACME-I-0001", "add", null, null, null, "KEY", "a", null, null),
                        "entity", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", null, "add", null, null, null, "KEY", "a", null, null),
                        "id", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "   ", "add", null, null, null, "KEY", "a", null, null),
                        "id", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", null, null, null, null, "KEY", "a", null, null),
                        "action", ValidationReason.UNKNOWN_VALUE),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "KEY", "a", 1, null),
                        "selector_no", ValidationReason.EXISTS_ONLY_FOR),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, null, "a", null, null),
                        "kind", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "   ", "a", null, null),
                        "kind", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "KEY", "a".repeat(1001), null, null),
                        "pattern", ValidationReason.MUST_BE_AT_MOST_CHARS),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, null, null),
                        "selector_no", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, 0, null),
                        "selector_no", ValidationReason.MUST_BE_POSITIVE),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, "p", 1, null),
                        "pattern", ValidationReason.EXISTS_ONLY_FOR),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, "KEY", null, 1, null),
                        "kind", ValidationReason.EXISTS_ONLY_FOR),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, "INCLUDE", null, null, 1, null),
                        "mode", ValidationReason.EXISTS_ONLY_FOR));
        for (BadScope bad : badScopeCmds) {
            assertValidation(() -> op.prepare(bad.cmd()), bad.path(), bad.reason());
        }

        // Wrong project -> TARGET_IN_OTHER_PROJECT.
        Issue otherProjIssue = mock(Issue.class);
        when(otherProjIssue.projectId()).thenReturn(ProjectId.of("P2"));
        when(rows.issue(IssueId.of("ACME-I-0001"))).thenReturn(otherProjIssue);
        var addCmd = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", "M1", null,
                "   ", "PREFIX", "pkg.", null, null));
        assertThatThrownBy(() -> addCmd.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TARGET_IN_OTHER_PROJECT));

        // Same project, milestone checks: named milestone not accepting work -> MILESTONE_NOT_ACTIVE;
        // mismatched milestone with existing selector -> TEST_SCOPE_MILESTONE; MAX_SELECTORS reached -> MUST_HOLD_ITEMS.
        Issue sameProjIssue = mock(Issue.class);
        when(sameProjIssue.projectId()).thenReturn(ProjectId.of("P1"));
        when(rows.issue(IssueId.of("ACME-I-0001"))).thenReturn(sameProjIssue);
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0001");
        when(milestones.milestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of(
                new MilestoneRepository.Stored("M1", "1.0", null, MilestoneStatus.CLOSED, 1)));
        when(scopes.selectors(owner)).thenReturn(List.of());
        assertThatThrownBy(() -> addCmd.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_ACTIVE));

        // Existing selectors belong to M2 while command names M1 -> TEST_SCOPE_MILESTONE.
        TestScopeRepository.Selector existingSel = new TestScopeRepository.Selector("P1", "ISSUE", "ACME-I-0001", 1,
                "M2", TestSelectorMode.INCLUDE, TestPatternKind.PREFIX, "pkg.", AUTHOR.value(), NOW);
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of(
                new MilestoneRepository.Stored("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));
        when(scopes.selectors(owner)).thenReturn(List.of(existingSel));
        assertThatThrownBy(() -> addCmd.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE));

        // MAX_SELECTORS (50) reached -> MUST_HOLD_ITEMS.
        List<TestScopeRepository.Selector> fifty = Collections.nCopies(TestScopeOperation.MAX_SELECTORS,
                new TestScopeRepository.Selector("P1", "ISSUE", "ACME-I-0001", 1, "M1",
                        TestSelectorMode.INCLUDE, TestPatternKind.PREFIX, "pkg.", AUTHOR.value(), NOW));
        when(scopes.selectors(owner)).thenReturn(fifty);
        assertThatThrownBy(() -> addCmd.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS));

        // REMOVE nonexistent selector -> NOT_FOUND.
        when(scopes.selectors(owner)).thenReturn(List.of());
        var rmMissing = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", "M1", null,
                null, null, null, 99, null));
        assertThatThrownBy(() -> rmMissing.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("test_selector", "ACME-I-0001#99");
                });

        // No milestone on item and none named -> TEST_SCOPE_MILESTONE with "-".
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of());
        var noMs = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null,
                null, "PREFIX", "pkg.", null, null));
        assertThatThrownBy(() -> noMs.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE));

        // TestScopes unit coverage: select empty, matchesSingle, checkMilestoneReduction, checkSingleCaseReduction, updateCaseInMilestone.
        TestCaseRepository realCases = mock(TestCaseRepository.class);
        TestScopeRepository realScopes = mock(TestScopeRepository.class);
        EntityLookupRepository realLookup = mock(EntityLookupRepository.class);
        TestScopes ts = new TestScopes(realCases, realScopes, realLookup, testGate, standings);

        TestCaseRepository.Case activeC1 = tc("ACME-TC-UNIT-0001", "pkg.A.t1()", TestCaseState.ACTIVE);
        TestCaseRepository.Case retiredC2 = tc("ACME-TC-UNIT-0002", "pkg.A.t2()", TestCaseState.RETIRED);
        TestSelector prefixRule = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.PREFIX, "pkg.");
        assertThat(ts.select(List.of(), List.of(activeC1))).isEmpty();
        assertThat(ts.select(List.of(prefixRule), List.of())).isEmpty();
        assertThat(TestScopes.matchesSingle(List.of(prefixRule), retiredC2)).isFalse();
        assertThat(TestScopes.matchesSingle(List.of(prefixRule), activeC1)).isTrue();

        TestScopeRepository.Owner closedOwner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0002");
        TestScopeRepository.Owner emptyBeforeOwner = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(realScopes.selectorsOfMilestone("P1", "M1")).thenReturn(Map.of(
                closedOwner, List.of(existingSel),
                emptyBeforeOwner, List.of(existingSel)));
        when(realScopes.membersOfMilestone("M1")).thenReturn(Map.of(closedOwner, Set.of("ACME-TC-UNIT-0001")));
        when(realLookup.findAny(any())).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE,
                        new EntityLookupRepository.Found("ACME-I-0002", "P1", "VERIFIED", 0L, null)),
                new EntityLookupRepository.TypedFound(HistoryEntity.TASK,
                        new EntityLookupRepository.Found("ACME-T-0001", "P1", "ACTIVE", 0L, null)),
                new EntityLookupRepository.TypedFound(HistoryEntity.SPEC,
                        new EntityLookupRepository.Found("ACME-S-0001", "P1", "ACTIVE", 0L, null))));
        assertThat(ts.checkMilestoneReduction("P1", "M1", List.of(), Map.of()).blocks()).isFalse();

        // Open task losing an unmet case blocks checkSingleCaseReduction even when beforeCount >= 2;
        // losing a satisfied (MET) case does not block when beforeCount >= 2, but blocks when beforeCount == 1.
        when(realScopes.ownersOfCaseInMilestone("P1", "M1", "ACME-TC-UNIT-0001")).thenReturn(List.of(emptyBeforeOwner));
        when(realScopes.memberCount(emptyBeforeOwner)).thenReturn(2);
        TestScopes.ScopeReduction failFromTwo = ts.checkSingleCaseReduction("P1", "M1", activeC1, false, TestStanding.FAIL);
        assertThat(failFromTwo.blocks()).isTrue();
        assertThat(failFromTwo.unmetLost()).isEqualTo(1);
        assertThat(failFromTwo.beforeSize()).isEqualTo(2);
        assertThat(failFromTwo.afterSize()).isEqualTo(1);
        TestScopes.ScopeReduction notRunFromTwo = ts.checkSingleCaseReduction("P1", "M1", activeC1, false, TestStanding.NOT_RUN);
        assertThat(notRunFromTwo.blocks()).isTrue();
        assertThat(notRunFromTwo.unmetLost()).isEqualTo(1);
        assertThat(ts.checkSingleCaseReduction("P1", "M1", activeC1, false, TestStanding.MET).blocks()).isFalse();

        when(realScopes.memberCount(emptyBeforeOwner)).thenReturn(1);
        assertThat(ts.checkSingleCaseReduction("P1", "M1", activeC1, false, TestStanding.MET).blocks()).isTrue();
        assertThat(ts.checkSingleCaseReduction("P1", "M1", activeC1, false, TestStanding.FAIL).blocks()).isTrue();

        // updateCaseInMilestone adds when active & enabled & matching, removes when disabled.
        ts.updateCaseInMilestone("P1", "M1", activeC1, true);
        verify(realScopes).addMember(emptyBeforeOwner, "P1", "M1", "ACME-TC-UNIT-0001");
        ts.updateCaseInMilestone("P1", "M1", activeC1, false);
        verify(realScopes).removeMember(emptyBeforeOwner, "ACME-TC-UNIT-0001");
    }

    @Test
    void testSyncAndTestReviewOperationsCoverValidationConsoleAndGateBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        ProjectAttributeService attrSvc = mock(ProjectAttributeService.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        ObjectProvider<TestIngestStore> store = new org.springframework.beans.factory.support.StaticListableBeanFactory()
                .getBeanProvider(TestIngestStore.class);
        TestIngestRoom room = mock(TestIngestRoom.class);

        TestSyncOperation syncOp = new TestSyncOperation(gate, receipts, rows, ids, codes, attrSvc, milestones, cases,
                runs, waivers, milestonePin, standings, scopes, history, CLOCK, ingests, store,
                TestIngestProperties.defaults(), room);

        // 1. TestSyncOperation prepare & helper bounds.
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, null,
                null, null, "ing-1", null, "r")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the cases of a manifest file are read before sync");
        assertValidation(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                List.of(), null, null, "r")), "cases", ValidationReason.MUST_HOLD_ITEMS);
        assertValidation(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                Collections.singletonList(null), null, null, "r")), "cases[0]", ValidationReason.REQUIRED);
        List<CaseInput> oneCase = List.of(caseInput(List.of()));
        List<RenameInput> tooManyRenames = Collections.nCopies(TestSyncOperation.MAX_RENAMES + 1,
                new RenameInput("old", "pkg.A.t1()"));
        assertValidation(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                oneCase, tooManyRenames, null, "r")), "renames", ValidationReason.MUST_HOLD_ITEMS);
        assertValidation(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                oneCase, Collections.singletonList(null), null, "r")), "renames[0]", ValidationReason.REQUIRED);
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, oneCase,
                List.of(new RenameInput("old", "pkg.A.t1()"), new RenameInput("old", "pkg.A.t1()")), null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("renames[1].from");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE);
                });
        // the runs of a parameterized test folded into one case: two old keys may name the same new key
        assertThatCode(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, oneCase,
                List.of(new RenameInput("old1", "pkg.A.t1()"), new RenameInput("old2", "pkg.A.t1()")), null, "r")))
                .doesNotThrowAnyException();
        // an old key is compared after NFC normalization: its composed and decomposed forms are the same key
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, oneCase,
                List.of(new RenameInput("pkg.café()", "pkg.A.t1()"), new RenameInput("pkg.cafe\u0301()", "pkg.A.t1()")),
                null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("renames[1].from");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE);
                });
        assertValidation(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                List.of(caseInput(List.of("a,b"))), null, null, "r")), "cases[0].tags[0]", ValidationReason.MUST_MATCH);
        assertValidation(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null,
                List.of(caseInput(List.of("t".repeat(1001)))), null, null, "r")), "cases[0].tags",
                ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertValidation(() -> TestSyncOperation.limited("source_ref", "x".repeat(5), 3),
                "source_ref", ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(TestSyncOperation.limited("source_ref", "   ", 10)).isNull();

        // unlink_missing without milestone -> EXISTS_ONLY_FOR.
        Project proj = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(proj);
        when(milestones.activeMilestones("P1", null, null, null, null)).thenReturn(List.of());
        var prepUnlinkNoMs = syncOp.prepare(new TestSyncCommand("op", "P1", null, null, null, null, true,
                oneCase, null, null, "r"));
        assertThatThrownBy(() -> prepUnlinkNoMs.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        // stage() with store unavailable -> TEST_INGEST_OFF.
        var prepStage = syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null,
                new UploadInput(10L, SHA, null), null, null, "r"));
        assertThatThrownBy(() -> prepStage.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF));

        // fromFile() with FAILED state -> TEST_INGEST_STATE; expired -> ARTIFACT_EXPIRED.
        var prepFromFile = syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, null, null,
                null, "ing-f", null, "r", oneCase));
        when(ingests.find("ing-f")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-f", "P1", "M1", null,
                SHA, 10L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.FAILED, 1L, "BAD", AUTHOR.value(),
                NOW, NOW.plusSeconds(60))));
        assertThatThrownBy(() -> prepFromFile.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        when(ingests.find("ing-f")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-f", "P1", "M1", null,
                SHA, 10L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null, null, AUTHOR.value(),
                NOW, NOW.minusSeconds(1))));
        assertThatThrownBy(() -> prepFromFile.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        // 2. TestReviewOperation: handles(), decision() rejections, channel trust error, waiver inactive/version conflicts.
        TestReviewOperation reviewOp = new TestReviewOperation(gate, receipts, rows, milestones, cases, waivers, runs,
                milestonePin, standings, history, CLOCK);
        assertThat(TestReviewOperation.handles(null)).isFalse();
        assertThat(TestReviewOperation.handles("TEST_PLAN")).isFalse();
        assertThat(TestReviewOperation.handles("TEST_WAIVER")).isTrue();

        String wUuid = UUID.randomUUID().toString();
        assertThatThrownBy(() -> reviewOp.prepare(
                new TransitionCommand("op", "test_waiver", "not-uuid", 0L, "APPROVED", "r", null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_UUID);
                })
                .hasCauseInstanceOf(IllegalArgumentException.class);
        record BadReview(TransitionCommand cmd, String path, ValidationReason reason) {
        }
        for (BadReview bad : List.of(
                new BadReview(new TransitionCommand("op", null, wUuid, 0L, "APPROVED", "r", null, null, null),
                        "entity", ValidationReason.UNKNOWN_VALUE),
                new BadReview(new TransitionCommand("op", "issue", "ACME-I-0001", 0L, "RESOLVED", "r", null, null, null),
                        "entity", ValidationReason.UNKNOWN_VALUE),
                new BadReview(new TransitionCommand("op", "test_plan", "ACME-TP-0001", 0L, "PUBLISHED", "r", null, null, null),
                        "entity", ValidationReason.UNKNOWN_VALUE),
                new BadReview(new TransitionCommand("op", "test_waiver", null, 0L, "APPROVED", "r", null, null, null),
                        "id", ValidationReason.REQUIRED),
                new BadReview(new TransitionCommand("op", "test_waiver", "   ", 0L, "APPROVED", "r", null, null, null),
                        "id", ValidationReason.REQUIRED),
                new BadReview(new TransitionCommand("op", "test_waiver", "not-uuid", 0L, "APPROVED", "r", null, null, null),
                        "id", ValidationReason.MUST_BE_UUID),
                new BadReview(new TransitionCommand("op", "test_waiver", wUuid, null, "APPROVED", "r", null, null, null),
                        "expected_version", ValidationReason.REQUIRED),
                new BadReview(new TransitionCommand("op", "test_waiver", wUuid, 0L, null, "r", null, null, null),
                        "to", ValidationReason.REQUIRED),
                new BadReview(new TransitionCommand("op", "test_waiver", wUuid, 0L, "   ", "r", null, null, null),
                        "to", ValidationReason.REQUIRED),
                new BadReview(new TransitionCommand("op", "test_waiver", wUuid, 0L, "APPROVED", "r", null, null, "ACME-I-0001"),
                        "merged_into", ValidationReason.EXISTS_ONLY_FOR),
                new BadReview(new TransitionCommand("op", "test_waiver", wUuid, 0L, "APPROVED", "r", null, null, null, null, "waive"),
                        "verification_waived_reason", ValidationReason.EXISTS_ONLY_FOR))) {
            assertValidation(() -> reviewOp.prepare(bad.cmd()), bad.path(), bad.reason());
        }

        // Author channel cannot review waiver -> VERIFY_NEEDS_REVIEWER_LOGIN.
        var waiverBadState = reviewOp.prepare(new TransitionCommand("op", "test_waiver", wUuid, 0L, "BOGUS", "ok",
                null, null, null));
        assertThatThrownBy(() -> waiverBadState.execute().apply(ctx(REVIEWER, Channel.AUTHOR)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN));

        TestWaiverRepository.Waiver wReq = new TestWaiverRepository.Waiver(wUuid, "P1", "M1", "ACME-TC-UNIT-0001",
                TestWaiverKind.FLAKY, "r", TestWaiverState.REQUESTED, AUTHOR.value(), NOW,
                null, null, null, 0L);
        TestWaiverRepository.Waiver wApp = new TestWaiverRepository.Waiver(wUuid, "P1", "M1", "ACME-TC-UNIT-0001",
                TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW,
                REVIEWER.value(), NOW, "ok", 1L);
        when(waivers.find(wUuid)).thenReturn(Optional.of(wReq));
        assertThatThrownBy(() -> waiverBadState.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.TRANSITION_INVALID));

        var waiverApprove = reviewOp.prepare(new TransitionCommand("op", "test_waiver", wUuid, 0L, "APPROVED", "ok",
                null, null, null));
        when(waivers.find(wUuid)).thenReturn(Optional.of(wApp));
        assertThatThrownBy(() -> waiverApprove.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_WAIVER_NOT_REQUESTED));

        // Wrong expected version on waiver -> VERSION_CONFLICT.
        var waiverBadVer = reviewOp.prepare(new TransitionCommand("op", "test_waiver", wUuid, 9L, "APPROVED", "ok",
                null, null, null));
        when(waivers.find(wUuid)).thenReturn(Optional.of(wReq));
        assertThatThrownBy(() -> waiverBadVer.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // Same session approving own waiver -> SAME_SESSION.
        assertThatThrownBy(() -> waiverApprove.execute().apply(ctx(AUTHOR, Channel.REVIEWER)))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.SAME_SESSION));

        // Inactive or unlinked case -> TEST_WAIVER_CASE_INACTIVE; active & linked + decide false -> VERSION_CONFLICT.
        when(cases.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(Optional.empty());
        when(cases.findMilestoneLink("P1", "ACME-TC-UNIT-0001", "M1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> waiverApprove.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason())
                                .isEqualTo(ValidationReason.TEST_WAIVER_CASE_INACTIVE));

        when(cases.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(
                Optional.of(tc("ACME-TC-UNIT-0001", "pkg.A.t1()", TestCaseState.ACTIVE)));
        when(cases.findMilestoneLink("P1", "ACME-TC-UNIT-0001", "M1")).thenReturn(Optional.of(
                new TestCaseRepository.MilestoneLink("P1", "ACME-TC-UNIT-0001", "M1", false, 0L, AUTHOR.value(), NOW)));
        when(waivers.decide(wUuid, 0L, TestWaiverState.APPROVED, REVIEWER.value(), NOW, "ok")).thenReturn(false);
        assertThatThrownBy(() -> waiverApprove.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // 3. ConsoleTestService, ConsoleTestCaseOperation, TestMilestones, TestGate boundaries.
        TestCaseSaveOperation saveOp = mock(TestCaseSaveOperation.class);
        LinkOperation linkOp = mock(LinkOperation.class);
        MilestoneRepository msRepo = mock(MilestoneRepository.class);
        ConsoleTestCaseOperation consoleCases = new ConsoleTestCaseOperation(rows, saveOp, linkOp, milestones,
                cases, runs, milestonePin, scopes, standings, history, CLOCK);
        ConsoleTestService consoleSvc = new ConsoleTestService(reviewOp, consoleCases);
        OwnerIdentity ownerId = OwnerIdentity.of("admin");
        assertThatThrownBy(() -> consoleSvc.decideWaiver(ownerId, null, wUuid, null, 0L, "r"))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("to");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });
        assertThatThrownBy(() -> consoleSvc.decideWaiver(ownerId, "   ", wUuid, "   ", 0L, "r"))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("to");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });
        assertThatThrownBy(() -> consoleSvc.decideWaiver(ownerId, null, wUuid, "APPROVED", 0L, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("reason");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });
        assertThatThrownBy(() -> consoleSvc.decideWaiver(ownerId, "   ", wUuid, "APPROVED", 0L, "   "))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("reason");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        // ConsoleTestCaseOperation.create splits comma-only tags to null and carryOverCases rejects identical milestones.
        TestCaseSaveResult createdRes = new TestCaseSaveResult(WriteStatus.COMMITTED, "P1", "ACME-TC-MANUAL-0001",
                "MANUAL", "T1", "ACTIVE", 0L, List.of(), 1L, "owner", "owner");
        when(saveOp.runAsConsole(any())).thenReturn(createdRes);
        assertThat(consoleCases.create(ownerId, new CreateCaseCommand("P1", "MANUAL", "T1", "Purpose", null, null, null,
                null, null, null, null, " , , ", List.of(), "op-create-1")).id()).isEqualTo("ACME-TC-MANUAL-0001");
        assertValidation(() -> consoleCases.carryOverCases(ownerId, "P1", "M1", "M1", "op-carry-1"),
                "fromMilestoneId", ValidationReason.MUST_DIFFER_FROM);

        // TestMilestones requires either id or name.
        TestMilestones realMs = new TestMilestones(attrSvc, msRepo);
        assertThatThrownBy(() -> realMs.milestone("P1", "   ", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> realMs.milestone("P1", null, "   "))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));

        // TestGate: non-issue/task entity -> NOT_REQUIRED; empty members -> TESTS_INCOMPLETE + milestonePin.pin.
        TestScopeRepository gateScopes = mock(TestScopeRepository.class);
        TestMilestonePin gatePin = mock(TestMilestonePin.class);
        TestGate testGate = new TestGate(attrSvc, gateScopes, standings, gatePin, mock(VerificationRepository.class),
                mock(HistoryRepository.class), mock(TestCompletionWaiverRepository.class), CLOCK);
        assertThat(testGate.status(HistoryEntity.SPEC, "ACME-S-0001", ProjectId.of("P1")).required()).isFalse();

        ProjectAttrDef tcDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "t", "t", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        ProjectAttrDef tgDef = ProjectAttrDef.of(ProjectAttrDef.TEST_GATE, "g", "g", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 2, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(attrSvc.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(tcDef, tgDef), List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_GATE, "Y"))));
        TestScopeRepository.Owner gateOwner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0001");
        when(gateScopes.selectors(gateOwner)).thenReturn(List.of(new TestScopeRepository.Selector("P1", "ISSUE",
                "ACME-I-0001", 1, "M1", TestSelectorMode.INCLUDE, TestPatternKind.PREFIX, "pkg.", AUTHOR.value(), NOW)));
        when(gateScopes.members(gateOwner)).thenReturn(Set.of());
        assertThatThrownBy(() -> testGate.waiverOf(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE));
        verify(gatePin).pin("P1", "M1");

        // Work without a scope blocks too: it names no milestone, so none is locked, and a waiver records none.
        assertThatThrownBy(() -> testGate.waiverOf(HistoryEntity.ISSUE, "ACME-I-0002", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE);
                    assertThat(e.args()).containsExactly("issue", "ACME-I-0002", "members=0", "-");
                    assertThat(e.details()).doesNotContainKey("milestone_id");
                });
        TestGate.Status waived = Objects.requireNonNull(testGate.waiverOf(HistoryEntity.ISSUE, "ACME-I-0002",
                ProjectId.of("P1"), IssueStatus.RESOLVED, "no test covers a text change"));
        assertThat(waived.milestoneId()).isNull();
        verifyNoMoreInteractions(gatePin);

        // A milestone that is gone (the pin finds nothing to lock) fails loudly instead of silently skipping Tier 9 lock.
        LookupException gone = new LookupException(LookupCode.NOT_FOUND, List.of("milestone", "M1"));
        org.mockito.Mockito.doThrow(gone).when(gatePin).pin("P1", "M1");
        assertThatThrownBy(() -> testGate.waiverOf(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .isSameAs(gone);
        org.mockito.Mockito.doNothing().when(gatePin).pin("P1", "M1");

        assertThat(testGate.status(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1")).blocks()).isTrue();

        // TestSyncOperation throws VERSION_CONFLICT when optimistic-lock updateCase returns false.
        TestCaseRepository conflictCases = mock(TestCaseRepository.class);
        TestRunRepository conflictRuns = mock(TestRunRepository.class);
        org.veridger.database.repository.CommonCodeRepository conflictCodes = mock(
                org.veridger.database.repository.CommonCodeRepository.class);
        TestSyncOperation conflictSyncOp = new TestSyncOperation(gate, receipts, rows, ids, conflictCodes, attrSvc,
                milestones, conflictCases, conflictRuns, waivers, milestonePin, standings, scopes, history, CLOCK,
                ingests, store, TestIngestProperties.defaults(), room);
        String refHash = org.veridger.domain.value.TestCaseKey.of("pkg::c1", "test_ref").hash();
        TestCaseRepository.Case existing = new TestCaseRepository.Case("ACME-TC-UNIT-0001", "P1", "UNIT", 1L, 1L,
                "Old title", "Old purpose", null, null, null, null, "pkg::c1", refHash, refHash,
                "junit", null, null, null, TestCaseState.ACTIVE, 2L, AUTHOR.value(), NOW, AUTHOR.value(), NOW);
        Project syncProject = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(syncProject);
        when(conflictCases.casesByRefHash(eq("P1"), any())).thenReturn(Map.of(refHash, existing));
        when(conflictCases.updateCase(any(), eq(2L))).thenReturn(false);
        when(milestones.activeMilestones(eq("P1"), any(), any(), any(), any())).thenReturn(List.of());
        when(conflictCodes.catalog(org.veridger.domain.rule.CodeGroup.TEST_CASE_KIND)).thenReturn(
                new org.veridger.domain.model.CodeCatalog(org.veridger.domain.rule.CodeGroup.TEST_CASE_KIND,
                        List.of(new org.veridger.domain.model.CommonCode(
                                org.veridger.domain.rule.CodeGroup.TEST_CASE_KIND,
                                org.veridger.domain.value.CodeValue.of("UNIT"), "단위", "Unit", null, null, 1,
                                CodeState.ACTIVE, org.veridger.domain.rule.CodeDirection.CANONICAL, AuthorId.OWNER))));
        var syncPrepared = conflictSyncOp.prepare(new TestSyncCommand(UUID.randomUUID().toString(), "P1", null, null,
                null, null, false, List.of(new TestSyncCommand.CaseInput("UNIT", "pkg::c1", "New title", "New purpose",
                        null, null, null, null, "junit", null, null, false)),
                List.of(), null, "reason"));
        assertThatThrownBy(() -> syncPrepared.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
    }

    @Test
    @DisplayName("uploadDigest separates upload fields and null vs empty environment losslessly")
    void uploadDigestPreventsDelimiterCollisions() {
        TestResultsOperation.Upload ndjson = new TestResultsOperation.Upload(20L, Sha256.of(SHA),
                TestIngestFormat.TEST_NDJSON);
        TestResultsOperation.Upload junit = new TestResultsOperation.Upload(20L, Sha256.of(SHA),
                TestIngestFormat.JUNIT_XML);
        assertThat(TestResultsOperation.uploadDigest(ndjson, null))
                .isNotEqualTo(TestResultsOperation.uploadDigest(ndjson, ""));
        assertThat(TestResultsOperation.uploadDigest(ndjson, "ci\u0000extra\nenvironment\u0000v2"))
                .isNotEqualTo(TestResultsOperation.uploadDigest(ndjson, "ci\u0000extra"));
        assertThat(TestResultsOperation.uploadDigest(ndjson, "env"))
                .isNotEqualTo(TestResultsOperation.uploadDigest(junit, "env"));
    }
}
