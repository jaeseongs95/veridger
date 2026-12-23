// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleText;

/**
 * Lockless acknowledgement gate for project work rules ({@code rules_enforce = ACK | CHECK}).
 * Uses ONLY {@link WorkRuleReadRepository} and {@link WorkRuleEnforcementPolicy} — never acquires any lock on
 * {@code project_rules_head} and never depends on {@code WorkRuleMutationRepository}.
 */
@Component
public class WorkRuleAckGate {

    private final WorkRuleReadRepository read;
    private final WorkRuleEnforcementPolicy policy;

    public WorkRuleAckGate(WorkRuleReadRepository read, WorkRuleEnforcementPolicy policy) {
        this.read = read;
        this.policy = policy;
    }

    /** Loads a single lockless {@link HeadSnapshot} for {@code projectId}. */
    public HeadSnapshot loadHead(ProjectId projectId) {
        RulesEnforce enforce = policy.currentForGate(projectId.value());
        HeadRow head = read.findHead(projectId.value())
                .orElse(new HeadRow(projectId.value(), 0L, null, 0L));
        int activeCount = head.revNo() <= 0 ? 0
                : read.countActiveRulesInProjectRev(projectId.value(), head.revNo());
        return new HeadSnapshot(projectId.value(), head.revNo(), head.sha256(), enforce, activeCount);
    }

    /**
     * Checks that {@code author} has acknowledged the current rules revision for every project in {@code projects}
     * where {@code rules_enforce} is {@code ACK} or {@code CHECK} and at least one active rule exists.
     */
    public void requireAcknowledged(AuthorId author, Channel channel, boolean console,
            @Nullable Collection<ProjectId> projects, @Nullable WorkRuleHeadCache cache) {
        if (console || channel == Channel.ADMIN || projects == null || projects.isEmpty()) {
            return;
        }
        TreeSet<ProjectId> sorted = new TreeSet<>(LockOrder.PROJECT);
        sorted.addAll(projects);
        for (ProjectId projectId : sorted) {
            HeadSnapshot snap = cache != null ? cache.getOrLoad(projectId, this::loadHead) : loadHead(projectId);
            verifySnapshot(author, snap);
        }
    }

    /**
     * Checks acknowledgement against an already-locked {@code project_rules_head} revision (used by
     * {@code RulesPublishOperation} immediately after locking head so concurrent publishes cannot bypass ACK).
     */
    public void requireAcknowledgedForLockedHead(AuthorId author, ProjectId projectId, long revNo,
            @Nullable String sha256) {
        RulesEnforce enforce = policy.currentForGate(projectId.value());
        int activeCount = revNo <= 0 ? 0 : read.countActiveRulesInProjectRev(projectId.value(), revNo);
        verifySnapshot(author, new HeadSnapshot(projectId.value(), revNo, sha256, enforce, activeCount));
    }

    private void verifySnapshot(AuthorId author, HeadSnapshot snap) {
        if (snap.enforce() == RulesEnforce.NONE || snap.revNo() <= 0 || snap.activeRuleCount() == 0) {
            return;
        }
        if (read.hasAck(snap.projectId(), author.value(), snap.revNo())) {
            return;
        }
        // a revision above 0 always has its digest (the constraint of project_rules_head)
        String sha256 = Objects.requireNonNull(snap.sha256(), "sha256");
        Map<String, List<String>> details = new LinkedHashMap<>();
        details.put("project_id", List.of(snap.projectId()));
        details.put("current_rev", List.of(Long.toString(snap.revNo())));
        details.put("rules_sha256", List.of(sha256));
        details.put("min_hook_version", List.of(WorkRuleText.MIN_HOOK_VERSION));
        details.put("how_to_ack", List.of("Call ledger_rules(project) then ledger_rules_ack(project_id, rules_rev, rules_sha256)"));
        throw new TransitionException(TransitionCode.RULES_NOT_ACKNOWLEDGED,
                List.of(snap.projectId(), Long.toString(snap.revNo()), sha256, WorkRuleText.MIN_HOOK_VERSION), details);
    }
}
