// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseRepository.Case;
import org.veridger.database.repository.TestCaseRepository.CaseMilestone;
import org.veridger.database.repository.TestCaseRepository.MilestoneLink;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;

/**
 * The place of test cases in the milestones: their links, the test scopes that take them in, and what the milestone counts. A
 * change of one of the three has to change the others, so whoever links, unlinks, retires or brings back a case does it here. A
 * milestone is held ({@link #hold}) before anything in it is read for a change.
 */
@Component
@RequiredArgsConstructor
class CaseMilestones {

    private final TestCaseRepository cases;
    private final TestRunRepository runs;
    private final TestMilestonePin pin;
    private final MilestoneRepository milestones;
    private final TestScopes scopes;
    private final TestStandings standings;

    /** A case that is about to be edited: the milestones that link it, held, and what it counted and owed in the open ones. */
    record Before(Case existing, List<CaseMilestone> linked, List<CaseMilestone> open, Map<String, TestRunRepository.Summary> held,
            Map<String, Map<String, TestStanding>> counted, List<TestScopes.Owed> owed) {
    }

    /** Locks what a milestone counts for the rest of the transaction; results published after its sequence number are new. */
    TestRunRepository.Summary hold(String project, String milestone) {
        TestRunRepository.Summary summary = runs.ensureSummary(project, milestone);
        pin.pin(project, milestone);
        return summary;
    }

    /** Holds a milestone that results are sent for; one without test cases takes none. */
    TestRunRepository.Summary holdForResults(String project, String milestone) {
        TestRunRepository.Summary summary = hold(project, milestone);
        if (cases.milestoneLinks(project, milestone).isEmpty()) {
            throw ValidationException.invalid("milestone_id", ValidationReason.TEST_MILESTONE_EMPTY);
        }
        return summary;
    }

    /** Those of the milestones that accept work, held in the order of their ids. */
    Map<String, MilestoneRepository.Stored> holdOpen(String project, Collection<String> ids) {
        Map<String, MilestoneRepository.Stored> open = new TreeMap<>();
        for (String id : ids) {
            milestones.findById(project, id).filter(m -> m.status().acceptsWork()).ifPresent(m -> open.put(id, m));
        }
        open.keySet().forEach(id -> hold(project, id));
        return open;
    }

    /** As {@link TestScopes#owedOutside}. */
    Map<String, List<TestScopes.Owed>> owedOutside(String project, Collection<Case> retiring, Set<String> renamed) {
        return scopes.owedOutside(project, retiring, renamed);
    }

    /** As {@link TestScopes#recordDroppedOutside}. */
    void recordDroppedOutside(String project, Map<String, List<TestScopes.Owed>> outside, Map<String, Long> historyOfCase) {
        scopes.recordDroppedOutside(project, outside, historyOfCase);
    }

    /** What the open work of a held milestone would lose if these cases stopped counting. */
    TestScopes.Owed owed(String project, String milestone, List<String> caseIds) {
        return scopes.owed(project, milestone, caseIds);
    }

    /** Puts cases with new numbers in the place of the old ones, with how they stand; {@code newIds} by milestone and old number. */
    void replaceCases(String project, List<MilestoneLink> links, Map<String, Map<String, String>> newIds) {
        cases.linkCases(links);
        newIds.forEach((milestone, ids) -> {
            runs.renumberCaseStates(project, milestone, ids);
            cases.unlinkCases(project, milestone, ids.keySet());
        });
    }

    /** Links an active case to a held milestone that does not have it; only results from now on count for it. */
    void link(TestRunRepository.Summary held, Case added, Set<String> tagCodes, String author, Instant now) {
        cases.linkCases(List.of(new MilestoneLink(held.projectId(), added.id(), held.milestoneId(), false, held.publishSeq(),
                author, now)));
        scopes.updateCaseInMilestone(held.projectId(), held.milestoneId(), added, tagCodes, true);
        standings.recountCase(held.projectId(), held.milestoneId(), added.id(), Map.of());
    }

    /** Links many active cases to a held milestone that has none of them. */
    void linkAll(TestRunRepository.Summary held, List<MilestoneLink> added) {
        cases.linkCases(added);
        refresh(held.projectId(), held.milestoneId());
    }

    /** Takes a case out of a held milestone; answers who still owed it. */
    TestScopes.Owed unlink(TestRunRepository.Summary held, String caseId) {
        String project = held.projectId();
        String milestone = held.milestoneId();
        Map<String, TestStanding> counted = standings.ofScope(project, milestone, List.of(caseId), null);
        TestScopes.Owed owed = scopes.owed(project, milestone, List.of(caseId));
        cases.unlinkCases(project, milestone, List.of(caseId));
        runs.deleteCaseStates(project, milestone, List.of(caseId));
        scopes.removeCaseFromMilestone(project, milestone, caseId);
        standings.recountCase(project, milestone, caseId, counted);
        return owed;
    }

    /** Computes the scopes and the counts of a milestone again after many of its links changed. */
    void refresh(String project, String milestone) {
        scopes.refreshMilestone(project, milestone);
        standings.refreshSummary(project, milestone);
    }

    /**
     * Holds the milestones of a case, in the ascending order of their ids, before an edit of it.
     *
     * @param stateChanges the edit retires the case or brings it back
     * @param selected     the edit changes what the selectors of the scopes look at: the state or the tags
     */
    Before beforeEdit(Case existing, boolean stateChanges, boolean selected) {
        String project = existing.projectId();
        List<CaseMilestone> linked = cases.caseMilestones(project, existing.id());
        List<CaseMilestone> open = new ArrayList<>(linked.size());
        Map<String, TestRunRepository.Summary> held = LinkedHashMap.newLinkedHashMap(linked.size());
        for (CaseMilestone link : linked.stream().sorted(Comparator.comparing(CaseMilestone::milestoneId)).toList()) {
            milestones.findById(project, link.milestoneId()).filter(m -> m.status().acceptsWork()).ifPresent(_ -> open.add(link));
            held.put(link.milestoneId(), hold(project, link.milestoneId()));
        }
        Map<String, Map<String, TestStanding>> counted = new HashMap<>();
        if (stateChanges) {
            open.forEach(link -> counted.put(link.milestoneId(),
                    standings.ofScope(project, link.milestoneId(), List.of(existing.id()), null)));
        }
        List<TestScopes.Owed> owed = new ArrayList<>();
        if (selected) {
            open.forEach(link -> owed.add(scopes.owed(project, link.milestoneId(), List.of(existing.id()))));
        }
        if (stateChanges && existing.state() == TestCaseState.ACTIVE) {
            owed.addAll(scopes.owedOutside(project, List.of(existing), Set.of()).getOrDefault(existing.id(), List.of()));
        }
        return new Before(existing, linked, open, held, counted, owed);
    }

    /** Brings the open milestones of a case in line with its edit, which is written already. */
    void afterEdit(Before before, Case updated, Set<String> tagCodes, boolean selected, String author, Instant now) {
        String project = updated.projectId();
        boolean stateChanges = before.existing().state() != updated.state();
        if (stateChanges && updated.state() == TestCaseState.RETIRED) {
            before.open().forEach(link -> scopes.removeCaseFromMilestone(project, link.milestoneId(), updated.id()));
        } else {
            if (stateChanges) {
                // a case that comes back into the count counts only results published from now on; new tags leave its results
                // as they are (docs/mcp.md, test gates)
                before.open().forEach(link -> countFromNow(before, link, author, now));
            }
            if (selected) {
                before.open().forEach(link -> scopes.updateCaseInMilestone(project, link.milestoneId(), updated, tagCodes,
                        !link.disabled()));
            }
        }
        if (stateChanges) {
            before.open().forEach(link -> standings.recountCase(project, link.milestoneId(), updated.id(),
                    Objects.requireNonNull(before.counted().get(link.milestoneId()))));
        }
    }

    private void countFromNow(Before before, CaseMilestone link, String author, Instant now) {
        String project = before.existing().projectId();
        String caseId = before.existing().id();
        cases.updateMilestoneLink(project, caseId, link.milestoneId(), link.disabled(),
                Objects.requireNonNull(before.held().get(link.milestoneId())).publishSeq(), author, now);
        runs.deleteCaseStates(project, link.milestoneId(), List.of(caseId));
    }

    /** Records which owners lost a case that they still owed, by the history row of the change that took it. */
    void recordDropped(WriteContext ctx, TestScopes.Owed owed, long historyId) {
        scopes.recordDropped(ctx, owed, historyId);
    }
}
