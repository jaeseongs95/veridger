// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.write.WriteResult.RuleProposeResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleId;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalId;
import org.veridger.domain.workrule.WorkRuleProposalTarget;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetCode;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Records an agent work-rule proposal ({@code ledger_rule_propose}, {@link Scope#RULE_PROPOSE}).
 * Lock order: {@code project pin -> work_rule_set (target set_code) -> session_grant}.
 */
@Component
public class RuleProposeOperation extends WriteOperation<RuleProposeCommand, RuleProposeResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final WorkRuleReadRepository read;
    private final WorkRuleMutationRepository mut;
    private final CommonCodeRepository codes;
    private final WorkRuleDraftService draftService;
    private final HistoryWriter history;
    private final Clock clock;

    public RuleProposeOperation(WriteGate gate, ReceiptService receipts, Rows rows, WorkRuleReadRepository read,
            WorkRuleMutationRepository mut, CommonCodeRepository codes, WorkRuleDraftService draftService,
            HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.RULE_PROPOSE, RuleProposeResult.class);
        this.gate = gate;
        this.rows = rows;
        this.read = read;
        this.mut = mut;
        this.codes = codes;
        this.draftService = draftService;
        this.history = history;
        this.clock = clock;
    }

    @Override
    protected Resolution resolve(RuleProposeCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.RULE_PROPOSE));
    }

    @Override
    protected Prepared<RuleProposeResult> prepare(RuleProposeCommand c) {
        ProjectId projectId = ProjectId.of(c.projectId());
        WorkRuleSetCode setCode = WorkRuleSetCode.of(c.setCode());
        WorkRuleDraftAction action = Tokens.parse("action", c.action(), WorkRuleDraftAction.values());
        String reason = Reason.validated(c.reason());
        String targetRuleId = null;
        if (action == WorkRuleDraftAction.ADD) {
            if (c.targetRuleId() != null && !c.targetRuleId().isBlank()) {
                throw ValidationException.invalid("target_rule_id", ValidationReason.EXISTS_ONLY_FOR, "CHANGE, RETIRE");
            }
        } else {
            targetRuleId = WorkRuleId.of(c.targetRuleId()).value();
        }
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", projectId.value())
                .text("set_code", setCode.value())
                .text("action", action.name())
                .text("target_rule_id", targetRuleId)
                .text("title", c.title())
                .text("body", c.body())
                .text("level", c.level())
                .with("phases", c.phases() == null ? null : new CanonicalPayload.Items(
                        c.phases().stream().<CanonicalPayload>map(
                                p -> p == null ? new CanonicalPayload.Items(List.of())
                                        : new CanonicalPayload.Text(p)).toList()))
                .text("role", c.role())
                .text("kind", c.kind())
                .text("adr_ref", c.adrRef())
                .text("source_quote", c.sourceQuote())
                .text("overrides_rule_id", c.overridesRuleId());
        String resolvedTarget = targetRuleId;
        return new Prepared<>(payload, ctx -> execute(ctx, projectId, setCode, action, resolvedTarget, c, reason));
    }

    private RuleProposeResult execute(WriteContext ctx, ProjectId projectId, WorkRuleSetCode setCode,
            WorkRuleDraftAction action, @Nullable String targetRuleId, RuleProposeCommand c, String reason) {
        ctx.pinProject(rows, projectId);
        if (!mut.lockSet(setCode.value())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode.value()));
        }
        SetRow set = read.findSet(setCode.value()).orElseThrow();
        if (set.state() != WorkRuleSetState.ACTIVE || !setAppliesToProject(set, projectId.value())) {
            ValidationException notApplicable = ValidationException.invalid("set_code",
                    ValidationReason.WORK_RULE_SET_NOT_APPLICABLE, setCode.value());
            throw set.projectId() == null ? notApplicable : gate.elsewhere(ctx.session(),
                    new Resolution.Found(ProjectId.of(set.projectId()), "work_rule_set", setCode.value()), notApplicable);
        }

        Long baseVerNo = null;
        WorkRuleLevel level = null;
        WorkRuleRole role = null;
        String kindCode = null;
        String adrRef = null;
        String sourceQuote = null;
        String overridesRuleId = null;
        String title = null;
        String body = null;
        List<WorkRulePhase> phases = null;

        if (action == WorkRuleDraftAction.ADD) {
            level = Tokens.parse("level", c.level(), WorkRuleLevel.values());
            role = Tokens.parse("role", c.role(), WorkRuleRole.values());
            phases = WorkRulePhase.parseRequired(c.phases());
            CodeValue kind = CodeValue.of(c.kind());
            codes.catalog(CodeGroup.WORK_RULE_KIND).check("kind", kind, null);
            kindCode = kind.value();
            adrRef = draftService.validateAdrRef(set.setCode(), c.adrRef());
            sourceQuote = WorkRuleText.optionalSourceQuote(c.sourceQuote());
            if (c.overridesRuleId() != null && !c.overridesRuleId().isBlank()) {
                overridesRuleId = WorkRuleId.of(c.overridesRuleId()).value();
                if (isForeign(overridesRuleId, projectId.value())) {
                    throw ValidationException.invalid("overrides_rule_id", ValidationReason.WORK_RULE_OVERRIDE_INVALID,
                            overridesRuleId);
                }
            }
            title = WorkRuleText.requiredTitle(c.title());
            body = WorkRuleText.requiredBody(c.body());
        } else {
            String existingRuleId = Objects.requireNonNull(targetRuleId);
            RuleRow rule = read.findRule(existingRuleId)
                    .orElseThrow(() -> ValidationException.invalid("target_rule_id",
                            ValidationReason.WORK_RULE_WRONG_SET, existingRuleId));
            if (!Objects.equals(rule.setCode(), setCode.value())) {
                throw ValidationException.invalid("target_rule_id", ValidationReason.WORK_RULE_WRONG_SET,
                        existingRuleId);
            }
            baseVerNo = rule.verNo();
            if (action == WorkRuleDraftAction.CHANGE) {
                RuleVerRow latest = read.findRuleVer(existingRuleId, rule.verNo()).orElseThrow();
                level = c.level() == null ? latest.level() : Tokens.parse("level", c.level(), WorkRuleLevel.values());
                role = c.role() == null ? latest.role() : Tokens.parse("role", c.role(), WorkRuleRole.values());
                phases = c.phases() == null ? latest.phases() : WorkRulePhase.parseRequired(c.phases());
                if (c.kind() == null) {
                    kindCode = latest.kindCode();
                } else {
                    CodeValue kind = CodeValue.of(c.kind());
                    codes.catalog(CodeGroup.WORK_RULE_KIND).check("kind", kind, null);
                    kindCode = kind.value();
                }
                if (c.adrRef() == null) {
                    adrRef = latest.adrRef();
                } else if (!c.adrRef().isBlank()) { // a blank value clears it: adrRef stays null
                    adrRef = draftService.validateAdrRef(set.setCode(), c.adrRef());
                }
                if (c.sourceQuote() == null) {
                    sourceQuote = latest.sourceQuote();
                } else if (!c.sourceQuote().isBlank()) { // a blank value clears it: sourceQuote stays null
                    sourceQuote = WorkRuleText.optionalSourceQuote(c.sourceQuote());
                }
                if (c.overridesRuleId() == null) {
                    overridesRuleId = latest.overridesRuleId();
                } else if (!c.overridesRuleId().isBlank()) { // a blank value clears it: overridesRuleId stays null
                    overridesRuleId = WorkRuleId.of(c.overridesRuleId()).value();
                    if (Objects.equals(overridesRuleId, targetRuleId) || isForeign(overridesRuleId, projectId.value())) {
                        throw ValidationException.invalid("overrides_rule_id",
                                ValidationReason.WORK_RULE_OVERRIDE_INVALID, overridesRuleId);
                    }
                }
                title = c.title() == null ? latest.title() : WorkRuleText.requiredTitle(c.title());
                body = c.body() == null ? latest.body() : WorkRuleText.requiredBody(c.body());
            }
        }

        ctx.authorize(gate, List.of(new Target(projectId, Scope.RULE_PROPOSE)));

        long seq = mut.nextProposalNo(setCode.value());
        String proposalId = WorkRuleProposalId.of(setCode, seq).value();
        Instant now = clock.instant();
        mut.insertProposal(proposalId, projectId.value(), setCode.value(),
                new WorkRuleProposalTarget(action, targetRuleId, baseVerNo), level, role, kindCode, adrRef, sourceQuote,
                overridesRuleId, title, body, phases, reason, ctx.author().value(), now);

        ChangeSet changes = ChangeSet.empty()
                .with("set_code", null, setCode.value())
                .with("action", null, action.name())
                .with("target_rule_id", null, targetRuleId);
        long historyId = history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.RULE_PROPOSAL, proposalId,
                HistoryOp.CREATE, changes).withProject(projectId.value()));
        return new RuleProposeResult(WriteStatus.COMMITTED, proposalId, projectId.value(), setCode.value(),
                action.name(), historyId, ctx.author().value(), ctx.login());
    }

    /** Whether no set for the project has the rule: a rule of another project is answered as one that is not there. */
    private boolean isForeign(String ruleId, String projectId) {
        return read.findRule(ruleId).flatMap(rule -> read.findSet(rule.setCode()))
                .filter(set -> setAppliesToProject(set, projectId)).isEmpty();
    }

    private boolean setAppliesToProject(SetRow set, String projectId) {
        if (set.kind() == WorkRuleSetKind.PROJECT) {
            return Objects.equals(projectId, set.projectId());
        }
        if (set.allProjects()) {
            return true;
        }
        return read.linkedSetsOfProject(projectId).stream()
                .anyMatch(link -> Objects.equals(link.setCode(), set.setCode()));
    }
}
