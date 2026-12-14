// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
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
import org.veridger.application.write.ConsoleTestCaseOperation.ManualCaseCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestPlanHeadPin;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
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
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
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
import org.veridger.domain.value.TestCaseKey;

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

    @Test
    void testResultsOperationCoversUploadEntriesBeginReplayReopenAndPublishIngestErrors() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestPlanRepository plans = mock(TestPlanRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestStandings standings = mock(TestStandings.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        java.util.concurrent.atomic.AtomicReference<TestIngestStore> storeRef = new java.util.concurrent.atomic.AtomicReference<>();
        ObjectProvider<TestIngestStore> store = new ObjectProvider<>() {
            @Override
            public TestIngestStore getObject() {
                return storeRef.get();
            }

            @Override
            public TestIngestStore getObject(Object... args) {
                return storeRef.get();
            }

            @Override
            public TestIngestStore getIfAvailable() {
                return storeRef.get();
            }

            @Override
            public TestIngestStore getIfUnique() {
                return storeRef.get();
            }
        };
        TestIngestRoom room = mock(TestIngestRoom.class);
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);

        TestResultsOperation op = new TestResultsOperation(gate, receipts, rows, ids, milestones, plans, runs,
                standings, history, CLOCK, ingests, store, TestIngestProperties.defaults(), room, ackGate);

        // Static upload() validation bounds.
        assertThatThrownBy(() -> TestResultsOperation.upload(new UploadInput(null, SHA, "JUNIT_XML")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestResultsOperation.upload(new UploadInput(0L, SHA, "JUNIT_XML")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestResultsOperation.upload(new UploadInput(IngestLimits.MAX_FILE_BYTES + 1, SHA, "JUNIT_XML")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestResultsOperation.upload(new UploadInput(10L, null, "JUNIT_XML")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestResultsOperation.upload(new UploadInput(10L, "not-sha", "JUNIT_XML")))
                .isInstanceOf(ValidationException.class);

        // source() covers CI, OAUTH, and LOCAL.
        assertThat(TestResultsOperation.source(AuthorId.of("ci:tok-1"))).isEqualTo(TestRunSource.CI);
        assertThat(TestResultsOperation.source(AuthorId.of(AuthorId.OAUTH_PREFIX + "sub-1"))).isEqualTo(TestRunSource.OAUTH);
        assertThat(TestResultsOperation.source(AUTHOR)).isEqualTo(TestRunSource.LOCAL);

        // prepare() entries validation: empty, > MAX_RESULTS, null item, bad attempts, negative duration, caseId vs key.
        assertThatThrownBy(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, List.of(), "r")))
                .isInstanceOf(ValidationException.class);
        List<ResultInput> tooMany = Collections.nCopies(TestResultsOperation.MAX_RESULTS + 1,
                new ResultInput(null, "k", "PASS", false, 1, 1L, null));
        assertThatThrownBy(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, tooMany, "r")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null,
                Collections.singletonList(null), "r"))).isInstanceOf(ValidationException.class);
        for (ResultInput bad : List.of(
                new ResultInput(null, "k", "PASS", false, 0, 1L, null),
                new ResultInput(null, "k", "PASS", false, 101, 1L, null),
                new ResultInput(null, "k", "PASS", true, 1, 1L, null),
                new ResultInput(null, "k", "PASS", false, 1, -1L, null))) {
            assertThatThrownBy(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, List.of(bad), "r")))
                    .isInstanceOf(ValidationException.class);
        }

        // Valid prepare with caseId + blank caseId fallback to key + flaky null attempts -> defaults to 2.
        Project proj = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(proj);
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(plans.head("P1", "M1")).thenReturn(Optional.of(new TestPlanRepository.Head("P1", "M1", "ACME-TP-0001", 1, 1, 1)));
        when(plans.membersAmong(eq("ACME-TP-0001"), any())).thenReturn(Map.of());
        var prepByCaseId = op.prepare(new TestResultsCommand("op", "P1", "M1", null, "rk-1", null,
                List.of(new ResultInput("ACME-TC-000001", null, "PASS", true, null, 5L, null),
                        new ResultInput("   ", "pkg.A.t1()", "PASS", false, 1, 5L, null)), "r"));
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.empty());
        // Case not in plan throws TEST_CASE_NOT_IN_PLAN using caseId ref().
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_NOT_IN_PLAN));

        // execute() runKey reused across a different milestone -> TEST_RUN_KEY_REUSED.
        TestRunRepository.Run otherMsRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M2", 1, "ACME-TP-0001",
                "rk-1", "any", null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.of(otherMsRun));
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED));

        // begin() edge cases: store available, missing head, wrong milestone reuse, PURGED on PUBLISHED replay vs PURGED on OPEN refusal, reopen() race.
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
        TestRunRepository.Run pubSame = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "ACME-TP-0001",
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 2L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        TestIngestRepository.Ingest purgedFile = new TestIngestRepository.Ingest("ing-p", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "1", TestIngestState.PURGED, null, null, AUTHOR.value(), NOW, NOW);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(pubSame));
        when(ingests.ofRun("ACME-TR-0002")).thenReturn(Optional.of(purgedFile));
        when(standings.of("P1", "M1")).thenReturn(Map.of());
        when(room.answer(purgedFile)).thenReturn(new WriteResult.TestResultsResult.Upload("ing-p", 20L, SHA,
                "TEST_NDJSON", 20L, "PURGED", null));
        assertThat(prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)).replayed()).isTrue();

        // OPEN run with PURGED ingest -> refused as TEST_RUN_KEY_REUSED!
        TestRunRepository.Run openSame = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "ACME-TP-0001",
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED));

        // FAILED_IMPORT with 0 shards where runs.reopen returns false -> IllegalStateException.
        TestRunRepository.Run failedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "ACME-TP-0001",
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(failedRun));
        when(runs.shards("ACME-TR-0002")).thenReturn(0);
        when(runs.reopen(failedRun, "ACME-TP-0001", upDigest, null)).thenReturn(false);
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOf(IllegalStateException.class);

        // publishIngest errors: OPEN+STAGED, SEALED+FAILED, SEALED missing shards, stale head.
        var prepPub = op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-pub", "r"));
        TestIngestRepository.Ingest stagedPub = new TestIngestRepository.Ingest("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "1", TestIngestState.STAGED, null, null, AUTHOR.value(), NOW, NOW);
        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        TestRunRepository.Run sealedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "ACME-TP-0001",
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 2, TestRunState.SEALED, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        TestIngestRepository.Ingest failedIng = new TestIngestRepository.Ingest("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "1", TestIngestState.FAILED, 1L, "BAD", AUTHOR.value(), NOW, NOW);
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(sealedRun));
        when(ingests.find("ing-pub")).thenReturn(Optional.of(failedIng));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.shards("ACME-TR-0002")).thenReturn(1);
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOf(IllegalStateException.class);

        when(runs.shards("ACME-TR-0002")).thenReturn(2);
        when(plans.head("P1", "M1")).thenReturn(Optional.of(new TestPlanRepository.Head("P1", "M1", "ACME-TP-0009", 2, 2, 2)));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_RUN_STALE));
    }

    @Test
    void testWaiverOperationCoversAllRequestWithdrawAndGuardBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestPlanRepository plans = mock(TestPlanRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestWaiverOperation op = new TestWaiverOperation(gate, receipts, rows, milestones, plans, waivers, history, CLOCK);

        String validUuid = UUID.randomUUID().toString();
        // prepare() rejections for REQUEST and WITHDRAW.
        List<TestWaiverCommand> badCommands = List.of(
                new TestWaiverCommand("op", "P1", null, "M1", null, null, "k", "FLAKY", null, null, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, null, null, "FLAKY", null, null, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", "k", "FLAKY", null, null, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", null, "FLAKY", validUuid, null, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", null, "FLAKY", null, 0L, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", null, null, null, null, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", null, "   ", null, null, "r"),
                new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", null, "FLAKY", null, null, "   "),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, null, 0L, "r"),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, "   ", 0L, "r"),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, "not-a-uuid", 0L, "r"),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null, validUuid, null, "r"),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, "ACME-TC-000001", null, null, validUuid, 0L, "r"),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, null, "k", null, validUuid, 0L, "r"),
                new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, "FLAKY", validUuid, 0L, "r"));
        for (TestWaiverCommand bad : badCommands) {
            assertThatThrownBy(() -> op.prepare(bad)).isInstanceOf(ValidationException.class);
        }

        // ask() by caseId: missing case, missing head, disabled member, standing waiver.
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        var askById = op.prepare(new TestWaiverCommand("op", "P1", "request", "M1", null, "ACME-TC-000001", null,
                "FLAKY", null, null, "flaky in ci"));
        when(plans.findCase("P1", "ACME-TC-000001")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR))).isInstanceOf(LookupException.class);

        TestPlanRepository.Case kase = new TestPlanRepository.Case("ACME-TC-000001", "P1", 1, "pkg.A.t1()", "h",
                "junit5", "t1", null, null, "ACME-TP-0001", TestCaseState.ACTIVE, AUTHOR.value(), NOW);
        when(plans.findCase("P1", "ACME-TC-000001")).thenReturn(Optional.of(kase));
        when(plans.head("P1", "M1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_PLAN_MISSING));

        when(plans.head("P1", "M1")).thenReturn(Optional.of(new TestPlanRepository.Head("P1", "M1", "ACME-TP-0001", 1, 1, 1)));
        when(plans.members("ACME-TP-0001")).thenReturn(Map.of("ACME-TC-000001",
                new TestPlanRepository.Member("ACME-TC-000001", true)));
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_NOT_IN_PLAN));

        when(plans.members("ACME-TP-0001")).thenReturn(Map.of("ACME-TC-000001",
                new TestPlanRepository.Member("ACME-TC-000001", false)));
        TestWaiverRepository.Waiver approved = new TestWaiverRepository.Waiver(validUuid, "P1", "M1", "ACME-TC-000001",
                "ACME-TP-0001", TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW,
                REVIEWER.value(), NOW, "ok", 1L);
        when(waivers.standing("P1", "M1", "ACME-TC-000001")).thenReturn(Optional.of(approved));
        assertThatThrownBy(() -> askById.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_WAIVER_STANDING));

        // withdraw() errors: invalid UUID preserves IllegalArgumentException cause, non-REQUESTED state, and decide() version conflict.
        assertThatThrownBy(() -> op.prepare(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null,
                "not-a-uuid", 0L, "cancel")))
                .isInstanceOf(ValidationException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
        var withdrawPrep = op.prepare(new TestWaiverCommand("op", "P1", "withdraw", null, null, null, null, null,
                validUuid, 0L, "cancel"));
        when(waivers.find(validUuid)).thenReturn(Optional.of(approved));
        assertThatThrownBy(() -> withdrawPrep.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_WAIVER_NOT_REQUESTED));

        TestWaiverRepository.Waiver requested = new TestWaiverRepository.Waiver(validUuid, "P1", "M1", "ACME-TC-000001",
                "ACME-TP-0001", TestWaiverKind.FLAKY, "r", TestWaiverState.REQUESTED, AUTHOR.value(), NOW,
                null, null, null, 0L);
        when(waivers.find(validUuid)).thenReturn(Optional.of(requested));
        when(waivers.decide(validUuid, 0L, TestWaiverState.WITHDRAWN, AUTHOR.value(), NOW, "cancel")).thenReturn(false);
        assertThatThrownBy(() -> withdrawPrep.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));
    }

    @Test
    void testScopeOperationAndTestScopesCoverAllValidationSelectorLimitMilestoneAndFollowHeadBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        TestMilestones milestones = mock(TestMilestones.class);
        MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestScopes scoping = mock(TestScopes.class);
        TestStandings standings = mock(TestStandings.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestScopeOperation op = new TestScopeOperation(gate, receipts, rows, milestones, milestoneRows, scopes,
                scoping, standings, history, CLOCK);

        // prepare() & owner() validation errors.
        List<TestScopeCommand> badScopeCmds = List.of(
                new TestScopeCommand("op", "P1", null, "ACME-I-0001", "add", null, null, null, "KEY", "a", null, null),
                new TestScopeCommand("op", "P1", "   ", "ACME-I-0001", "add", null, null, null, "KEY", "a", null, null),
                new TestScopeCommand("op", "P1", "issue", null, "add", null, null, null, "KEY", "a", null, null),
                new TestScopeCommand("op", "P1", "issue", "   ", "add", null, null, null, "KEY", "a", null, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", null, null, null, null, "KEY", "a", null, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "KEY", "a", 1, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, null, "a", null, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "   ", "a", null, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "KEY", "a".repeat(1001), null, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, null, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, 0, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, "p", 1, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, "KEY", null, 1, null),
                new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, "INCLUDE", null, null, 1, null));
        for (TestScopeCommand bad : badScopeCmds) {
            assertThatThrownBy(() -> op.prepare(bad)).isInstanceOf(ValidationException.class);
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
                .isInstanceOf(LookupException.class);

        // No milestone on item and none named -> TEST_SCOPE_MILESTONE with "-".
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of());
        var noMs = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null,
                null, "PREFIX", "pkg.", null, null));
        assertThatThrownBy(() -> noMs.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE));

        // TestScopes unit coverage: select empty/disabled, head null, members(null), losses skipping closed/empty, followHead skipping same rev & disabled waiver, openOwners across entity/state combinations.
        TestPlanRepository realPlans = mock(TestPlanRepository.class);
        TestScopeRepository realScopes = mock(TestScopeRepository.class);
        TestWaiverRepository realWaivers = mock(TestWaiverRepository.class);
        EntityLookupRepository realLookup = mock(EntityLookupRepository.class);
        TestScopes ts = new TestScopes(realPlans, realScopes, realWaivers, realLookup);

        assertThat(ts.select(List.of(), Map.of("C1", new TestPlanRepository.Member("C1", false)))).isEmpty();
        assertThat(ts.select(List.of(new org.veridger.domain.rule.TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KEY, "a")),
                Map.of("C1", new TestPlanRepository.Member("C1", true)))).isEmpty();
        when(realPlans.head("P1", "M1")).thenReturn(Optional.empty());
        assertThat(ts.head("P1", "M1")).isNull();
        assertThat(ts.members(null)).isEmpty();

        TestScopeRepository.Owner closedOwner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0002");
        TestScopeRepository.Owner emptyBeforeOwner = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(realScopes.selectorsOfMilestone("P1", "M1")).thenReturn(Map.of(
                closedOwner, List.of(existingSel),
                emptyBeforeOwner, List.of(existingSel)));
        when(realScopes.membersOfMilestone("M1")).thenReturn(Map.of(closedOwner, Set.of("C1")));
        when(realLookup.findAny(any())).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE,
                        new EntityLookupRepository.Found("ACME-I-0002", "P1", "RESOLVED", 0L, null)),
                new EntityLookupRepository.TypedFound(HistoryEntity.TASK,
                        new EntityLookupRepository.Found("ACME-T-0001", "P1", "ACTIVE", 0L, null)),
                new EntityLookupRepository.TypedFound(HistoryEntity.SPEC,
                        new EntityLookupRepository.Found("ACME-S-0001", "P1", "ACTIVE", 0L, null))));
        assertThat(ts.losses("P1", "M1", Map.of())).isEmpty();

        // followHead: skips waiver on same revId, expires disabled member & missing member & active member on old rev.
        when(realPlans.members("REV2")).thenReturn(Map.of(
                "C_DIS", new TestPlanRepository.Member("C_DIS", true),
                "C_ACT", new TestPlanRepository.Member("C_ACT", false)));
        when(realScopes.selectorsOfMilestone("P1", "M1")).thenReturn(Map.of());
        TestWaiverRepository.Waiver sameRev = new TestWaiverRepository.Waiver("w0", "P1", "M1", "C_ACT", "REV2",
                TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW, null, null, null, 0L);
        TestWaiverRepository.Waiver disRev = new TestWaiverRepository.Waiver("w1", "P1", "M1", "C_DIS", "REV1",
                TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW, null, null, null, 0L);
        TestWaiverRepository.Waiver actRev = new TestWaiverRepository.Waiver("w2", "P1", "M1", "C_ACT", "REV1",
                TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW, null, null, null, 0L);
        when(realWaivers.ofMilestone("P1", "M1", List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED)))
                .thenReturn(List.of(sameRev, disRev, actRev));
        when(realWaivers.decide(eq("w1"), eq(0L), eq(TestWaiverState.EXPIRED), any(), any(), eq("left the plan"))).thenReturn(true);
        when(realWaivers.decide(eq("w2"), eq(0L), eq(TestWaiverState.EXPIRED), any(), any(), eq("the plan has a new revision"))).thenReturn(false);
        assertThat(ts.followHead("P1", "M1", "REV2", AUTHOR.value(), NOW)).isEqualTo(1);
    }

    @Test
    void testSyncAndTestReviewOperationsCoverValidationScopeReasonConsoleAndGateBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestPlanRepository plans = mock(TestPlanRepository.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        ObjectProvider<TestIngestStore> store = new org.springframework.beans.factory.support.StaticListableBeanFactory()
                .getBeanProvider(TestIngestStore.class);
        TestIngestRoom room = mock(TestIngestRoom.class);

        TestSyncOperation syncOp = new TestSyncOperation(gate, receipts, rows, ids, milestones, plans, standings,
                scopes, history, CLOCK, ingests, store, TestIngestProperties.defaults(), room);

        // 1. TestSyncOperation prepare & helper bounds.
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, "ing-1", null, "r")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, List.of(), null, null, "r")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null,
                Collections.singletonList(null), null, null, "r"))).isInstanceOf(ValidationException.class);
        List<CaseInput> oneCase = List.of(new CaseInput("pkg.A.t1()", null, null, null, List.of(), false));
        List<RenameInput> tooManyRenames = Collections.nCopies(TestSyncOperation.MAX_RENAMES + 1,
                new RenameInput("old", "pkg.A.t1()"));
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, oneCase, tooManyRenames, null, "r")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, oneCase,
                Collections.singletonList(null), null, "r"))).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, oneCase,
                List.of(new RenameInput("old", "pkg.A.t1()"), new RenameInput("old", "pkg.A.t1()")), null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("renames[1].from");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE);
                });
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, oneCase,
                List.of(new RenameInput("old1", "pkg.A.t1()"), new RenameInput("old2", "pkg.A.t1()")), null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("renames[1].to");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE);
                });
        List<CaseInput> nfcCase = List.of(new CaseInput("pkg.caf\u00e9()", null, null, null, List.of(), false));
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, nfcCase,
                List.of(new RenameInput("old1", "pkg.caf\u00e9()"), new RenameInput("old2", "pkg.cafe\u0301()")),
                null, "r")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("renames[1].to");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE);
                });
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null,
                List.of(new CaseInput("pkg.A.t1()", null, null, null, List.of("a,b"), false)), null, null, "r")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null,
                List.of(new CaseInput("pkg.A.t1()", null, null, null, List.of("t".repeat(1001)), false)), null, null, "r")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", "x".repeat(5), 3))
                .isInstanceOf(ValidationException.class);
        assertThat(TestSyncOperation.limited("source_ref", "   ", 10)).isNull();

        // scopeReason with > 5 owners formats ", and N more"; offReason singular vs plural.
        Map<String, Integer> sixLosses = new LinkedHashMap<>();
        for (int i = 1; i <= 6; i++) {
            sixLosses.put("ACME-I-000" + i, i);
        }
        assertThat(TestSyncOperation.scopeReason(sixLosses)).contains("and 1 more");
        assertThat(TestSyncOperation.offReason(1)).contains("1 case");
        assertThat(TestSyncOperation.offReason(2)).contains("2 cases");

        // stage() with store unavailable -> TEST_INGEST_OFF.
        var prepStage = syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null,
                new UploadInput(10L, SHA, null), null, null, "r"));
        assertThatThrownBy(() -> prepStage.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF));

        // fromFile() with FAILED state -> TEST_INGEST_STATE; expired -> ARTIFACT_EXPIRED.
        var prepFromFile = syncOp.prepare(new TestSyncCommand("op", "P1", "M1", null, null, null, null, "ing-f",
                null, "r", oneCase));
        Project proj = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(proj);
        when(ingests.find("ing-f")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-f", "P1", "M1", null,
                SHA, 10L, TestIngestFormat.MANIFEST_NDJSON, "1", TestIngestState.FAILED, 1L, "BAD", AUTHOR.value(),
                NOW, NOW.plusSeconds(60))));
        assertThatThrownBy(() -> prepFromFile.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        when(ingests.find("ing-f")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-f", "P1", "M1", null,
                SHA, 10L, TestIngestFormat.MANIFEST_NDJSON, "1", TestIngestState.STAGED, null, null, AUTHOR.value(),
                NOW, NOW.minusSeconds(1))));
        assertThatThrownBy(() -> prepFromFile.execute().apply(ctx(AUTHOR, Channel.AUTHOR)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        // 2. TestReviewOperation: handles(null), decision() rejections, channel trust error, waiver stale/decide conflict.
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestReviewOperation reviewOp = new TestReviewOperation(gate, receipts, rows, milestones, plans, waivers,
                scopes, standings, history, CLOCK);
        assertThat(TestReviewOperation.handles(null)).isFalse();
        assertThat(TestReviewOperation.handles("TEST_PLAN")).isTrue();

        String wUuid = UUID.randomUUID().toString();
        assertThatThrownBy(() -> reviewOp.prepare(
                new TransitionCommand("op", "test_waiver", "not-uuid", 0L, "APPROVED", "r", null, null, null)))
                .isInstanceOf(ValidationException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
        for (TransitionCommand bad : List.of(
                new TransitionCommand("op", null, "ACME-TP-0001", 0L, "PUBLISHED", "r", null, null, null),
                new TransitionCommand("op", "issue", "ACME-I-0001", 0L, "RESOLVED", "r", null, null, null),
                new TransitionCommand("op", "test_plan", null, 0L, "PUBLISHED", "r", null, null, null),
                new TransitionCommand("op", "test_plan", "   ", 0L, "PUBLISHED", "r", null, null, null),
                new TransitionCommand("op", "test_waiver", "not-uuid", 0L, "APPROVED", "r", null, null, null),
                new TransitionCommand("op", "test_plan", "ACME-TP-0001", null, "PUBLISHED", "r", null, null, null),
                new TransitionCommand("op", "test_plan", "ACME-TP-0001", 0L, null, "r", null, null, null),
                new TransitionCommand("op", "test_plan", "ACME-TP-0001", 0L, "   ", "r", null, null, null),
                new TransitionCommand("op", "test_plan", "ACME-TP-0001", 0L, "PUBLISHED", "r", null, null, "ACME-I-0001"),
                new TransitionCommand("op", "test_plan", "ACME-TP-0001", 0L, "PUBLISHED", "r", null, null, null, null, "waive"))) {
            assertThatThrownBy(() -> reviewOp.prepare(bad)).isInstanceOf(ValidationException.class);
        }

        // Author channel cannot review plan or waiver -> VERIFY_NEEDS_REVIEWER_LOGIN.
        var planPrep = reviewOp.prepare(new TransitionCommand("op", "test_plan", "ACME-TP-0001", 0L, "PUBLISHED", "ok",
                "   ", null, null));
        assertThatThrownBy(() -> planPrep.execute().apply(ctx(REVIEWER, Channel.AUTHOR)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN));

        var waiverBadState = reviewOp.prepare(new TransitionCommand("op", "test_waiver", wUuid, 0L, "BOGUS", "ok",
                null, null, null));
        assertThatThrownBy(() -> waiverBadState.execute().apply(ctx(REVIEWER, Channel.AUTHOR)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN));

        TestWaiverRepository.Waiver wReq = new TestWaiverRepository.Waiver(wUuid, "P1", "M1", "ACME-TC-000001",
                "ACME-TP-0001", TestWaiverKind.FLAKY, "r", TestWaiverState.REQUESTED, AUTHOR.value(), NOW,
                null, null, null, 0L);
        TestWaiverRepository.Waiver wApp = new TestWaiverRepository.Waiver(wUuid, "P1", "M1", "ACME-TC-000001",
                "ACME-TP-0001", TestWaiverKind.FLAKY, "r", TestWaiverState.APPROVED, AUTHOR.value(), NOW,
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

        // Empty head -> TEST_WAIVER_STALE; decide returns false -> VERSION_CONFLICT.
        when(plans.head("P1", "M1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> waiverApprove.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_WAIVER_STALE));
        when(plans.head("P1", "M1")).thenReturn(Optional.of(new TestPlanRepository.Head("P1", "M1", "ACME-TP-0001", 1, 1, 1)));
        when(waivers.decide(wUuid, 0L, TestWaiverState.APPROVED, REVIEWER.value(), NOW, "ok")).thenReturn(false);
        assertThatThrownBy(() -> waiverApprove.execute().apply(ctx(REVIEWER, Channel.REVIEWER)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // 3. ConsoleTestService, ConsoleTestCaseOperation, TestMilestones, TestGate boundaries.
        ConsoleTestCaseOperation manualOp = new ConsoleTestCaseOperation(rows, ids, milestones, plans, scopes,
                standings, history, CLOCK);
        ConsoleTestService consoleSvc = new ConsoleTestService(reviewOp, manualOp);
        OwnerIdentity ownerId = OwnerIdentity.of("admin");
        assertThatThrownBy(() -> consoleSvc.decidePlan(ownerId, null, "ACME-TP-0001", null, 0L, "r"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> consoleSvc.decidePlan(ownerId, "   ", "ACME-TP-0001", "   ", 0L, "r"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> consoleSvc.decideWaiver(ownerId, null, wUuid, "APPROVED", 0L, null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> consoleSvc.decideWaiver(ownerId, "   ", wUuid, "APPROVED", 0L, "   "))
                .isInstanceOf(ValidationException.class);

        // ConsoleTestCaseOperation tags boundaries (comma-only -> null, > MAX_TAGS -> validation error).
        when(plans.casesByHash(eq("P1"), any())).thenReturn(Map.of());
        when(ids.nextTestCaseNos(ProjectCode.of("ACME"), 1)).thenReturn(1L);
        assertThat(manualOp.add(ownerId, new ManualCaseCommand("P1", "pkg.M.t1()", "junit5", "T1", null, " , , ", "   "))
                .revId()).isNull();
        assertThatThrownBy(() -> manualOp.add(ownerId, new ManualCaseCommand("P1", "pkg.M.t2()", "junit5", "T2", null,
                "a".repeat(TestSyncOperation.MAX_TAGS + 1), null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));

        // TestMilestones requires either id or name.
        ProjectAttributeService attrSvc = mock(ProjectAttributeService.class);
        MilestoneRepository msRepo = mock(MilestoneRepository.class);
        TestMilestones realMs = new TestMilestones(attrSvc, msRepo);
        assertThatThrownBy(() -> realMs.milestone("P1", "   ", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> realMs.milestone("P1", null, "   "))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));

        // TestGate: non-issue/task entity -> NOT_REQUIRED; head empty & members empty -> TESTS_INCOMPLETE with "-" / "members=0".
        TestScopeRepository gateScopes = mock(TestScopeRepository.class);
        TestPlanHeadPin headPin = mock(TestPlanHeadPin.class);
        TestGate testGate = new TestGate(attrSvc, gateScopes, standings, headPin, mock(VerificationRepository.class),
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
        when(standings.headRevision("P1", "M1")).thenReturn(Optional.empty());
        when(gateScopes.members(gateOwner)).thenReturn(Set.of());
        assertThatThrownBy(() -> testGate.waiverOf(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE));
        verify(headPin).pin("P1", "M1");

        when(standings.headRevision("P1", "M1")).thenReturn(Optional.of("ACME-TP-0001"));
        assertThat(testGate.status(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1")).blocks()).isTrue();
    }
}
