// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.workrule.RulesEnforce;

/**
 * Unit boundary tests for the helpers and operations that write: {@link BatchBuffer}, {@link BatchOpInput},
 * {@link IngestFileReader}, {@link ConsoleTransitionService}, {@link BatchLockPlanner}, {@link CorrectOperation},
 * {@link LinkOperation}, {@link RecordVerificationOperation}, and {@link TransitionOperation}.
 */
class WriteOpsBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final ProjectId P1 = ProjectId.of("P1");
    private static final AuthorId AUTHOR = AuthorId.of("claude:sess-1");

    @Test
    @DisplayName("BatchBuffer tracks recorded verification items and flushes non-deferred test and work-rule WriteResult variants")
    void batchBufferRecordsItemsAndFlushesAllResultVariants() {
        BatchBuffer buffer = new BatchBuffer(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Map.of());
        buffer.recordVerification("V-1", VerificationVerdict.PASS, 1L,
                List.of(new VerificationRepository.Target(DeliverableTarget.ISSUE, "P1-I-1")), null);
        VerificationRepository.Item item = new VerificationRepository.Item(
                1, "what", "how", "exp", "act", CheckOutcome.PASS, "R-1", 1L);
        buffer.recordVerification("V-2", VerificationVerdict.PASS, 2L,
                List.of(new VerificationRepository.Target(DeliverableTarget.ISSUE, "P1-I-1")), List.of(item));

        assertThat(buffer.recordedVerificationItems("V-1").orElseThrow()).isEmpty();
        assertThat(buffer.recordedVerificationItems("V-2").orElseThrow()).containsExactly(item);
        assertThat(buffer.recordedVerificationItems("V-MISSING")).isEmpty();

        WriteResult.TestCaseSaveResult caseSaveRes = new WriteResult.TestCaseSaveResult(
                WriteStatus.COMMITTED, "P1", "P1-TC-UNIT-0001", "UNIT", "Case 1", "ACTIVE", 0L, List.of("m-1"),
                9L, AUTHOR.value(), "author");
        WriteResult.TestSyncResult syncRes = new WriteResult.TestSyncResult(
                WriteStatus.COMMITTED, "P1", "backend", List.of("m-1"), 1, 1, 0, List.of(), 0, List.of(), 1, 0, 10L,
                AUTHOR.value(), "author", null);
        WriteResult.TestResultsResult runRes = new WriteResult.TestResultsResult(
                WriteStatus.COMMITTED, "P1", "m-1", "run-1", "rk-1", false,
                1, 0, 0, 0, 0, 1, 1, 0, 11L, AUTHOR.value(), "author", "PUBLISHED", null);
        WriteResult.RuleProposeResult propRes = new WriteResult.RuleProposeResult(
                WriteStatus.COMMITTED, "prop-1", "P1", "P1", "ADD", 12L, AUTHOR.value(), "author");
        WriteResult.RulesAckResult ackRes = new WriteResult.RulesAckResult(
                WriteStatus.COMMITTED, "P1", 1L, "a".repeat(64), true, 13L, AUTHOR.value(), "author");
        WriteResult.RuleDecideResult decRes = new WriteResult.RuleDecideResult(
                WriteStatus.COMMITTED, "prop-1", "P1", "P1", "ACCEPTED", 2L, 14L, AUTHOR.value(), "reviewer");
        WriteResult.RulesPublishResult pubRes = new WriteResult.RulesPublishResult(
                WriteStatus.COMMITTED, "P1", "P1", 2L, "b".repeat(64), 2L, "c".repeat(64), List.of(),
                AUTHOR.value(), "reviewer");

        buffer.recordPendingReceipt(new OperationKey("k0"), AUTHOR, caseSaveRes);
        buffer.recordPendingReceipt(new OperationKey("k1"), AUTHOR, syncRes);
        buffer.recordPendingReceipt(new OperationKey("k2"), AUTHOR, runRes);
        buffer.recordPendingReceipt(new OperationKey("k3"), AUTHOR, propRes);
        buffer.recordPendingReceipt(new OperationKey("k4"), AUTHOR, ackRes);
        buffer.recordPendingReceipt(new OperationKey("k5"), AUTHOR, decRes);
        buffer.recordPendingReceipt(new OperationKey("k6"), AUTHOR, pubRes);

        HistoryWriter historyWriter = mock(HistoryWriter.class);
        when(historyWriter.appendAll(any())).thenReturn(new long[0]);
        ReceiptService receipts = mock(ReceiptService.class);

        List<WriteResult> flushed = buffer.flush(mock(IdAllocator.class), mock(IssueCaseRepository.class),
                historyWriter, receipts);
        assertThat(flushed).containsExactly(caseSaveRes, syncRes, runRes, propRes, ackRes, decRes, pubRes);

        // BatchOpInput.RecordDeliverable 14-arg constructor defaults rulesWaivedReason to null
        BatchOpInput.RecordDeliverable rd = new BatchOpInput.RecordDeliverable(
                "issue", "P1-I-1", "CODE_PATCH", "ref-1", "reason", null, "summary", null, null, null,
                true, null, null, "tests-waived");
        assertThat(rd.rulesWaivedReason()).isNull();
        assertThat(rd.testsWaivedReason()).isEqualTo("tests-waived");
    }

    @Test
    @DisplayName("IngestFileReader wraps IOException from reading chunk stream into UncheckedIOException")
    void ingestFileReaderWrapsIoException() {
        TestIngestStore store = mock(TestIngestStore.class);
        java.io.InputStream failingStream = new java.io.InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("disk read error");
            }
        };
        when(store.open(any())).thenReturn(failingStream);
        TestIngestRepository.Chunk chunk = new TestIngestRepository.Chunk(0, "key-1", "kid-1", 10L, "a".repeat(64));
        TestIngestRepository.Ingest ingest = new TestIngestRepository.Ingest(
                "ing-1", "P1", "m-1", "run-1", "a".repeat(64), 10L, TestIngestFormat.JUNIT_XML, "1",
                TestIngestState.STAGED, null, null, AUTHOR.value(), T0, T0.plusSeconds(60));

        assertThatThrownBy(() -> IngestFileReader.read(store, List.of(chunk), ingest, _ -> {
        })).isInstanceOf(UncheckedIOException.class)
                .hasCauseInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("ConsoleTransitionService handles non-issue/task rulesCheckStatus and unknown entity warning lookup")
    void consoleTransitionServiceCoversNonIssueTaskAndUnknownEntity() {
        TransitionOperation op = mock(TransitionOperation.class);
        Rows rows = mock(Rows.class);
        DeliverableRepository deliverables = mock(DeliverableRepository.class);
        ReviewReversals reversals = mock(ReviewReversals.class);
        WorkRuleCheckGate ruleCheckGate = mock(WorkRuleCheckGate.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);

        ConsoleTransitionService service = new ConsoleTransitionService(
                op, rows, deliverables, reversals, ruleCheckGate, audit);

        // SPEC has no rule check warning -> returns empty RuleCheckStatus
        var specStatus = service.rulesCheckStatus("spec", "P1-S-1");
        assertThat(specStatus.hasMissing()).isFalse();

        // Unknown entity in change() passes null warning and delegates to TransitionOperation.runAsConsole
        ValidationException unknownEntity = ValidationException.invalid("entity",
                ValidationReason.MUST_BE_EXACTLY_ONE_OF, "issue");
        when(op.runAsConsole(any())).thenThrow(unknownEntity);
        assertThatThrownBy(() -> service.change(OwnerIdentity.of("token:owner"), "op-1", "not_stateful",
                "X-1", 1L, "DONE", "reason", null, null))
                .isSameAs(unknownEntity);
    }

    @Test
    @DisplayName("BatchLockPlanner, CorrectOperation, and LinkOperation cover ISSUE_RULE and work-rule entity guards")
    void batchLockPlannerCorrectAndLinkCoverWorkRuleBranches() {
        Rows rows = mock(Rows.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        CorrectOperation mockCorrect = mock(CorrectOperation.class);
        WriteGate gate = mock(WriteGate.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);

        IssueId issueId = IssueId.of("P1-I-0001");
        Issue issue = new Issue(issueId, P1, "Issue 1", CodeValue.of("BUG"), CodeValue.of("HIGH"),
                IssueStatus.OPEN, null, null, null, null, 0, 1L, T0, T0, AUTHOR);
        when(rows.pinIssue(issueId)).thenReturn(true);
        when(rows.findIssue(issueId)).thenReturn(Optional.of(issue));
        when(gate.authorizeAvailable(eq(AUTHOR), any())).thenReturn(Set.of());

        BatchLockPlanner planner = new BatchLockPlanner(rows, projects, mockCorrect, gate, codes, lookup,
                mock(TestCaseRepository.class), mock(TestScopeRepository.class), mock(MilestoneRepository.class),
                mock(TestMilestonePin.class));
        BatchOpInput.Link issueRuleLink = new BatchOpInput.Link("issue_rule", issueId.value(), "CORE-R-0001",
                "link work rule to issue", false);
        BatchBuffer acquired = planner.acquireLocks(AUTHOR, List.of(issueRuleLink));
        assertThat(acquired.hasPinnedIssue(issueId)).isTrue();
        verify(gate).authorizeAvailable(eq(AUTHOR), eq(Set.of(new Target(P1, Scope.ISSUE_UPDATE))));

        // CorrectOperation refuses correcting work-rule history entities (RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK)
        HistoryRepository historyRows = mock(HistoryRepository.class);
        HistoryEntry ruleHistory = new HistoryEntry(99L, T0, AUTHOR, Channel.AUTHOR.login(), ActorAssurance.DECLARED,
                HistoryEntity.RULE, "CORE-R-0001", HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null,
                "initial work rule creation reason", null, null, null, new OperationKey("ok-99"), null, null, null,
                P1.value());
        when(historyRows.findById(99L)).thenReturn(Optional.of(ruleHistory));
        CorrectOperation correctOp = new CorrectOperation(gate, mock(ReceiptService.class), rows, historyRows,
                mock(HistoryWriter.class), mock(AttachmentLinks.class),
                mock(LedgerJson.class), mock(VerificationRepository.class), mock(AdrRepository.class), FIXED_CLOCK);
        var resolution = correctOp.resolve(new CorrectCommand("op-c", 99L, "attempted correction reason")).find().get();
        assertThat(resolution).isInstanceOf(Resolution.Unresolved.class);

        // LinkOperation ISSUE_RULE with head.revNo() == 0 refuses with WORK_RULE_NOT_APPLICABLE
        WorkRuleReadRepository workRules = mock(WorkRuleReadRepository.class);
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);
        when(rows.issue(issueId)).thenReturn(issue);
        when(ackGate.loadHead(P1)).thenReturn(new HeadSnapshot("P1", 0L, null, RulesEnforce.NONE, 0));
        LinkOperation linkOp = new LinkOperation(gate, mock(ReceiptService.class), rows, codes,
                mock(LinkRepository.class), mock(MilestoneRepository.class), workRules, ackGate, historyRows,
                mock(HistoryWriter.class), mock(TestCaseRepository.class), mock(TestCaseSpecs.class),
                mock(TestRunRepository.class),
                mock(TestWaiverRepository.class), mock(TestMilestonePin.class), mock(TestMilestones.class),
                mock(TestScopes.class), mock(TestTags.class), mock(TestStandings.class),
                mock(ProjectAttributeService.class), FIXED_CLOCK);
        WriteContext ctx = new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR),
                new Reason("linking issue to work rule"), new OperationKey("op-l"),
                new BatchBuffer(Set.of(), Set.of(issueId), Set.of(), Set.of(), Set.of(),
                        Set.of(new Target(P1, Scope.ISSUE_UPDATE)), Map.of()));
        LinkCommand linkCmd = new LinkCommand("op-l", "issue_rule", issueId.value(), "CORE-R-0001",
                "linking issue to work rule", false);
        assertThatThrownBy(() -> linkOp.prepare(linkCmd).execute().apply(ctx))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.WORK_RULE_NOT_APPLICABLE));
    }

    @Test
    @DisplayName("RecordVerificationOperation validates blank ruleId, NA without actual, head rev 0, non-rule items, and inapplicable rules")
    void recordVerificationOperationCoversRuleValidationAndStampingBranches() {
        WriteGate gate = mock(WriteGate.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        VerificationRepository verifications = mock(VerificationRepository.class);
        WorkRuleReadRepository workRules = mock(WorkRuleReadRepository.class);
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);
        HistoryWriter history = mock(HistoryWriter.class);
        AttachmentLinks attachments = mock(AttachmentLinks.class);

        RecordVerificationOperation op = new RecordVerificationOperation(
                gate, mock(ReceiptService.class), rows, ids, verifications, workRules, ackGate, history, attachments,
                FIXED_CLOCK);

        IssueId issueId = IssueId.of("P1-I-0001");
        Project project = new Project(P1, ProjectCode.of("P1"), "P1", "P1", 0, 0, 0, 1, 1L, AUTHOR);
        Issue issue = new Issue(issueId, P1, "Issue 1", CodeValue.of("BUG"), CodeValue.of("HIGH"),
                IssueStatus.OPEN, null, null, null, null, 0, 1L, T0, T0, AUTHOR);
        when(rows.project(P1)).thenReturn(project);
        when(rows.pinIssue(issueId)).thenReturn(true);
        when(rows.issue(issueId)).thenReturn(issue);
        when(ids.nextVerificationNo(ProjectCode.of("P1"))).thenReturn(1L);
        when(history.append(any(), any())).thenReturn(500L);

        // 1. NA outcome with ruleId and null actual -> WORK_RULE_NA_REASON_REQUIRED (in prepare)
        RecordVerificationCommand naMissingActual = new RecordVerificationCommand(
                "op-v1", "P1", List.of(new RecordVerificationCommand.TargetInput("issue", issueId.value())),
                "manual check",
                List.of(new RecordVerificationCommand.ItemInput("rule check", null, null, null, "NA", "CORE-R-0001")),
                "PASS", "verified boundary check", null, null, List.of());
        assertThatThrownBy(() -> op.prepare(naMissingActual))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.WORK_RULE_NA_REASON_REQUIRED));

        // 2. Mixed items (blank ruleId + active ruleId) when project head rev == 0 -> WORK_RULE_NOT_APPLICABLE
        when(ackGate.loadHead(P1)).thenReturn(new HeadSnapshot("P1", 0L, null, RulesEnforce.NONE, 0));
        WriteContext ctxRev0 = new WriteContext(new GateSession(AUTHOR, Channel.REVIEWER),
                new Reason("verified boundary check"), new OperationKey("op-v2"));
        RecordVerificationCommand mixedInapplicable = new RecordVerificationCommand(
                "op-v2", "P1", List.of(new RecordVerificationCommand.TargetInput("issue", issueId.value())),
                "manual check",
                List.of(
                        new RecordVerificationCommand.ItemInput("general check", null, null, "ok", "PASS", "   "),
                        new RecordVerificationCommand.ItemInput("rule check", null, null, "n/a reason", "NA",
                                "CORE-R-0001")),
                "PASS", "verified boundary check", null, null, List.of());
        assertThatThrownBy(() -> op.prepare(mixedInapplicable).execute().apply(ctxRev0))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.WORK_RULE_NOT_APPLICABLE));

        // 3. Mixed items (blank ruleId + applicable ruleId) when project head rev > 0 stamps rule version
        when(ackGate.loadHead(P1)).thenReturn(new HeadSnapshot("P1", 2L, null, RulesEnforce.CHECK, 1));
        when(workRules.rulesOfProjectRev(P1.value(), 2L))
                .thenReturn(List.of(new WorkRuleReadRepository.RuleVerRow("CORE-R-0001", "CORE", 3L,
                        org.veridger.domain.workrule.WorkRuleLevel.MUST,
                        org.veridger.domain.workrule.WorkRuleRole.ALL, "SECURITY", null, null, null, 1,
                        List.of(org.veridger.domain.workrule.WorkRulePhase.BEFORE_COMPLETE), "Rule", "Body",
                        AUTHOR.value(), T0)));
        WriteContext ctxRev2 = new WriteContext(new GateSession(AUTHOR, Channel.REVIEWER),
                new Reason("verified with active rule"), new OperationKey("op-v3"));
        WriteResult.RecordVerificationResult recorded = op.prepare(mixedInapplicable).execute().apply(ctxRev2);
        assertThat(recorded.result()).isEqualTo("PASS");
    }

    @Test
    @DisplayName("TransitionOperation records test and work-rule waivers for both issue and task completions")
    void transitionOperationRecordsTestAndRuleWaiversOnIssueAndTask() {
        WriteGate gate = mock(WriteGate.class);
        Rows rows = mock(Rows.class);
        DeliverableRepository deliverables = mock(DeliverableRepository.class);
        IssueCaseRepository cases = mock(IssueCaseRepository.class);
        MergeChainRepository mergeChain = mock(MergeChainRepository.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        HistoryRepository historyRows = mock(HistoryRepository.class);
        HistoryQueryRepository historyQueries = mock(HistoryQueryRepository.class);
        HistoryWriter history = mock(HistoryWriter.class);
        LedgerJson json = mock(LedgerJson.class);
        AttachmentLinks attachments = mock(AttachmentLinks.class);
        ReviewReversals reversals = mock(ReviewReversals.class);
        VerificationGate verificationGate = mock(VerificationGate.class);
        TestGate testGate = mock(TestGate.class);
        WorkRuleCheckGate workRuleCheckGate = mock(WorkRuleCheckGate.class);

        TransitionOperation op = new TransitionOperation(
                gate, mock(ReceiptService.class), rows, deliverables, cases, mergeChain, milestones, historyRows,
                historyQueries, history, json, attachments, reversals, verificationGate, testGate, workRuleCheckGate,
                FIXED_CLOCK);

        // 1. Issue transition OPEN -> RESOLVED with BOTH testsWaived and rulesWaived
        IssueId issueId = IssueId.of("P1-I-0001");
        Issue openIssue = new Issue(issueId, P1, "Issue 1", CodeValue.of("BUG"), CodeValue.of("HIGH"),
                IssueStatus.OPEN, null, null, null, AUTHOR, 0, 1L, T0, T0, AUTHOR);
        Issue resolvedIssue = openIssue.transitioned(IssueStatus.RESOLVED, null, T0);
        when(rows.issue(issueId)).thenReturn(openIssue);
        when(rows.issueForWrite(issueId, 1L)).thenReturn(openIssue);
        when(rows.pinIssue(issueId)).thenReturn(true);
        when(rows.saveIssue(any())).thenReturn(resolvedIssue);
        when(deliverables.findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, issueId.value()))
                .thenReturn(List.of(Deliverable.record(
                        1L, DeliverableTarget.ISSUE, issueId.value(), CodeValue.of("CODE_PATCH"), "ref",
                        null, "sum", null, null, null, null, AUTHOR, T0)));
        when(verificationGate.requireForCompletion(any(), eq(HistoryEntity.ISSUE), eq(issueId.value()), eq(P1),
                eq(IssueStatus.RESOLVED), any())).thenReturn(Optional.empty());
        TestGate.Status testWaiverStatus = new TestGate.Status(true, "m-1",
                new TestTally(2, 1, 0, 0, 1, 0, 0, 0));
        when(testGate.waiverOf(HistoryEntity.ISSUE, issueId.value(), P1, IssueStatus.RESOLVED, "test-waive"))
                .thenReturn(testWaiverStatus);
        WorkRuleCheckGate.WaiverPlan ruleWaiverPlan = new WorkRuleCheckGate.WaiverPlan(1L, "R-1@v1", "rule-waive");
        when(workRuleCheckGate.waiverOf(any(), eq(HistoryEntity.ISSUE), eq(issueId.value()), eq(P1),
                eq(IssueStatus.RESOLVED), eq("rule-waive"))).thenReturn(ruleWaiverPlan);
        when(history.append(any(), any())).thenReturn(701L);

        WriteContext issueCtx = new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR),
                new Reason("resolving issue with waivers"), new OperationKey("op-ti"));
        TransitionCommand issueCmd = new TransitionCommand("op-ti", "issue", issueId.value(), 1L, "RESOLVED",
                "resolving issue with waivers", null, null, null, null, null, "test-waive", "rule-waive");
        WriteResult.TransitionResult issueRes = op.prepare(issueCmd).execute().apply(issueCtx);
        assertThat(issueRes.to()).isEqualTo("RESOLVED");
        verify(testGate).recordWaiver(issueCtx, 701L, HistoryEntity.ISSUE, issueId.value(), P1, "RESOLVED",
                "test-waive", testWaiverStatus);
        verify(workRuleCheckGate).recordWaiver(issueCtx, 701L, HistoryEntity.ISSUE, issueId.value(), P1, "RESOLVED",
                ruleWaiverPlan);

        // 2. Task transition ACTIVE -> COMPLETED with rulesWaived
        TaskId taskId = TaskId.of("P1-T-0001");
        Task activeTask = new Task(taskId, P1, "Task 1", "p", "s", TaskState.ACTIVE, AUTHOR, null, null, 1L, T0, T0,
                AUTHOR, null);
        Task completedTask = activeTask.transitioned(TaskState.COMPLETED, T0);
        when(rows.task(taskId)).thenReturn(activeTask);
        when(rows.taskForWrite(taskId, 1L)).thenReturn(activeTask);
        when(rows.pinTask(taskId)).thenReturn(P1);
        when(rows.saveTask(any())).thenReturn(completedTask);
        when(verificationGate.requireForCompletion(any(), eq(HistoryEntity.TASK), eq(taskId.value()), eq(P1),
                eq(TaskState.COMPLETED), any())).thenReturn(Optional.empty());
        when(testGate.waiverOf(HistoryEntity.TASK, taskId.value(), P1, TaskState.COMPLETED, null)).thenReturn(null);
        when(workRuleCheckGate.waiverOf(any(), eq(HistoryEntity.TASK), eq(taskId.value()), eq(P1),
                eq(TaskState.COMPLETED), eq("rule-waive"))).thenReturn(ruleWaiverPlan);
        when(history.append(any(), any())).thenReturn(702L);

        WriteContext taskCtx = new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR), new Reason("completing"),
                new OperationKey("op-tt"));
        TransitionCommand taskCmd = new TransitionCommand("op-tt", "task", taskId.value(), 1L, "COMPLETED",
                "completing task with rule waiver", null, null, null, "00000000-0000-0000-0000-000000000001", null,
                null, "rule-waive");
        WriteResult.TransitionResult taskRes = op.prepare(taskCmd).execute().apply(taskCtx);
        assertThat(taskRes.to()).isEqualTo("COMPLETED");
        verify(workRuleCheckGate).recordWaiver(taskCtx, 702L, HistoryEntity.TASK, taskId.value(), P1, "COMPLETED",
                ruleWaiverPlan);
    }
}
