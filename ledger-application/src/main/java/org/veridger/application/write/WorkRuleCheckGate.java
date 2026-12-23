// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleAckRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;

/**
 * Lockless completion rule-check gate ({@code rules_enforce = CHECK}): verifies that every active, non-overridden
 * {@code MUST} + {@code BEFORE_COMPLETE} + ({@code AUTHOR}|{@code ALL}) rule at the cached project head revision has
 * a matching {@code PASS} or {@code NA} item with exact {@code rule_id} and {@code rule_ver_no} in the standing
 * passing verification selected by {@link VerificationGate}. Uses ONLY {@link WorkRuleReadRepository} and
 * {@link WorkRuleAckRepository} — never mutates {@code project_rules_head}.
 */
@Component
public class WorkRuleCheckGate {

    public record WaiverPlan(long rulesRev, String missingRules, String reason) {
    }

    private final WorkRuleReadRepository read;
    private final WorkRuleAckRepository ackRepo;
    private final WorkRuleAckGate ackGate;
    private final VerificationGate verificationGate;
    private final VerificationRepository verifications;
    private final Clock clock;

    public WorkRuleCheckGate(WorkRuleReadRepository read, WorkRuleAckRepository ackRepo, WorkRuleAckGate ackGate,
            VerificationGate verificationGate, VerificationRepository verifications, Clock clock) {
        this.read = read;
        this.ackRepo = ackRepo;
        this.ackGate = ackGate;
        this.verificationGate = verificationGate;
        this.verifications = verifications;
        this.clock = clock;
    }

    /** Evaluates current CHECK status for an issue or task (used by both completions and owner console warnings). */
    public RuleCheckStatus status(HistoryEntity entity, String targetId, ProjectId projectId) {
        return evaluate(null, entity, targetId, projectId);
    }

    RuleCheckStatus evaluate(@Nullable WriteContext ctx, HistoryEntity entity, String targetId, ProjectId projectId) {
        HeadSnapshot head = ctx != null ? ctx.workRuleHead(projectId, ackGate::loadHead) : ackGate.loadHead(projectId);
        if (head.enforce() != RulesEnforce.CHECK || head.revNo() <= 0) {
            return new RuleCheckStatus(false, head.revNo(), List.of());
        }
        List<RuleVerRow> required = requiredBeforeComplete(read.rulesOfProjectRev(projectId.value(), head.revNo()));
        if (required.isEmpty()) {
            return new RuleCheckStatus(true, head.revNo(), List.of());
        }

        VerificationGate.Status verStatus = verificationGate.status(entity, targetId, projectId, ctx);
        String latestId = verStatus.latestId();
        boolean verPassing = verStatus.missing() == null && latestId != null
                && Objects.equals(VerificationVerdict.PASS.name(), verStatus.latestVerdict());
        List<VerificationRepository.Item> items = List.of();
        if (verPassing) {
            Optional<List<VerificationRepository.Item>> batchItems = ctx == null
                    ? Optional.empty() : ctx.batchVerificationItems(latestId);
            items = batchItems.isPresent() ? batchItems.orElseThrow() : verifications.items(latestId);
        }
        return new RuleCheckStatus(true, head.revNo(), missingRules(required, items));
    }

    /** The required rules that {@code items} (the items of a passing verification, or none) do not check in their version. */
    private static List<MissingRule> missingRules(List<RuleVerRow> required, List<VerificationRepository.Item> items) {
        List<MissingRule> missing = new ArrayList<>();
        for (RuleVerRow rule : required) {
            boolean checked = false;
            for (VerificationRepository.Item item : items) {
                if (Objects.equals(rule.ruleId(), item.ruleId())
                        && Objects.equals(rule.verNo(), item.ruleVerNo())
                        && (item.outcome() == CheckOutcome.PASS || item.outcome() == CheckOutcome.NA)) {
                    checked = true;
                    break;
                }
            }
            if (!checked) {
                missing.add(new MissingRule(rule.ruleId(), rule.verNo(), rule.title()));
            }
        }
        return List.copyOf(missing);
    }

    /** The MUST rules that an author checks before completion, without the rules that another rule of the revision overrides. */
    private static List<RuleVerRow> requiredBeforeComplete(List<RuleVerRow> allRules) {
        Set<String> overridden = WorkRuleReadService.overriddenRuleIds(allRules, RuleVerRow::ruleId,
                RuleVerRow::overridesRuleId);
        List<RuleVerRow> required = new ArrayList<>();
        for (RuleVerRow r : allRules) {
            if (!overridden.contains(r.ruleId())
                    && r.level() == WorkRuleLevel.MUST
                    && r.phases().contains(WorkRulePhase.BEFORE_COMPLETE)
                    && (r.role() == WorkRuleRole.AUTHOR || r.role() == WorkRuleRole.ALL)) {
                required.add(r);
            }
        }
        return required;
    }

    /**
     * Checks completion of {@code (entity, targetId)} moving to {@code to}. Returns null when allowed without waiver
     * (or for owner console transitions, which never block), returns a {@link WaiverPlan} when waived, or throws
     * {@code RULES_UNCHECKED}.
     */
    @Nullable WaiverPlan waiverOf(@Nullable WriteContext ctx, HistoryEntity entity, String targetId, ProjectId projectId,
            LifecycleState to, @Nullable String waiverReason) {
        if (VerificationGate.isExempt(entity, to)) {
            return null;
        }
        if (ctx != null && ctx.session().console()) {
            return null;
        }
        RuleCheckStatus status = evaluate(ctx, entity, targetId, projectId);
        if (!status.hasMissing()) {
            return null;
        }
        List<String> tokens = status.missing().stream()
                .map(m -> m.ruleId() + "@v" + m.verNo())
                .toList();
        if (waiverReason == null) {
            Map<String, List<String>> details = new LinkedHashMap<>();
            details.put("project_id", List.of(projectId.value()));
            details.put("rules_rev", List.of(Long.toString(status.rulesRev())));
            details.put("missing_rules", tokens);
            throw new TransitionException(TransitionCode.RULES_UNCHECKED,
                    List.of(entity.token(), targetId, String.join(", ", tokens), Long.toString(status.rulesRev())),
                    details);
        }
        return new WaiverPlan(status.rulesRev(), String.join(",", tokens), waiverReason);
    }

    /** Records an immutable {@code work_rule_waiver} row bound to {@code historyId} (deferred inside a batch). */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String targetId, ProjectId projectId,
            String toState, WaiverPlan plan) {
        java.time.Instant now = clock.instant();
        String by = ctx.author().value();
        DeliverableTarget kind = DeliverableTarget.of(entity);
        BatchBuffer batch = ctx.batch();
        if (batch != null) {
            batch.afterHistory(historyId, realId -> ackRepo.insertWaiver(realId, projectId.value(), kind,
                    targetId, toState, plan.rulesRev(), plan.missingRules(), plan.reason(), by, now));
        } else {
            ackRepo.insertWaiver(historyId, projectId.value(), kind, targetId, toState, plan.rulesRev(),
                    plan.missingRules(), plan.reason(), by, now);
        }
    }
}
