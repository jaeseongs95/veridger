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
import lombok.RequiredArgsConstructor;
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
import org.veridger.database.repository.WorkRuleReadRepository.WaiverRow;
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
@RequiredArgsConstructor
public class WorkRuleCheckGate {

    public record WaiverPlan(long rulesRev, String missingRules, String reason) {
    }

    private final WorkRuleReadRepository read;
    private final WorkRuleAckRepository ackRepo;
    private final WorkRuleAckGate ackGate;
    private final VerificationGate verificationGate;
    private final VerificationRepository verifications;
    private final Clock clock;

    /**
     * The current CHECK status of an issue or task, which the console shows before a completion. {@code passedVerification} is
     * the passing verification that {@link VerificationGate#status} gives for it, as the page that shows the status read it in
     * this transaction, or null when it gives none.
     */
    public RuleCheckStatus status(HistoryEntity entity, String targetId, ProjectId projectId,
            @Nullable String passedVerification) {
        return evaluate(null, entity, targetId, projectId, passedVerification);
    }

    /** The status that a completion is decided on: the verification is read now, inside the transaction of the write. */
    RuleCheckStatus evaluate(WriteContext ctx, HistoryEntity entity, String targetId, ProjectId projectId) {
        return evaluate(ctx, entity, targetId, projectId, null);
    }

    private @Nullable String passedVerification(WriteContext ctx, HistoryEntity entity, String targetId, ProjectId projectId) {
        VerificationGate.Status verStatus = verificationGate.status(entity, targetId, projectId, ctx);
        boolean passing = verStatus.missing() == null
                && Objects.equals(VerificationVerdict.PASS.name(), verStatus.latestVerdict());
        return passing ? verStatus.latestId() : null;
    }

    /** Without {@code ctx} (a page) the passing verification is {@code shown}; a write reads it here. */
    private RuleCheckStatus evaluate(@Nullable WriteContext ctx, HistoryEntity entity, String targetId, ProjectId projectId,
            @Nullable String shown) {
        HeadSnapshot head = ctx != null ? ctx.workRuleHead(projectId, ackGate::loadHead) : ackGate.loadHead(projectId);
        if (head.enforce() != RulesEnforce.CHECK || head.revNo() <= 0) {
            return new RuleCheckStatus(false, head.revNo(), List.of());
        }
        List<RuleVerRow> required = requiredBeforeComplete(read.rulesOfProjectRev(projectId.value(), head.revNo()));
        if (required.isEmpty()) {
            return new RuleCheckStatus(true, head.revNo(), List.of());
        }

        String latestId = ctx == null ? shown : passedVerification(ctx, entity, targetId, projectId);
        List<VerificationRepository.Item> items = List.of();
        if (latestId != null) {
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
     * Checks completion of {@code (entity, targetId)} moving to {@code to}. Returns null when every required rule is
     * checked, a {@link WaiverPlan} when the owner at the admin console gives a reason for the ones that are not, or
     * throws {@code RULES_UNCHECKED}: the reason of an agent changes nothing.
     */
    @Nullable WaiverPlan waiverOf(WriteContext ctx, HistoryEntity entity, String targetId, ProjectId projectId,
            LifecycleState to, @Nullable String waiverReason) {
        if (VerificationGate.isExempt(entity, to)) {
            return null;
        }
        RuleCheckStatus status = evaluate(ctx, entity, targetId, projectId);
        if (!status.hasMissing()) {
            return null;
        }
        List<String> tokens = status.missing().stream().map(WorkRuleCheckGate::token).toList();
        if (waiverReason == null || !ctx.session().console()) {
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

    /** The waiver that the completion of the history row {@code historyId} was recorded with; empty when it went past no rule. */
    Optional<WaiverRow> waiver(long historyId) {
        return read.findWaiver(historyId);
    }

    /** The rules that a waiver names, with their titles in the revision it was decided on. */
    List<MissingRule> waivedRules(WaiverRow waiver) {
        Set<String> tokens = Set.of(waiver.missingRules().split(","));
        return read.rulesOfProjectRev(waiver.projectId(), waiver.rulesRev()).stream()
                .map(rule -> new MissingRule(rule.ruleId(), rule.verNo(), rule.title()))
                .filter(rule -> tokens.contains(token(rule))).toList();
    }

    /** A rule in its version, as the refusal and the waiver name it. */
    private static String token(MissingRule rule) {
        return rule.ruleId() + "@v" + rule.verNo();
    }

    /** Records an immutable {@code work_rule_waiver} row bound to {@code historyId}. */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String targetId, ProjectId projectId,
            String toState, WaiverPlan plan) {
        ackRepo.insertWaiver(historyId, projectId.value(), DeliverableTarget.of(entity), targetId, toState, plan.rulesRev(),
                plan.missingRules(), plan.reason(), ctx.author().value(), clock.instant());
    }
}
