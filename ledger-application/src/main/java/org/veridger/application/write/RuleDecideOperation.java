// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.write.WriteResult.RuleDecideResult;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.ProposalRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.workrule.RuleProposalDecision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleProposalId;
import org.veridger.domain.workrule.WorkRuleProposalState;

/**
 * Delegated proposal decision ({@code ledger_rule_decide}, {@link Scope#RULE_PUBLISH}, {@code Channel.REVIEWER}).
 * Scope is strictly the target project's {@code PROJECT} rule set. Enforces:
 * <ul>
 *   <li>No decision on shared or global sets ({@code SESSION_NOT_GRANTED}).</li>
 *   <li>No self-approval ({@code SAME_SESSION}).</li>
 *   <li>Target rule set re-verification ({@code VALIDATION_FAILED}) and staleness check ({@code VERSION_CONFLICT}).</li>
 *   <li>No replacement of the draft that another proposal left on the rule ({@code DRAFT_EXISTS}).</li>
 *   <li>Owner-only protection for rules overriding external sets and owner-authored drafts ({@code SESSION_NOT_GRANTED}).</li>
 *   <li>Lock order: {@code project pin -> work_rule_set -> proposal -> session_grant}, with lockless ACK evaluated
 *       after the set lock.</li>
 * </ul>
 */
@Component
public class RuleDecideOperation extends WriteOperation<RuleDecideCommand, RuleDecideResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final WorkRuleReadRepository read;
    private final WorkRuleMutationRepository mut;
    private final WorkRuleDraftService draftService;
    private final WorkRuleAckGate ackGate;
    private final HistoryWriter history;
    private final Clock clock;

    public RuleDecideOperation(WriteGate gate, ReceiptService receipts, Rows rows, WorkRuleReadRepository read,
            WorkRuleMutationRepository mut, WorkRuleDraftService draftService, WorkRuleAckGate ackGate,
            HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.RULE_DECIDE, RuleDecideResult.class);
        this.gate = gate;
        this.rows = rows;
        this.read = read;
        this.mut = mut;
        this.draftService = draftService;
        this.ackGate = ackGate;
        this.history = history;
        this.clock = clock;
    }

    @Override
    protected boolean enforceRulesAck() {
        return false;
    }

    @Override
    protected Resolution resolve(RuleDecideCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.RULE_PUBLISH));
    }

    @Override
    protected Prepared<RuleDecideResult> prepare(RuleDecideCommand c) {
        ProjectId projectId = ProjectId.of(c.projectId());
        WorkRuleProposalId proposalId = WorkRuleProposalId.of(c.proposalId());
        RuleProposalDecision decision = RuleProposalDecision.parse("decision", c.decision());
        boolean accept = decision == RuleProposalDecision.ACCEPT;
        String reason = Reason.validated(c.reason());
        if (c.expectedVersion() == null || c.expectedVersion() < 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        long expectedVersion = c.expectedVersion();
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", projectId.value())
                .text("proposal_id", proposalId.value())
                .text("decision", decision.token())
                .text("expected_version", Long.toString(expectedVersion));
        return new Prepared<>(payload, ctx -> execute(ctx, projectId, proposalId.value(), accept, reason,
                expectedVersion));
    }

    private RuleDecideResult execute(WriteContext ctx, ProjectId projectId, String proposalId, boolean accept,
            String reason, long expectedVersion) {
        ctx.pinProject(rows, projectId);
        SetRow projectSet = read.findProjectSet(projectId.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", projectId.value())));
        ProposalRow initial = read.findProposal(proposalId)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_proposal", proposalId)));
        if (!Objects.equals(initial.setCode(), projectSet.setCode())
                || !Objects.equals(initial.projectId(), projectId.value())) {
            throw gate.elsewhere(ctx.session(), new Resolution.Found(ProjectId.of(initial.projectId()), "work_rule_proposal", proposalId),
                    new TrustException(TrustCode.SESSION_NOT_GRANTED,
                            List.of(ctx.author().value(), Scope.RULE_PUBLISH.token(), projectId.value())));
        }

        boolean locked = accept ? mut.lockSetForDraft(projectSet.setCode()) : mut.lockSet(projectSet.setCode());
        if (!locked) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", projectSet.setCode()));
        }
        // ACK evaluated AFTER acquiring the set lock (head read locklessly)
        ackGate.requireAcknowledged(ctx.author(), ctx.session().channel(), ctx.session().console(), List.of(projectId),
                ctx.workRuleHeads());

        ProposalRow proposal = read.findProposal(proposalId).orElseThrow();
        if (proposal.state() != WorkRuleProposalState.PENDING || proposal.version() != expectedVersion) {
            throw Rows.versionConflict("work_rule_proposal", proposalId, expectedVersion, proposal.version());
        }
        if (Objects.equals(ctx.author().value(), proposal.proposedBy())) {
            throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
        }
        if (proposal.overridesRuleId() != null) {
            Optional<RuleRow> proposedOvrTarget = read.findRule(proposal.overridesRuleId());
            if (proposedOvrTarget.isPresent()
                    && !Objects.equals(proposedOvrTarget.orElseThrow().setCode(), projectSet.setCode())) {
                throw new TrustException(TrustCode.SESSION_NOT_GRANTED,
                        List.of(ctx.author().value(), Scope.RULE_PUBLISH.token(), projectId.value()));
            }
        }
        if (proposal.action() != WorkRuleDraftAction.ADD) {
            String targetRuleId = Objects.requireNonNull(proposal.targetRuleId());
            RuleRow targetRule = read.findRule(targetRuleId)
                    .orElseThrow(() -> ValidationException.invalid("target_rule_id",
                            ValidationReason.WORK_RULE_WRONG_SET, targetRuleId));
            if (!Objects.equals(targetRule.setCode(), projectSet.setCode())) {
                throw ValidationException.invalid("target_rule_id", ValidationReason.WORK_RULE_WRONG_SET,
                        targetRuleId);
            }
            if (proposal.baseVerNo() == null || !Objects.equals(proposal.baseVerNo(), targetRule.verNo())) {
                throw Rows.versionConflict("work_rule", targetRule.ruleId(),
                        proposal.baseVerNo() == null ? 0L : proposal.baseVerNo(), targetRule.verNo());
            }
            Optional<RuleVerRow> currentVer = read.findRuleVer(targetRule.ruleId(), targetRule.verNo());
            if (currentVer.isPresent() && currentVer.orElseThrow().overridesRuleId() != null) {
                Optional<RuleRow> ovrTarget = read.findRule(currentVer.orElseThrow().overridesRuleId());
                if (ovrTarget.isPresent()
                        && !Objects.equals(ovrTarget.orElseThrow().setCode(), projectSet.setCode())) {
                    throw new TrustException(TrustCode.SESSION_NOT_GRANTED,
                            List.of(ctx.author().value(), Scope.RULE_PUBLISH.token(), projectId.value()));
                }
            }
            if (accept) {
                Optional<DraftRow> existingDraft = read.findDraft(targetRuleId);
                if (existingDraft.isPresent() && existingDraft.orElseThrow().originAuthor() == null) {
                    throw new TrustException(TrustCode.SESSION_NOT_GRANTED,
                            List.of(ctx.author().value(), Scope.RULE_PUBLISH.token(), projectId.value()));
                }
            }
        }

        WorkRuleProposalState nextState = accept ? WorkRuleProposalState.ACCEPTED : WorkRuleProposalState.REJECTED;
        Instant now = clock.instant();
        if (!mut.decideProposal(proposalId, nextState, ctx.author().value(), now, reason, expectedVersion)) {
            throw Rows.versionConflict("work_rule_proposal", proposalId, expectedVersion, -1L);
        }
        if (accept) {
            draftService.applyAcceptedProposalToDraft(projectSet.setCode(), proposalId);
        }

        ctx.authorize(gate, List.of(new Target(projectId, Scope.RULE_PUBLISH)));

        long draftRev = read.findSet(projectSet.setCode()).orElseThrow().draftRev();
        ChangeSet changes = ChangeSet.empty()
                .with("state", WorkRuleProposalState.PENDING.name(), nextState.name())
                .with("decided_by", null, ctx.author().value())
                .with("draft_rev", null, Long.toString(draftRev));
        long historyId = history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.RULE_PROPOSAL, proposalId,
                HistoryOp.TRANSITION, changes)
                .withStates(WorkRuleProposalState.PENDING.name(), nextState.name())
                .withProject(projectId.value()));
        return new RuleDecideResult(WriteStatus.COMMITTED, proposalId, projectId.value(), projectSet.setCode(),
                nextState.name(), draftRev, historyId, ctx.author().value(), ctx.login());
    }
}
