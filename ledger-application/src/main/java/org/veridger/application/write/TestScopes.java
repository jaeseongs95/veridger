// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorIndex;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;

/**
 * Evaluates and maintains {@code test_scope_member} for issues and tasks against the active enabled test cases linked
 * to each milestone, and records the cases that open work or a milestone loses before they are met. Runs inside the caller's
 * transaction under the project lock.
 */
@Component
@RequiredArgsConstructor
class TestScopes {

    /**
     * Issue states in which the scope still matters to a reviewer: every state but {@code VERIFIED}. An unverified
     * {@code RESOLVED} may still be returned, and the author can move {@code NOT_AN_ISSUE}, {@code MERGED} or
     * {@code DISPUTED} back to {@code OPEN}, so a scope narrowed in one of those states would reach the completion gate
     * smaller than it was.
     */
    private static final Set<String> OPEN_ISSUE = names(EnumSet.complementOf(EnumSet.of(IssueStatus.VERIFIED)));

    /**
     * Task states in which the scope still matters to a reviewer: every state but {@code VERIFIED}, for the same reason as
     * {@link #OPEN_ISSUE} ({@code CANCELLED} can be moved back to work).
     */
    private static final Set<String> OPEN_TASK = names(EnumSet.complementOf(EnumSet.of(TaskState.VERIFIED)));

    private static Set<String> names(Set<? extends Enum<?>> states) {
        return states.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Some cases of a milestone that were not met before a change, by who counted them: the open issues and tasks whose scope held
     * them, and the milestone itself.
     */
    record Owed(String project, String milestone, Map<TestScopeRepository.Owner, List<String>> byOwner) {
    }

    private final TestCaseRepository cases;
    private final TestTagRepository tags;
    private final TestScopeRepository scopes;
    private final TestScopeDropRepository drops;
    private final EntityLookupRepository lookup;
    private final TestGate testGate;
    private final TestStandings standings;

    /** The selectors of the scope as the domain rule reads them. */
    static List<TestSelector> rules(List<TestScopeRepository.Link> selectors) {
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
    private Map<String, Set<String>> tagged(String project, Collection<List<TestScopeRepository.Link>> selectors) {
        return tags.casesOfTags(project, tagsNamed(selectors.stream().flatMap(of -> rules(of).stream()).toList()));
    }

    /**
     * The active enabled cases of the milestone that {@code selector} matches. A scope holds what an INCLUDE matches and no
     * EXCLUDE does, so these are the only cases that adding or removing the selector can put in or take out. The selector is a
     * link of an issue or a task, which names the milestone that judges the record.
     */
    List<TestCaseRepository.ScopeCandidate> matchedBy(TestScopeRepository.Link selector) {
        return cases.scopeCandidatesOfRule(selector.projectId(), Objects.requireNonNull(selector.milestoneId(), "milestoneId"),
                selector.kind(), selector.pattern());
    }

    /** Whether {@code selectors} match one single active enabled case that carries the tags of the codes {@code tags}. */
    static boolean matchesSingle(List<TestSelector> selectors, TestCaseRepository.Case c, Set<String> tags) {
        return c.state() == TestCaseState.ACTIVE
                && !TestSelector.select(selectors, List.of(candidate(c)), of -> asSelected(of, tags)).isEmpty();
    }

    /** Recomputes scope membership for every owner targeting {@code milestone}. */
    void refreshMilestone(String project, String milestone) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> all = scopes.linksOfMilestone(project,
                milestone);
        if (!all.isEmpty()) {
            Map<String, Set<String>> tagged = tagged(project, all.values());
            TestSelectorIndex enabled = new TestSelectorIndex(cases.scopeCandidatesOfMilestone(project, milestone).stream()
                    .map(c -> asSelected(c, tagged.getOrDefault(c.id(), Set.of()))).toList());
            // a scope reads one milestone: what one of these owners holds elsewhere goes
            scopes.removeMembersOfOtherMilestones(all.keySet(), milestone);
            Map<TestScopeRepository.Owner, Set<String>> held = scopes.membersOfMilestone(project, milestone);
            Map<TestScopeRepository.Owner, List<String>> gained = new LinkedHashMap<>();
            Map<TestScopeRepository.Owner, List<String>> lost = new LinkedHashMap<>();
            all.forEach((owner, links) -> {
                Set<String> wanted = enabled.select(rules(links));
                Set<String> present = held.getOrDefault(owner, Set.of());
                gained.put(owner, wanted.stream().filter(id -> !present.contains(id)).toList());
                lost.put(owner, present.stream().filter(id -> !wanted.contains(id)).toList());
            });
            scopes.changeMembers(project, milestone, gained, lost);
        }
        drops.deleteReturned(milestone);
    }

    /**
     * Incrementally updates membership of one single case, which carries the tags of the codes {@code tags}, across all owners
     * targeting {@code milestone}. Only the links that match the case and the owners that hold it are read, so the other links of
     * the milestone cost nothing, and only an owner whose membership changes is written.
     */
    void updateCaseInMilestone(String project, String milestone, TestCaseRepository.Case c, Set<String> tags,
            boolean enabledInMilestone) {
        Set<TestScopeRepository.Owner> wanted = new LinkedHashSet<>();
        if (enabledInMilestone && c.state() == TestCaseState.ACTIVE) {
            scopes.linksMatching(project, milestone, c.id(), c.kindCode(), tags).forEach((owner, links) -> {
                if (matchesSingle(rules(links), c, tags)) {
                    wanted.add(owner);
                }
            });
        }
        Set<TestScopeRepository.Owner> holders = scopes.holdersWithLinks(project, milestone, c.id());
        wanted.stream().filter(owner -> !holders.contains(owner))
                .forEach(owner -> scopes.addMember(owner, project, milestone, c.id()));
        holders.stream().filter(owner -> !wanted.contains(owner)).forEach(owner -> scopes.removeMember(owner, c.id()));
        drops.deleteReturned(milestone, List.of(c.id()));
    }

    /** Removes a case from all scopes targeting {@code milestone}. */
    void removeCaseFromMilestone(String project, String milestone, String caseId) {
        scopes.removeCaseFromMilestone(project, milestone, caseId);
    }

    /**
     * Those of {@code caseIds} that are not met in {@code milestone}, by who counts them. For an owner that a reviewer returned
     * only a result after the return meets a case. Read it before a change that may take the cases out, and give it to
     * {@link #recordDropped} after it.
     */
    Owed owed(String project, String milestone, Collection<String> caseIds) {
        TestStandings.Scoped scoped = standings.ofScopes(project, Map.of(milestone, caseIds)).get(milestone);
        if (scoped == null || scoped.standings().isEmpty()) {
            return new Owed(project, milestone, Map.of());
        }
        Map<String, TestStanding> now = scoped.standings();
        Map<TestScopeRepository.Owner, List<String>> byOwner = new LinkedHashMap<>();
        byOwner.put(new TestScopeRepository.Owner(HistoryEntity.MILESTONE.name(), milestone), unmet(now.keySet(), now));
        Map<TestScopeRepository.Owner, List<String>> members = scopes.membersOfMilestone(project, milestone, now.keySet());
        Set<String> open = openOwners(members.keySet());
        Map<String, Instant> returned = new HashMap<>();
        members.keySet().stream().filter(owner -> open.contains(owner.id()))
                .collect(Collectors.groupingBy(TestScopeRepository.Owner::entity,
                        Collectors.mapping(TestScopeRepository.Owner::id, Collectors.toList())))
                .forEach((entity, ids) -> returned.putAll(testGate.returnedAt(HistoryEntity.valueOf(entity), ids)));
        members.forEach((owner, held) -> {
            if (open.contains(owner.id())) {
                Instant since = returned.get(owner.id());
                byOwner.put(owner, unmet(held, since == null ? now : scoped.since(held, since)));
            }
        });
        byOwner.values().removeIf(List::isEmpty);
        return new Owed(project, milestone, byOwner);
    }

    /**
     * What retiring the cases of {@code retiring} (still active here) takes from open work that names them but does not hold
     * them, by case: an issue or task whose links name a case outside their scope would otherwise stop asking for it without a
     * word. The cases that the scope holds are those of {@link #owed}. A case that the links take out, or that the owner lost
     * in that milestone already, is not recorded again. Links of the milestones of {@code renamed} are left out, as their case
     * gets a new number there. Each kind of data is read once for all cases.
     */
    Map<String, List<Owed>> owedOutside(String project, Collection<TestCaseRepository.Case> retiring, Set<String> renamed) {
        Map<String, TestCaseRepository.Case> byId = retiring.stream()
                .collect(Collectors.toMap(TestCaseRepository.Case::id, Function.identity()));
        List<TestScopeRepository.Link> named = scopes.linksOfCases(project, byId.keySet()).stream()
                .filter(l -> l.mode() == TestSelectorMode.INCLUDE && l.milestoneId() != null
                        && !renamed.contains(l.milestoneId()))
                .toList();
        if (named.isEmpty()) {
            return Map.of();
        }
        List<TestScopeRepository.Owner> owners = named.stream()
                .map(l -> new TestScopeRepository.Owner(l.ownerEntity(), l.ownerId())).distinct().toList();
        List<String> caseIds = named.stream().map(TestScopeRepository.Link::pattern).distinct().toList();
        Set<String> open = openOwners(owners);
        Set<TestScopeDropRepository.Lost> lost = new HashSet<>(drops.ofCases(project, caseIds));
        Map<String, List<TestTagRepository.Tag>> tagsOf = tags.tagsOfCases(project, caseIds);
        Map<String, List<TestScopeRepository.Owner>> holders = scopes.ownersOfCases(project, caseIds);
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linksOf = new HashMap<>();
        owners.stream().collect(Collectors.groupingBy(TestScopeRepository.Owner::entity,
                Collectors.mapping(TestScopeRepository.Owner::id, Collectors.toList())))
                .forEach((entity, ids) -> linksOf.putAll(scopes.linksOf(project, entity, ids)));
        Map<String, Map<String, Map<TestScopeRepository.Owner, List<String>>>> byCase = new LinkedHashMap<>();
        for (TestScopeRepository.Link link : named) {
            TestScopeRepository.Owner owner = new TestScopeRepository.Owner(link.ownerEntity(), link.ownerId());
            String milestone = Objects.requireNonNull(link.milestoneId());
            String caseId = link.pattern();
            if (open.contains(owner.id()) && !lost.contains(new TestScopeDropRepository.Lost(owner, milestone, caseId))
                    && !holders.getOrDefault(caseId, List.of()).contains(owner)
                    && matchesSingle(rules(linksOf.getOrDefault(owner, List.of())), Objects.requireNonNull(byId.get(caseId)),
                            TestTags.codes(tagsOf.getOrDefault(caseId, List.of())))) {
                byCase.computeIfAbsent(caseId, _ -> new LinkedHashMap<>())
                        .computeIfAbsent(milestone, _ -> new LinkedHashMap<>()).put(owner, List.of(caseId));
            }
        }
        Map<String, List<Owed>> out = new LinkedHashMap<>();
        byCase.forEach((caseId, byMilestone) -> out.put(caseId,
                byMilestone.entrySet().stream().map(e -> new Owed(project, e.getKey(), e.getValue())).toList()));
        return out;
    }

    /**
     * As {@link #recordDropped} for what {@link #owedOutside} found, for all cases at once: each case is kept with the history
     * row of its own retirement ({@code historyOfCase}).
     */
    void recordDroppedOutside(String project, Map<String, List<Owed>> outside, Map<String, Long> historyOfCase) {
        if (outside.isEmpty()) {
            return;
        }
        Map<String, List<TestScopeRepository.Owner>> holders = scopes.ownersOfCases(project, outside.keySet());
        List<TestScopeDropRepository.Taken> gone = new ArrayList<>();
        outside.forEach((caseId, of) -> of.forEach(owed -> owed.byOwner().keySet().stream()
                .filter(owner -> !holders.getOrDefault(caseId, List.of()).contains(owner))
                .forEach(owner -> gone.add(new TestScopeDropRepository.Taken(
                        new TestScopeDropRepository.Lost(owner, owed.milestone(), caseId),
                        Objects.requireNonNull(historyOfCase.get(caseId)))))));
        drops.replace(project, gone);
    }

    private static List<String> unmet(Collection<String> caseIds, Map<String, TestStanding> standing) {
        return caseIds.stream().filter(id -> !standing.getOrDefault(id, TestStanding.NOT_RUN).satisfied()).toList();
    }

    /**
     * Keeps in sight what the change of {@code historyId} took out before it was met: the cases of {@code owed} that their owner
     * has no more. A reviewer judges whether that was right. In a batch it is decided when all of it is done, so a case that a
     * later operation brings back is not recorded, and one that several take out is recorded with the last of them.
     */
    void recordDropped(WriteContext ctx, Owed owed, long historyId) {
        if (owed.byOwner().isEmpty()) {
            return;
        }
        BatchBuffer batch = ctx.batch();
        if (batch == null) {
            recordDropped(owed, historyId);
        } else {
            batch.afterHistory(historyId, realId -> recordDropped(owed, realId));
        }
    }

    /** Keeps what the owners of {@code owed} hold no more, with one read for the holders of all the cases and one batch. */
    private void recordDropped(Owed owed, long historyId) {
        Map<String, List<TestScopeRepository.Owner>> holders = scopes.ownersOfCases(owed.project(),
                owed.byOwner().values().stream().flatMap(List::stream).distinct().toList());
        List<TestScopeDropRepository.Taken> gone = new ArrayList<>();
        owed.byOwner().forEach((owner, caseIds) -> {
            // the milestone counts its own cases, the other owners the cases of their scopes
            Set<String> counted = Objects.equals(owner.entity(), HistoryEntity.MILESTONE.name())
                    ? standings.ofScope(owed.project(), owed.milestone(), caseIds, null).keySet() : null;
            caseIds.stream()
                    .filter(id -> counted == null ? !holders.getOrDefault(id, List.of()).contains(owner) : !counted.contains(id))
                    .forEach(id -> gone.add(new TestScopeDropRepository.Taken(
                            new TestScopeDropRepository.Lost(owner, owed.milestone(), id), historyId)));
        });
        if (!gone.isEmpty()) {
            drops.replace(owed.project(), gone);
        }
    }

    /**
     * Writes the whole scope of an owner whose links read another milestone now. The milestone that it left is not counted
     * again, so the cases that the owner has again leave the taken-out list of every milestone here.
     */
    void moveMembers(TestScopeRepository.Owner owner, String project, String milestone, Set<String> members) {
        scopes.replaceMembers(owner, project, milestone, members);
        drops.deleteReturned(owner);
    }

    /** Puts cases into the scope of an owner and takes others out. */
    void changeMembers(TestScopeRepository.Owner owner, String project, String milestone, List<String> gained,
            List<String> lost) {
        scopes.changeMembers(owner, project, milestone, gained, lost);
        drops.deleteReturned(milestone, gained);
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
