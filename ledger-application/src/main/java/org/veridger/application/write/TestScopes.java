// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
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
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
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

    /**
     * Summary of protected work that would lose unmet cases or become empty under a candidate mutation: {@code unmetLost} counts
     * the cases, each once however many scopes lose it.
     */
    record ScopeReduction(int unmetLost, int beforeSize, int afterSize, List<String> owners) {
        boolean blocks() {
            return !owners.isEmpty();
        }
    }

    private final TestCaseRepository cases;
    private final TestTagRepository tags;
    private final TestScopeRepository scopes;
    private final EntityLookupRepository lookup;
    private final TestGate testGate;
    private final TestStandings standings;

    TestScopes(TestCaseRepository cases, TestTagRepository tags, TestScopeRepository scopes,
            EntityLookupRepository lookup, TestGate testGate, TestStandings standings) {
        this.cases = cases;
        this.tags = tags;
        this.scopes = scopes;
        this.lookup = lookup;
        this.testGate = testGate;
        this.standings = standings;
    }

    /** The selectors of the scope as the domain rule reads them. */
    static List<TestSelector> rules(List<TestScopeRepository.Selector> selectors) {
        return selectors.stream().map(s -> new TestSelector(s.mode(), s.kind(), s.pattern())).toList();
    }

    /** What the rules of a scope see of a case beside its tags. */
    static TestCaseRepository.ScopeCandidate candidate(TestCaseRepository.Case c) {
        return new TestCaseRepository.ScopeCandidate(c.id(), c.kindCode());
    }

    /** The codes of the tags that the selectors name. */
    private static Set<String> tagsNamed(Collection<TestSelector> selectors) {
        return selectors.stream().filter(s -> s.kind() == TestPatternKind.TAG).map(TestSelector::pattern)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The case ids that {@code selectors} pick from {@code candidates} (the caller guarantees that these are active and enabled).
     * The tags of the candidates are read when a selector names one.
     */
    Set<String> select(String project, List<TestSelector> selectors,
            Collection<TestCaseRepository.ScopeCandidate> candidates) {
        Map<String, Set<String>> tagsOf = new HashMap<>();
        if (!tagsNamed(selectors).isEmpty()) {
            tags.tagsOfCases(project, candidates.stream().map(TestCaseRepository.ScopeCandidate::id).toList())
                    .forEach((caseId, of) -> tagsOf.put(caseId, TestTags.codes(of)));
        }
        return select(selectors, candidates, tagsOf);
    }

    /** As {@link #select(String, List, Collection)}, with the tags of the candidates that the selectors name. */
    static Set<String> select(List<TestSelector> selectors, Collection<TestCaseRepository.ScopeCandidate> candidates,
            Map<String, Set<String>> tagsOf) {
        Set<String> out = new LinkedHashSet<>();
        TestSelector.select(selectors, candidates, c -> asSelected(c, tagsOf.getOrDefault(c.id(), Set.of())))
                .forEach(c -> out.add(c.id()));
        return out;
    }

    private static TestSelector.Candidate asSelected(TestCaseRepository.ScopeCandidate c, Set<String> tags) {
        return new TestSelector.Candidate(c.id(), tags, c.kindCode());
    }

    /** The cases of the project that carry a tag that one of the selectors names, each with those tags. */
    private Map<String, Set<String>> tagged(String project, Collection<List<TestScopeRepository.Selector>> selectors) {
        return tags.casesOfTags(project, tagsNamed(selectors.stream().flatMap(of -> rules(of).stream()).toList()));
    }

    /**
     * The active enabled cases of the milestone that {@code selector} matches. A scope holds what an INCLUDE matches and no
     * EXCLUDE does, so these are the only cases that adding or removing the selector can put in or take out.
     */
    List<TestCaseRepository.ScopeCandidate> matchedBy(TestScopeRepository.Selector selector) {
        return cases.scopeCandidatesOfRule(selector.projectId(), selector.milestoneId(), selector.kind(),
                selector.pattern());
    }

    /** Whether {@code selectors} match one single active enabled case that carries the tags of the codes {@code tags}. */
    static boolean matchesSingle(List<TestSelector> selectors, TestCaseRepository.Case c, Set<String> tags) {
        return c.state() == TestCaseState.ACTIVE
                && !TestSelector.select(selectors, List.of(candidate(c)), of -> asSelected(of, tags)).isEmpty();
    }

    /** Recomputes scope membership for every owner targeting {@code milestone}. */
    void refreshMilestone(String project, String milestone) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> all = scopes.selectorsOfMilestone(project,
                milestone);
        if (all.isEmpty()) {
            return;
        }
        List<TestCaseRepository.ScopeCandidate> enabled = cases.scopeCandidatesOfMilestone(project, milestone);
        Map<String, Set<String>> tagged = tagged(project, all.values());
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : all.entrySet()) {
            scopes.replaceMembers(e.getKey(), project, milestone, select(rules(e.getValue()), enabled, tagged));
        }
    }

    /**
     * Incrementally updates membership of one single case, which carries the tags of the codes {@code tags}, across all owners
     * targeting {@code milestone} in O(selectors) without loading every case of the milestone.
     */
    void updateCaseInMilestone(String project, String milestone, TestCaseRepository.Case c, Set<String> tags,
            boolean enabledInMilestone) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> all = scopes.selectorsOfMilestone(project,
                milestone);
        if (all.isEmpty()) {
            return;
        }
        boolean activeAndEnabled = enabledInMilestone && c.state() == TestCaseState.ACTIVE;
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : all.entrySet()) {
            if (activeAndEnabled && matchesSingle(rules(e.getValue()), c, tags)) {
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
     * open issue/task scope in that milestone. {@code candidateAfter} is the case after the change and {@code tagsAfter} the
     * codes of its tags then.
     */
    ScopeReduction checkSingleCaseReduction(String project, String milestone, TestCaseRepository.Case candidateAfter,
            Set<String> tagsAfter, boolean stillEnabledInMilestone, @Nullable TestStanding currentStanding) {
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
        boolean unmet = false;
        int maxBefore = 0;
        int minAfter = Integer.MAX_VALUE;
        for (TestScopeRepository.Owner owner : holders) {
            if (!open.contains(owner.id())) {
                continue;
            }
            List<TestScopeRepository.Selector> ownerSelectors = selectors.getOrDefault(owner, List.of());
            if (stillEnabledInMilestone && matchesSingle(rules(ownerSelectors), candidateAfter, tagsAfter)) {
                continue;
            }
            boolean ownerSatisfied = satisfied && satisfiedSinceReturn(project, milestone, owner, candidateAfter.id());
            int beforeCount = scopes.memberCount(owner);
            int afterCount = Math.max(0, beforeCount - 1);
            if (!ownerSatisfied || afterCount == 0) {
                blocked.add(owner.id());
                if (!ownerSatisfied) {
                    unmet = true;
                }
                maxBefore = Math.max(maxBefore, beforeCount);
                minAfter = Math.min(minAfter, afterCount);
            }
        }
        if (blocked.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        return new ScopeReduction(unmet ? 1 : 0, maxBefore, minAfter, List.copyOf(blocked));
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
        return owedSinceReturn(project, milestone, owner, List.of(caseId)).isEmpty();
    }

    /** The cases of {@code caseIds} that an open issue or task of {@code milestone} still owes since a reviewer returned it. */
    Set<String> unmetSinceReturn(String project, String milestone, Collection<String> caseIds) {
        Map<TestScopeRepository.Owner, Set<String>> members = scopes.membersOfMilestone(milestone);
        Set<String> open = openOwners(members.keySet());
        Set<String> unmet = new HashSet<>();
        members.forEach((owner, held) -> {
            List<String> asked = held.stream().filter(caseIds::contains).toList();
            if (open.contains(owner.id()) && !asked.isEmpty()) {
                unmet.addAll(owedSinceReturn(project, milestone, owner, asked));
            }
        });
        return unmet;
    }

    /** The cases of {@code caseIds} not met by a result after the last return of {@code owner}; none when it was not returned. */
    private List<String> owedSinceReturn(String project, String milestone, TestScopeRepository.Owner owner,
            List<String> caseIds) {
        Optional<Instant> returned = testGate.returnedAt(HistoryEntity.valueOf(owner.entity()), owner.id());
        if (returned.isEmpty()) {
            return List.of();
        }
        Map<String, TestStanding> since = standings.ofScope(project, milestone, caseIds, returned.orElseThrow());
        return caseIds.stream().filter(id -> !since.getOrDefault(id, TestStanding.NOT_RUN).satisfied()).toList();
    }

    /**
     * Checks whether replacing the active enabled cases of {@code milestone} with {@code afterEnabled} (as a
     * {@code test_sync} that turns tests off does) would drop unmet cases from, or empty,
     * any open issue/task scope in that milestone.
     */
    ScopeReduction checkMilestoneReduction(String project, String milestone,
            Collection<TestCaseRepository.ScopeCandidate> afterEnabled, Map<String, TestStanding> currentStandings) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> selectors = scopes.selectorsOfMilestone(
                project, milestone);
        if (selectors.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        Map<TestScopeRepository.Owner, Set<String>> beforeByOwner = scopes.membersOfMilestone(milestone);
        Set<String> open = openOwners(selectors.keySet());
        Map<String, Set<String>> tagged = tagged(project, selectors.values());
        List<String> blocked = new ArrayList<>();
        Set<String> allUnmetLost = new HashSet<>();
        int maxBefore = 0;
        int minAfter = Integer.MAX_VALUE;
        for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Selector>> e : selectors.entrySet()) {
            TestScopeRepository.Owner owner = e.getKey();
            Set<String> before = beforeByOwner.getOrDefault(owner, Set.of());
            if (!open.contains(owner.id()) || before.isEmpty()) {
                continue;
            }
            Set<String> after = select(rules(e.getValue()), afterEnabled, tagged);
            List<String> lost = before.stream().filter(id -> !after.contains(id)).toList();
            List<String> unmetLost = List.of();
            if (!lost.isEmpty()) {
                Optional<Instant> returned = testGate.returnedAt(HistoryEntity.valueOf(owner.entity()), owner.id());
                Map<String, TestStanding> ownerStandings = returned.isEmpty()
                        ? currentStandings
                        : standings.ofScope(project, milestone, lost, returned.orElseThrow());
                unmetLost = lost.stream()
                        .filter(id -> !ownerStandings.getOrDefault(id, TestStanding.NOT_RUN).satisfied()).toList();
            }
            if (!unmetLost.isEmpty() || after.isEmpty()) {
                blocked.add(owner.id());
                allUnmetLost.addAll(unmetLost);
                maxBefore = Math.max(maxBefore, before.size());
                minAfter = Math.min(minAfter, after.size());
            }
        }
        if (blocked.isEmpty()) {
            return new ScopeReduction(0, 0, 0, List.of());
        }
        return new ScopeReduction(allUnmetLost.size(), maxBefore, minAfter, List.copyOf(blocked));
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
}
