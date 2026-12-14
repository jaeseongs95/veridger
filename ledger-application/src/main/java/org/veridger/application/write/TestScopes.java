// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestWaiverState;
import org.springframework.stereotype.Component;

/**
 * The test scopes of the issues and tasks of a milestone against a plan: which cases the selectors of an owner pick from the
 * enabled members of a revision, which open owners a new revision would take cases from (such a revision waits for a
 * reviewer), and the work that follows when a revision becomes the head: the membership counted again and the waivers of the
 * cases that left the plan ended. Runs inside the transaction of its caller, which holds the row of the project.
 */
@Component
class TestScopes {

    /** The states in which an issue still waits for its resolution: a scope of it still has to be met. */
    private static final Set<String> OPEN_ISSUE = Set.of(IssueStatus.OPEN.name(), IssueStatus.DISPUTED.name());

    /** The states in which a task is not done yet. */
    private static final Set<String> OPEN_TASK = Set.of(TaskState.UNKNOWN.name(), TaskState.PLANNED.name(),
            TaskState.ACTIVE.name(), TaskState.BLOCKED.name());

    private final TestPlanRepository plans;
    private final TestScopeRepository scopes;
    private final TestWaiverRepository waivers;
    private final EntityLookupRepository lookup;

    TestScopes(TestPlanRepository plans, TestScopeRepository scopes, TestWaiverRepository waivers,
            EntityLookupRepository lookup) {
        this.plans = plans;
        this.scopes = scopes;
        this.waivers = waivers;
        this.lookup = lookup;
    }

    /** The selectors of the scope as the rule of selection reads them. */
    static List<TestSelector> rules(List<TestScopeRepository.Selector> selectors) {
        return selectors.stream().map(s -> new TestSelector(s.mode(), s.kind(), s.pattern())).toList();
    }

    /** The cases of {@code members} (case id to member) that {@code selectors} pick; a case that its source turned off is never picked. */
    Set<String> select(List<TestSelector> selectors, Map<String, TestPlanRepository.Member> members) {
        List<String> enabled = members.values().stream().filter(m -> !m.disabled())
                .map(TestPlanRepository.Member::caseId).toList();
        if (selectors.isEmpty() || enabled.isEmpty()) {
            return Set.of();
        }
        Map<String, TestPlanRepository.Case> cases = plans.cases(enabled);
        List<TestPlanRepository.Case> picked = TestSelector.select(selectors, cases.values(),
                c -> new TestSelector.Candidate(c.caseKey(), c.sourcePath(), tags(c.tags())));
        Set<String> out = new LinkedHashSet<>();
        picked.forEach(c -> out.add(c.id()));
        return out;
    }

    /** The head of the plan of a milestone, or null when the milestone has none. */
    TestPlanRepository.Head head(String project, String milestone) {
        var head = plans.head(project, milestone);
        return head.isPresent() ? head.orElseThrow() : null;
    }

    /** The members of a revision, or none when there is no revision. */
    Map<String, TestPlanRepository.Member> members(String revId) {
        return revId == null ? Map.of() : plans.members(revId);
    }

    /**
     * The open owners of the milestone whose scope would lose cases if {@code candidate} (case id to member) were the head, with
     * how many it would lose; an owner whose scope would become empty loses all of its cases.
     */
    Map<String, Integer> losses(String project, String milestone, Map<String, TestPlanRepository.Member> candidate) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> selectors = scopes.selectorsOfMilestone(project,
                milestone);
        if (selectors.isEmpty()) {
            return Map.of();
        }
        Map<TestScopeRepository.Owner, Set<String>> now = scopes.membersOfMilestone(milestone);
        Set<String> open = openOwners(selectors.keySet());
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : selectors.entrySet()) {
            TestScopeRepository.Owner owner = e.getKey();
            Set<String> before = now.getOrDefault(owner, Set.of());
            if (!open.contains(owner.id()) || before.isEmpty()) {
                continue;
            }
            Set<String> after = select(rules(e.getValue()), candidate);
            int lost = (int) before.stream().filter(id -> !after.contains(id)).count();
            if (lost > 0) {
                out.put(owner.id(), lost);
            }
        }
        return out;
    }

    /**
     * Follows a new head of the plan of a milestone: counts the scope of every owner again against it, and ends the waivers of
     * the cases that are not enabled members of it any more. Answers how many waivers ended.
     */
    int followHead(String project, String milestone, String headRevId, String by, java.time.Instant at) {
        Map<String, TestPlanRepository.Member> members = members(headRevId);
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e
                : scopes.selectorsOfMilestone(project, milestone).entrySet()) {
            scopes.replaceMembers(e.getKey(), project, milestone, headRevId, select(rules(e.getValue()), members));
        }
        int ended = 0;
        for (TestWaiverRepository.Waiver w : waivers.ofMilestone(project, milestone,
                List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED))) {
            if (Objects.equals(w.planRevId(), headRevId)) {
                continue;
            }
            // a waiver holds for the revision it was asked on only: a new head ends it, and says why
            TestPlanRepository.Member m = members.get(w.caseId());
            String why = m == null || m.disabled() ? "left the plan" : "the plan has a new revision";
            if (waivers.decide(w.id(), w.version(), TestWaiverState.EXPIRED, by, at, why)) {
                ended++;
            }
        }
        return ended;
    }

    /** The ids among {@code owners} that are issues or tasks still open. */
    Set<String> openOwners(Collection<TestScopeRepository.Owner> owners) {
        Set<String> out = new HashSet<>();
        List<String> ids = new ArrayList<>(owners.size());
        owners.forEach(o -> ids.add(o.id()));
        for (EntityLookupRepository.TypedFound found : lookup.findAny(ids)) {
            boolean open = (found.entity() == HistoryEntity.ISSUE && OPEN_ISSUE.contains(found.row().state()))
                    || (found.entity() == HistoryEntity.TASK && OPEN_TASK.contains(found.row().state()));
            if (open) {
                out.add(found.row().id());
            }
        }
        return out;
    }

    private static Set<String> tags(String joined) {
        return joined == null || joined.isEmpty() ? Set.of() : new HashSet<>(Arrays.asList(joined.split(",")));
    }
}
