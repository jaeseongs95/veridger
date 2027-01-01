// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.DeliverableView;
import org.veridger.application.read.DetailService.IssueDetail;
import org.veridger.application.read.DetailService.SpecDetail;
import org.veridger.application.read.DetailService.TaskDetail;
import org.veridger.application.support.TestBeans;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryQueryRepository.TransitionMeta;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;

/**
 * Unit and branch coverage for {@link ReviewReversals} (M-3 fast query path and legacy fallback),
 * {@link ConsoleTransitionService#choicesForLoaded}, {@link ItemStatusService}, and {@link DetailScreens}.
 */
@VeridgerKind("UNIT")
class ReviewReversalAndDetailScreensUnitTest {

    private static final Instant T1 = Instant.parse("2026-11-10T10:00:00Z");
    private static final String REVIEWER_LOGIN = Channel.REVIEWER.login();
    private static final String AUTHOR_LOGIN = Channel.AUTHOR.login();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8938")
    @Test
    @DisplayName("the last returns of several records are read with one statement of their history")
    void lastReturnsReadTheHistoriesAtOnce() {
        HistoryRepository history = mock(HistoryRepository.class);
        VerificationRepository verifications = mock(VerificationRepository.class);
        ReviewReversals reversals = TestBeans.assemble(ReviewReversals.class, List.of(mock(DeliverableRepository.class),
                mock(IssueCaseRepository.class), mock(HistoryQueryRepository.class), history, verifications));
        List<String> ids = List.of("PRJ-I-0001", "PRJ-I-0002", "PRJ-I-0003");
        List<String> returned = ids.subList(0, 2);
        when(verifications.returnedAmong(DeliverableTarget.ISSUE, ids)).thenReturn(returned);
        when(history.findByEntityAndEntityIdInOrderById(HistoryEntity.ISSUE, returned))
                .thenReturn(List.of(returnOf(10L, "PRJ-I-0001"), returnOf(11L, "PRJ-I-0002"), returnOf(12L, "PRJ-I-0001")));

        assertThat(reversals.lastReturns(HistoryEntity.ISSUE, ids)).containsOnlyKeys("PRJ-I-0001", "PRJ-I-0002")
                .extractingByKey("PRJ-I-0001").extracting(HistoryEntry::id).isEqualTo(12L);

        verify(history, never()).findByEntityAndEntityIdOrderById(any(), anyString());
        verify(verifications, never()).lastReturn(any(), anyString());
    }

    private static HistoryEntry returnOf(long id, String issueId) {
        return new HistoryEntry(id, T1, AuthorId.OWNER, REVIEWER_LOGIN, ActorAssurance.DECLARED, HistoryEntity.ISSUE, issueId,
                HistoryOp.TRANSITION, "RESOLVED", "OPEN", null, null, "valid reason for return", null, null, null,
                OperationKey.parse("op-" + id), null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6029")
    @Test
    @DisplayName("ReviewReversals fast path uses lightweight queries and batched child checks without loading full blobs")
    void reviewReversalsFastPathAndFallback() {
        DeliverableRepository deliverables = mock(DeliverableRepository.class);
        IssueCaseRepository cases = mock(IssueCaseRepository.class);
        HistoryQueryRepository historyQueries = mock(HistoryQueryRepository.class);
        ReviewReversals fast = TestBeans.assemble(ReviewReversals.class, List.of(deliverables, cases, historyQueries,
                mock(HistoryRepository.class), mock(VerificationRepository.class)));

        String issueId = "PRJ-I-0001";
        // Missing transition -> empty
        when(historyQueries.latestTransition(HistoryEntity.ISSUE, issueId)).thenReturn(Optional.empty());
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN)).isEmpty();

        // Non-reviewer login, imported sourceRef, non-return states, mismatched current state -> empty
        for (TransitionMeta rejected : List.of(
                new TransitionMeta(10L, "RESOLVED", "OPEN", AUTHOR_LOGIN, null),
                new TransitionMeta(10L, "RESOLVED", "OPEN", REVIEWER_LOGIN, "import-1"),
                new TransitionMeta(10L, "OPEN", "RESOLVED", REVIEWER_LOGIN, null),
                new TransitionMeta(10L, "RESOLVED", "DISPUTED", REVIEWER_LOGIN, null))) {
            when(historyQueries.latestTransition(HistoryEntity.ISSUE, issueId)).thenReturn(Optional.of(rejected));
            assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN)).isEmpty();
        }

        // Valid return transition, but non-reviewer changed entity row after return -> empty
        TransitionMeta validIssueReturn = new TransitionMeta(10L, "RESOLVED", "OPEN", REVIEWER_LOGIN, null);
        when(historyQueries.latestTransition(HistoryEntity.ISSUE, issueId)).thenReturn(Optional.of(validIssueReturn));
        when(historyQueries.hasNonReviewerChangeAfter(HistoryEntity.ISSUE, issueId, 10L, REVIEWER_LOGIN))
                .thenReturn(true);
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN)).isEmpty();

        // Entity row clean, deliverable changed in one batched call -> empty
        when(historyQueries.hasNonReviewerChangeAfter(HistoryEntity.ISSUE, issueId, 10L, REVIEWER_LOGIN))
                .thenReturn(false);
        Deliverable d1 = Deliverable.record(1L, DeliverableTarget.ISSUE, issueId, CodeValue.of("code_change"),
                "ref-1", null, "summary", null, null, null, null, AuthorId.of("claude:a"), T1);
        Deliverable d2 = Deliverable.record(2L, DeliverableTarget.ISSUE, issueId, CodeValue.of("code_change"),
                "ref-2", null, "summary", null, null, null, null, AuthorId.of("claude:a"), T1);
        List<String> delivKeys = List.of(
                HistoryKey.deliverableEntityId("issue", issueId, "code_change", "ref-1"),
                HistoryKey.deliverableEntityId("issue", issueId, "code_change", "ref-2"));
        when(deliverables.findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, issueId))
                .thenReturn(List.of(d1, d2));
        when(historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.DELIVERABLE, issueId, delivKeys, 10L, null,
                REVIEWER_LOGIN)).thenReturn(true);
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN)).isEmpty();

        // Deliverable clean, case recorded after return -> empty
        when(historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.DELIVERABLE, issueId, delivKeys, 10L, null,
                REVIEWER_LOGIN)).thenReturn(false);
        IssueCase c1 = IssueCase.observe(7L, IssueId.of(issueId), "observed again", null, null, null,
                AuthorId.of("claude:a"), T1);
        when(cases.findByIssueIdOrderById(IssueId.of(issueId))).thenReturn(List.of(c1));
        when(historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.ISSUE_CASE, issueId, List.of(issueId + "|7"),
                10L, null, REVIEWER_LOGIN)).thenReturn(true);
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN)).isEmpty();

        // Both deliverables and cases clean -> standing return!
        when(historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.ISSUE_CASE, issueId, List.of(issueId + "|7"),
                10L, null, REVIEWER_LOGIN)).thenReturn(false);
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN)).contains("RESOLVED");

        // Spec and Task with empty deliverables -> standing return without child history query
        String specId = "PRJ-S-0001";
        when(historyQueries.latestTransition(HistoryEntity.SPEC, specId))
                .thenReturn(Optional.of(new TransitionMeta(20L, "COMPLETED", "ACTIVE", REVIEWER_LOGIN, null)));
        when(historyQueries.hasNonReviewerChangeAfter(HistoryEntity.SPEC, specId, 20L, REVIEWER_LOGIN))
                .thenReturn(false);
        when(deliverables.findByTargetEntityAndTargetIdOrderById(DeliverableTarget.SPEC, specId)).thenReturn(List.of());
        assertThat(fast.standingReturn(HistoryEntity.SPEC, specId, SpecStatus.ACTIVE)).contains("COMPLETED");

        String taskId = "PRJ-T-0001";
        when(historyQueries.latestTransition(HistoryEntity.TASK, taskId))
                .thenReturn(Optional.of(new TransitionMeta(30L, "COMPLETED", "ACTIVE", REVIEWER_LOGIN, null)));
        when(historyQueries.hasNonReviewerChangeAfter(HistoryEntity.TASK, taskId, 30L, REVIEWER_LOGIN))
                .thenReturn(false);
        when(deliverables.findByTargetEntityAndTargetIdOrderById(DeliverableTarget.TASK, taskId)).thenReturn(List.of());
        assertThat(fast.standingReturn(HistoryEntity.TASK, taskId, TaskState.ACTIVE)).contains("COMPLETED");

        // with the history of the record already read: the return stands while no child changed after it
        HistoryEntry returnRow = new HistoryEntry(10L, T1, AuthorId.OWNER, REVIEWER_LOGIN, ActorAssurance.DECLARED,
                HistoryEntity.ISSUE, issueId, HistoryOp.TRANSITION, "RESOLVED", "OPEN", null, null,
                "valid reason for return", null, null, null, OperationKey.parse("op-1"), null, null, null, "p1");
        when(deliverables.findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, issueId))
                .thenReturn(List.of(d1));
        when(cases.findByIssueIdOrderById(IssueId.of(issueId))).thenReturn(List.of(c1));
        when(historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.ISSUE_CASE, issueId, List.of(issueId + "|7"), 10L,
                null, REVIEWER_LOGIN)).thenReturn(false);
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN, List.of(returnRow)))
                .contains("RESOLVED");
        when(historyQueries.hasChildNonReviewerChangeBetween(HistoryEntity.ISSUE_CASE, issueId, List.of(issueId + "|7"), 10L,
                null, REVIEWER_LOGIN)).thenReturn(true);
        assertThat(fast.standingReturn(HistoryEntity.ISSUE, issueId, IssueStatus.OPEN, List.of(returnRow))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6030")
    @Test
    @DisplayName("ConsoleTransitionService.choicesForLoaded and DetailScreens reuse already-loaded detail models")
    void choicesForLoadedAndDetailScreensAvoidDuplicateEntityFetches() {
        TransitionOperation op = mock(TransitionOperation.class);
        Rows rows = mock(Rows.class);
        DeliverableRepository deliverables = mock(DeliverableRepository.class);
        ReviewReversals reversals = mock(ReviewReversals.class);
        ConsoleTransitionService console = TestBeans.assemble(ConsoleTransitionService.class, List.of(op, rows, deliverables,
                reversals, mock(WorkRuleCheckGate.class), mock(org.veridger.application.admin.OwnerAuditWriter.class),
                mock(CompletionGates.class)));

        when(reversals.standingReturn(eq(HistoryEntity.ISSUE), eq("PRJ-I-0001"), eq(IssueStatus.OPEN)))
                .thenReturn(Optional.of("RESOLVED"));
        var issueChoices = console.choicesForLoaded("issue", "PRJ-I-0001", "OPEN", 3L, true);
        assertThat(issueChoices.targets()).contains("RESOLVED", "VERIFIED").doesNotContain("MERGED", "OPEN");
        assertThat(issueChoices.reopen()).isNull();

        var verifiedSpec = console.choicesForLoaded("spec", "PRJ-S-0001", "VERIFIED", 4L, false);
        assertThat(verifiedSpec.reopen()).isEqualTo("ACTIVE");
        assertThat(verifiedSpec.targets()).doesNotContain("VERIFIED");

        var activeTask = console.choicesForLoaded("task", "PRJ-T-0001", "ACTIVE", 2L, false);
        assertThat(activeTask.targets()).contains("COMPLETED").doesNotContain("UNKNOWN", "VERIFIED", "ACTIVE");

        assertThatThrownBy(() -> console.choicesForLoaded("deliverable", "d1", "OPEN", 1L, false))
                .satisfies(refusal("entity", ValidationReason.UNKNOWN_VALUE, "deliverable"));
        verify(rows, never()).findIssue(any());
        verify(rows, never()).findSpec(any());
        verify(rows, never()).findTask(any());
        verify(deliverables, never()).findByTargetEntityAndTargetIdOrderById(any(), anyString());

        // DetailScreens uses loaded details via ItemStatusService.choices(entity, id, state, version, delivered)
        DetailService details = mock(DetailService.class);
        MilestoneService milestones = mock(MilestoneService.class);
        ItemStatusService itemStatus = mock(ItemStatusService.class);
        AttachmentPanels attachmentPanels = mock(AttachmentPanels.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        when(attributes.of(anyString())).thenReturn(new ProjectAttributes("p1", List.of(), List.of()));
        DetailScreens screens = TestBeans.assemble(DetailScreens.class, List.of(details, milestones, itemStatus,
                attachmentPanels, mock(org.veridger.application.read.VerificationReadService.class), attributes,
                mock(org.veridger.database.repository.TestScopeRepository.class),
                mock(org.veridger.database.repository.TestScopeDropRepository.class),
                mock(org.veridger.database.repository.TestCaseRepository.class),
                mock(org.veridger.database.repository.TestCompletionWaiverRepository.class),
                mock(org.veridger.application.write.TestGate.class),
                mock(org.veridger.database.repository.MilestoneRepository.class), mock(TestItemRepository.class),
                mock(SpecRepository.class), mock(TaskRepository.class), mock(RecordChecks.class),
                mock(ConsoleRetractionService.class), mock(EntityLookupRepository.class),
                mock(org.veridger.application.write.ConsoleTestService.class)));

        when(milestones.list("p1", true)).thenReturn(List.of());

        DeliverableView dv = new DeliverableView(1L, "code_change", "ref-1", null, "sum", null, null, null, null,
                "claude:a", T1);
        IssueDetail issueDetail = new IssueDetail("PRJ-I-0001", "p1", "Title", "ARC", "P1", "OPEN", null, "sym",
                "root", "claude:a", 5L, T1, "claude:a", null, null, null, List.of(dv), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), T1);
        SpecDetail specDetail = new SpecDetail("PRJ-S-0001", "p1", null, "Title", "sum", "acc", "P1", "COMPLETED",
                "claude:a", null, null, 2L, T1, T1, "claude:a", "claude:a", null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of());
        TaskDetail taskDetail = new TaskDetail("PRJ-T-0001", "p1", "Title", "purp", "succ", null, null, "ACTIVE",
                "claude:a", 3L, T1, T1, "claude:a", null, List.of(), List.of(), List.of(), List.of());

        when(details.issue("PRJ-I-0001")).thenReturn(issueDetail);
        when(details.spec("PRJ-S-0001")).thenReturn(specDetail);
        when(details.task("PRJ-T-0001")).thenReturn(taskDetail);
        ItemStatusService.Choices stubChoices = ItemStatusService.Choices.of("issue", "PRJ-I-0001", "OPEN", 5L,
                List.of("RESOLVED"), null);
        when(itemStatus.choices(anyString(), anyString(), anyString(), anyLong(), eq(true))).thenReturn(stubChoices);
        when(itemStatus.choices(anyString(), anyString(), anyString(), anyLong(), eq(false))).thenReturn(stubChoices);
        when(itemStatus.rulesCheckStatus(anyString(), anyString(), anyString(), any()))
                .thenReturn(new RuleCheckStatus(false, 0L, List.of()));

        PageModel issuePage = screens.issue("PRJ-I-0001");
        assertThat(issuePage.attributes()).containsEntry("statusChoices", stubChoices);
        screens.spec("PRJ-S-0001");
        screens.task("PRJ-T-0001");

        verify(itemStatus).choices("issue", "PRJ-I-0001", "OPEN", 5L, true);
        verify(itemStatus).choices("spec", "PRJ-S-0001", "COMPLETED", 2L, false);
        verify(itemStatus).choices("task", "PRJ-T-0001", "ACTIVE", 3L, false);
        verify(itemStatus, never()).choices(anyString(), anyString());
    }
}
