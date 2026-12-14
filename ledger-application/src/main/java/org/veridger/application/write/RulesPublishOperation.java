// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRulePublishService.DelegatedPublishOutcome;
import org.veridger.application.write.WriteResult.RulesPublishResult;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Delegated {@code PROJECT}-set publish ({@code ledger_rules_publish}, {@link Scope#RULE_PUBLISH},
 * {@code Channel.REVIEWER}). Performs a lockless pre-check before touching {@code work_rule_lock}, then acquires
 * {@code project pin -> work_rule_lock -> work_rule_set (draft_rev) -> project_rules_head -> session_grant}, checks
 * ACK against the locked head, writes immutable revisions with {@code delegated = 1}, and records {@code RULE} history
 * without {@code owner_audit} or auto-acknowledgement.
 */
@Component
public class RulesPublishOperation extends WriteOperation<RulesPublishCommand, RulesPublishResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final WorkRuleReadRepository read;
    private final WorkRulePublishService publishService;
    private final WorkRuleAckGate ackGate;

    public RulesPublishOperation(WriteGate gate, ReceiptService receipts, Rows rows, WorkRuleReadRepository read,
            WorkRulePublishService publishService, WorkRuleAckGate ackGate) {
        super(gate, receipts, ReceiptOperation.RULES_PUBLISH, RulesPublishResult.class);
        this.gate = gate;
        this.rows = rows;
        this.read = read;
        this.publishService = publishService;
        this.ackGate = ackGate;
    }

    @Override
    protected boolean enforceRulesAck() {
        return false;
    }

    @Override
    protected Lookup resolve(RulesPublishCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(),
                Scope.RULE_PUBLISH)));
    }

    @Override
    protected Prepared<RulesPublishResult> prepare(RulesPublishCommand c) {
        ProjectId projectId = ProjectId.of(c.projectId());
        if (c.expectedDraftRev() == null || c.expectedDraftRev() < 0) {
            throw ValidationException.invalid("expected_draft_rev", ValidationReason.REQUIRED);
        }
        long expectedDraftRev = c.expectedDraftRev();
        String reason = WorkRuleText.requiredReason("reason", c.reason());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", projectId.value())
                .text("expected_draft_rev", Long.toString(expectedDraftRev));
        return new Prepared<>(payload, ctx -> execute(ctx, projectId, expectedDraftRev, reason));
    }

    private RulesPublishResult execute(WriteContext ctx, ProjectId projectId, long expectedDraftRev, String reason) {
        // Lockless pre-check BEFORE touching work_rule_lock sentinel (keeps sentinel n unchanged on fast failures)
        gate.requireLive(ctx.author(), new Target(projectId, Scope.RULE_PUBLISH));
        SetRow preSet = read.findProjectSet(projectId.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", projectId.value())));
        if (preSet.draftRev() != expectedDraftRev) {
            throw Rows.versionConflict("work_rule_set", preSet.setCode(), expectedDraftRev, preSet.draftRev());
        }
        for (DraftRow draft : read.draftsOfSet(preSet.setCode())) {
            if (Objects.equals(ctx.author().value(), draft.originAuthor())) {
                throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
            }
        }

        // Canonical lock order: project pin -> work_rule_lock -> work_rule_set -> project_rules_head -> session_grant
        ctx.pinProject(rows, projectId);
        DelegatedPublishOutcome outcome = publishService.publishDelegatedProjectSet(projectId.value(),
                preSet.setCode(), expectedDraftRev, reason, ctx.author().value(),
                (lockedRev, lockedSha) -> ackGate.requireAcknowledgedForLockedHead(ctx.author(), projectId, lockedRev,
                        lockedSha));
        ctx.authorize(gate, List.of(new Target(projectId, Scope.RULE_PUBLISH)));

        publishService.appendRuleHistory(ctx, projectId.value(), outcome.result().setRevNo(),
                outcome.changedVersions(), outcome.retiredRuleIds());

        AffectedProjectRev projRev = outcome.result().affectedProjects().getFirst();
        return new RulesPublishResult(WriteStatus.COMMITTED, projectId.value(), outcome.result().setCode(),
                outcome.result().setRevNo(), outcome.result().setSha256(), projRev.rulesRev(), projRev.rulesSha256(),
                outcome.result().newVersions(), ctx.author().value(), ctx.login());
    }
}
