// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

class CriterionProjectPinRaceTest {

    private static final ProjectId P1 = ProjectId.of("proj-a");
    private static final ProjectId P2 = ProjectId.of("proj-b");
    private static final CriterionId CRITERION_ID = CriterionId.of("PRJ-C-0001");
    private static final SpecId SPEC_ID = SpecId.of("PRJ-S-0001");
    private static final TaskId TASK_ID = TaskId.of("PRJ-T-0001");
    private static final WriteContext CTX = new WriteContext(
            new GateSession(AuthorId.of("claude:race-test"), Channel.AUTHOR),
            Reason.of("verify tier-1 project pin before criterion pin"),
            OperationKey.parse(UUID.randomUUID().toString()));
    private static final Criterion CRITERION_IN_P1 = new Criterion(
            CRITERION_ID, P1, "ms-1", "Release", "G-1", "Gate text", CriterionState.PLANNED, 1L,
            AuthorId.of("claude:race-test"), null);

    @Test
    @DisplayName("TransitionOperation pins Tier-1 project before Tier-5 criterion and rejects concurrent project move")
    void transitionPinsProjectFirstAndRejectsConcurrentMove() {
        Rows rows = mock(Rows.class);
        when(rows.criterion(CRITERION_ID)).thenReturn(CRITERION_IN_P1);
        when(rows.pinCriterion(CRITERION_ID)).thenReturn(P2);

        TransitionOperation op = new TransitionOperation(
                mock(WriteGate.class), mock(ReceiptService.class), rows,
                mock(DeliverableRepository.class), mock(IssueCaseRepository.class), mock(MergeChainRepository.class),
                mock(MilestoneRepository.class), mock(HistoryRepository.class), mock(HistoryQueryRepository.class),
                mock(HistoryWriter.class), mock(LedgerJson.class), mock(AttachmentLinks.class),
                mock(ReviewReversals.class), mock(VerificationGate.class), mock(TestGate.class),
                mock(WorkRuleCheckGate.class),
                Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));

        var prepared = op.prepare(new TransitionCommand(
                CTX.operationKey().value(), "criterion", CRITERION_ID.value(), 1L, "ACTIVE",
                CTX.reason().text(), null, null, null, null));

        assertThatThrownBy(() -> prepared.execute().apply(CTX))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        InOrder order = inOrder(rows);
        order.verify(rows).pinProject(P1);
        order.verify(rows).pinCriterion(CRITERION_ID);
    }

    @Test
    @DisplayName("LinkOperation pins Tier-1 project before Tier-3/4/5 entities and rejects concurrent criterion move")
    void linkPinsProjectFirstAndRejectsConcurrentMove() {
        Rows rows = mock(Rows.class);
        when(rows.criterion(CRITERION_ID)).thenReturn(CRITERION_IN_P1);
        when(rows.pinSpec(SPEC_ID)).thenReturn(P1);
        when(rows.pinTask(TASK_ID)).thenReturn(P1);
        when(rows.pinCriterion(CRITERION_ID)).thenReturn(P2);

        LinkOperation op = new LinkOperation(
                mock(WriteGate.class), mock(ReceiptService.class), rows,
                mock(CommonCodeRepository.class), mock(LinkRepository.class), mock(MilestoneRepository.class),
                mock(org.veridger.database.repository.WorkRuleReadRepository.class),
                mock(org.veridger.application.workrule.WorkRuleAckGate.class),
                mock(HistoryRepository.class), mock(HistoryWriter.class),
                mock(TestCaseRepository.class), mock(TestCaseSpecs.class), mock(TestRunRepository.class),
                mock(TestWaiverRepository.class),
                mock(TestMilestonePin.class), mock(TestMilestones.class), mock(TestScopes.class),
                mock(TestTags.class), mock(TestStandings.class), mock(ProjectAttributeService.class),
                Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));

        var specPrepared = op.prepare(new LinkCommand(
                CTX.operationKey().value(), "criterion_spec", CRITERION_ID.value(), SPEC_ID.value(),
                CTX.reason().text(), false));
        assertThatThrownBy(() -> specPrepared.execute().apply(CTX))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        InOrder specOrder = inOrder(rows);
        specOrder.verify(rows).pinProject(P1);
        specOrder.verify(rows).pinSpec(SPEC_ID);
        specOrder.verify(rows).pinCriterion(CRITERION_ID);

        var taskPrepared = op.prepare(new LinkCommand(
                CTX.operationKey().value(), "criterion_task", CRITERION_ID.value(), TASK_ID.value(),
                CTX.reason().text(), false));
        assertThatThrownBy(() -> taskPrepared.execute().apply(CTX))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        InOrder taskOrder = inOrder(rows);
        taskOrder.verify(rows).pinProject(P1);
        taskOrder.verify(rows).pinTask(TASK_ID);
        taskOrder.verify(rows).pinCriterion(CRITERION_ID);
    }
}
