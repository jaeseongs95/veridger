// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestStanding;

/**
 * Evaluates and maintains {@code test_scope_member} for issues and tasks against the active enabled test cases linked
 * to each milestone, and enforces Anti-Gaming guards whenever a case is unlinked, disabled, retired, or has selector-
 * matched fields mutated. Runs inside the caller's transaction under the project lock.
 */
@Component
class TestScopes {

    /**
     * Issue states whose test scope is protected against author/CI narrowing: every state but {@code VERIFIED}. An
     * unverified {@code RESOLVED} may still be returned by a reviewer, and the author can move {@code NOT_AN_ISSUE},
     * {@code MERGED} or {@code DISPUTED} back to {@code OPEN}, so a scope narrowed in one of those states would reach
     * the completion gate smaller than it was.
     */
    private static final Set<String> OPEN_ISSUE = names(EnumSet.complementOf(EnumSet.of(IssueStatus.VERIFIED)));

    /**
     * Task states whose test scope is protected against author/CI narrowing: every state but {@code VERIFIED}, for the
     * same reason as {@link #OPEN_ISSUE} ({@code CANCELLED} can be moved back to work).
     */
    private static final Set<String> OPEN_TASK = names(EnumSet.complementOf(EnumSet.of(TaskState.VERIFIED)));

    private static Set<String> names(Set<? extends Enum<?>> states) {
        return states.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
    }

    /** Summary of protected work that would lose unmet cases or become empty under a candidate mutation. */
    record ScopeReduction(int unmetLost, int beforeSize, int afterSize, List<String> owners) {
        boolean blocks() {
            return !owners.isEmpty();
        }
    }

    private final TestCaseRepository cases;
    private final TestScopeRepository scopes;
    private final EntityLookupRepository lookup;
    private final TestGate testGate;
    private final TestStandings standings;

    TestScopes(TestCaseRepository cases, TestScopeRepository scopes, EntityLookupRepository lookup,
            TestGate testGate, TestStandings standings) {
        this.cases = cases;
        this.scopes = scopes;
        this.lookup = lookup;
        this.testGate = testGate;
        this.standings = standings;
    }

    /** The selectors of the scope as the domain rule reads them. */
    static List<TestSelector> rules(List<TestScopeRepository.Selector> selectors) {
        return selectors.stream().map(s -> new TestSelector(s.mode(), s.kind(), s.pattern())).toList();
    }

    /** Converts a catalog case to a {@link TestSelector.Candidate} (null-safe for manual cases). */
    static TestSelector.Candidate candidate(TestCaseRepository.Case c) {
        return new TestSelector.Candidate(c.testRef(), c.sourcePath(), tags(c.tags()), c.kindCode());
    }

    /** Selects matching case ids from {@code enabledCases} (caller guarantees cases are ACTIVE & enabled). */
    Set<String> select(List<TestSelector> selectors, Collection<TestCaseRepository.Case> enabledCases) {
        if (selectors.isEmpty() || enabledCases.isEmpty()) {
            return Set.of();
        }
        List<TestCaseRepository.Case> picked = TestSelector.select(selectors, enabledCases, TestScopes::candidate);
        Set<String> out = new LinkedHashSet<>(picked.size());
        picked.forEach(c -> out.add(c.id()));
        return out;
    }

    /** Selects matching active enabled case ids currently linked to {@code (project, milestone)}. */
    Set<String> select(List<TestSelector> selectors, String project, String milestone) {
        if (selectors.isEmpty()) {
            return Set.of();
        }
        return select(selectors, cases.enabledCasesOfMilestone(project, milestone));
    }

    /** Whether {@code selectors} match one single active enabled case. */
    static boolean matchesSingle(List<TestSelector> selectors, TestCaseRepository.Case c) {
        if (selectors.isEmpty() || c.state() != TestCaseState.ACTIVE) {
            return false;
        }
        return !TestSelector.select(selectors, List.of(c), TestScopes::candidate).isEmpty();
    }

    /** Recomputes scope membership for every owner targeting {@code milestone}. */
    void refreshMilestone(String project, String milestone) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> all = scopes.selectorsOfMilestone(project,
                milestone);
        if (all.isEmpty()) {
            return;
        }
        List<TestCaseRepository.Case> enabled = cases.enabledCasesOfMilestone(project, milestone);
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : all.entrySet()) {
            scopes.replaceMembers(e.getKey(), project, milestone, select(rules(e.getValue()), enabled));
        }
    }

    /**
     * Incrementally updates membership of one single case across all owners targeting {@code milestone} in
     * O(selectors) without loading every case of the milestone.
     */
    void updateCaseInMilestone(String project, String milestone, TestCaseRepository.Case c, boolean enabledInMilestone) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> all = scopes.selectorsOfMilestone(project,
                milestone);
        if (all.isEmpty()) {
            return;
        }
        boolean activeAndEnabled = enabledInMilestone && c.state() == TestCaseState.ACTIVE;
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : all.entrySet()) {
            if (activeAndEnabled && matchesSingle(rules(e.getValue()), c)) {
                scopes.addMember(e.getKey(), project, milestone, c.id());
            } else {
                scopes.removeMember(e.getKey(), c.id());
            }
        }
    }

    /** Removes a case from all scopes targeting {@code milestone}. */
    void removeCaseFromMilestone(String project, String milestone, String caseId) {
        scopes.removeCaseFromMilestone(project, milestone, caseId);
    }

    /**
     * Checks whether removing or altering one case in {@code milestone} would drop an unmet case from, or empty, any
     * open issue/task scope in that milestone.
     */
    ScopeReduction checkSingleCaseReduction(String project, String milestone, TestCaseRepository.Case candidateAfter,
            boolean stillEnabledInMilestone, @Nullable TestStanding currentStanding) {
        return checkSingleCaseReduction(project, milestone, candidateAfter, stillEnabledInMilestone, currentStanding,
                false);
    }

    /**
     * As {@link #checkSingleCaseReduction(String, String, TestCaseRepository.Case, boolean, TestStanding)}; when
     * {@code resetsState} is {@code true} (for example a {@code test_ref} change that clears {@code test_case_state}),
     * open owners that still match {@code candidateAfter} are still checked against their own post-return standing.
     */
    ScopeReduction checkSingleCaseReduction(String project, String milestone, TestCaseRepository.Case candidateAfter,
            boolean stillEnabledInMilestone, @Nullable TestStanding currentStanding, boolean resetsState) {
        List<TestScopeRepository.Owner> holders = scopes.ownersOfCaseInMilestone(project, milestone,
                candidateAfter.id());
        if (holders.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        Set<String> open = openOwners(holders);
        if (open.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> selectors = scopes.selectorsOfMilestone(
                project, milestone);
        boolean satisfied = currentStanding != null && currentStanding.satisfied();
        List<String> blocked = new ArrayList<>();
        int unmetOwners = 0;
        int maxBefore = 0;
        int minAfter = Integer.MAX_VALUE;
        for (TestScopeRepository.Owner owner : holders) {
            if (!open.contains(owner.id())) {
                continue;
            }
            List<TestScopeRepository.Selector> ownerSelectors = selectors.getOrDefault(owner, List.of());
            boolean keeps = stillEnabledInMilestone && matchesSingle(rules(ownerSelectors), candidateAfter);
            if (keeps && !resetsState) {
                continue;
            }
            boolean ownerSatisfied = satisfied && satisfiedSinceReturn(project, milestone, owner, candidateAfter.id());
            int beforeCount = scopes.memberCount(owner);
            int afterCount = keeps ? beforeCount : Math.max(0, beforeCount - 1);
            if (!ownerSatisfied || afterCount == 0) {
                blocked.add(owner.id());
                if (!ownerSatisfied) {
                    unmetOwners++;
                }
                maxBefore = Math.max(maxBefore, beforeCount);
                minAfter = Math.min(minAfter, afterCount);
            }
        }
        if (blocked.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        return new ScopeReduction(unmetOwners > 0 ? 1 : 0, maxBefore, minAfter == Integer.MAX_VALUE ? 0 : minAfter,
                List.copyOf(blocked));
    }

    /** Whether any open issue or task holding {@code caseId} in {@code milestone} was returned after its latest result. */
    boolean hasUnmetReturnedOwner(String project, String milestone, String caseId) {
        List<TestScopeRepository.Owner> holders = scopes.ownersOfCaseInMilestone(project, milestone, caseId);
        if (holders.isEmpty()) {
            return false;
        }
        Set<String> open = openOwners(holders);
        if (open.isEmpty()) {
            return false;
        }
        for (TestScopeRepository.Owner owner : holders) {
            if (open.contains(owner.id()) && !satisfiedSinceReturn(project, milestone, owner, caseId)) {
                return true;
            }
        }
        return false;
    }

    private boolean satisfiedSinceReturn(String project, String milestone, TestScopeRepository.Owner owner,
            String caseId) {
        Optional<Instant> returned = testGate.returnedAt(HistoryEntity.valueOf(owner.entity()), owner.id());
        if (returned.isEmpty()) {
            return true;
        }
        return standings.ofScope(project, milestone, List.of(caseId), returned.orElseThrow())
                .getOrDefault(caseId, TestStanding.NOT_RUN).satisfied();
    }

    /**
     * Checks whether replacing the active enabled cases of {@code milestone} with {@code afterEnabled} (e.g. during
     * {@code test_sync} with {@code unlink_missing} or {@code disabled=true}) would drop unmet cases from, or empty,
     * any open issue/task scope in that milestone.
     */
    ScopeReduction checkMilestoneReduction(String project, String milestone,
            Collection<TestCaseRepository.Case> afterEnabled, Map<String, TestStanding> currentStandings) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> selectors = scopes.selectorsOfMilestone(
                project, milestone);
        if (selectors.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        Map<TestScopeRepository.Owner, Set<String>> beforeByOwner = scopes.membersOfMilestone(milestone);
        Set<String> open = openOwners(selectors.keySet());
        List<String> blocked = new ArrayList<>();
        int totalUnmetLost = 0;
        int maxBefore = 0;
        int minAfter = Integer.MAX_VALUE;
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : selectors.entrySet()) {
            TestScopeRepository.Owner owner = e.getKey();
            Set<String> before = beforeByOwner.getOrDefault(owner, Set.of());
            if (!open.contains(owner.id()) || before.isEmpty()) {
                continue;
            }
            Set<String> after = select(rules(e.getValue()), afterEnabled);
            List<String> lost = before.stream().filter(id -> !after.contains(id)).toList();
            int unmetLost = 0;
            if (!lost.isEmpty()) {
                Optional<Instant> returned = testGate.returnedAt(HistoryEntity.valueOf(owner.entity()), owner.id());
                Map<String, TestStanding> ownerStandings = returned.isEmpty()
                        ? currentStandings
                        : standings.ofScope(project, milestone, lost, returned.orElseThrow());
                unmetLost = (int) lost.stream()
                        .filter(id -> !ownerStandings.getOrDefault(id, TestStanding.NOT_RUN).satisfied()).count();
            }
            if (unmetLost > 0 || after.isEmpty()) {
                blocked.add(owner.id());
                totalUnmetLost += unmetLost;
                maxBefore = Math.max(maxBefore, before.size());
                minAfter = Math.min(minAfter, after.size());
            }
        }
        if (blocked.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        return new ScopeReduction(totalUnmetLost, maxBefore, minAfter == Integer.MAX_VALUE ? 0 : minAfter,
                List.copyOf(blocked));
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

    private static Set<String> tags(@Nullable String joined) {
        return joined == null || joined.isEmpty() ? Set.of() : new HashSet<>(Arrays.asList(joined.split(",")));
    }
}
