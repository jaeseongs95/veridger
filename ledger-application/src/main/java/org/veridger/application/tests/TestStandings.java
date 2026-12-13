// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.rule.TestTally;
import org.springframework.stereotype.Component;

/**
 * Where each case of the head revision of the plan of a milestone stands: met, unmet or not run, from the states that count for
 * the head ({@link TestRunRepository#countedStates}). A case that its source turned off is not a member that has to pass: it is
 * left out of the standings, and a case with a waiver that a reviewer approved for the milestone counts as waived unless it is
 * met. Runs inside the transaction of its caller.
 */
@Component
public class TestStandings {

    private final TestPlanRepository plans;
    private final TestRunRepository runs;
    private final TestWaiverRepository waivers;
    private final ProjectAttrRepository projectAttrs;

    public TestStandings(TestPlanRepository plans, TestRunRepository runs, TestWaiverRepository waivers,
            ProjectAttrRepository projectAttrs) {
        this.plans = plans;
        this.runs = runs;
        this.waivers = waivers;
        this.projectAttrs = projectAttrs;
    }

    /**
     * The standing of each enabled member of the head revision of a milestone, by case id; empty when the milestone has no
     * head yet.
     */
    public Map<String, TestStanding> of(String project, String milestoneId) {
        return of(project, milestoneId, null);
    }

    /**
     * As {@link #of(String, String)}, counting only the results published after {@code since} (null counts all): a case whose
     * latest result is that old or older stands as not run, so a pass from before a reviewer returned the work does not count.
     */
    public Map<String, TestStanding> of(String project, String milestoneId, Instant since) {
        return plans.head(project, milestoneId).map(h -> of(h, since)).orElseGet(Map::of);
    }

    /** The head revision of the plan of a milestone, if it has a published one. */
    public Optional<String> headRevision(String project, String milestoneId) {
        return plans.head(project, milestoneId).map(TestPlanRepository.Head::headRevId);
    }

    private Map<String, TestStanding> of(TestPlanRepository.Head head, Instant since) {
        Map<String, TestStanding> out = new LinkedHashMap<>();
        if (head.headRevId() == null) {
            return out;
        }
        boolean includeCi = new ProjectAttributes(head.projectId(), projectAttrs.definitions(),
                projectAttrs.values(head.projectId())).testCiGate();
        Map<String, TestRunRepository.CaseState> states = runs.countedStates(head.projectId(), head.milestoneId(),
                head.headRevId(), head.headSeq(), includeCi);
        if (since != null) {
            states.values().removeIf(s -> !s.resultAt().isAfter(since));
        }
        List<String> flakyPasses = states.values().stream().filter(TestRunRepository.CaseState::flaky)
                .map(TestRunRepository.CaseState::caseId).toList();
        Map<String, Integer> window = flakyPasses.isEmpty() ? Map.of()
                : runs.flakyInWindow(head.projectId(), head.milestoneId(), head.headRevId(), head.headSeq(), flakyPasses,
                        TestStanding.UNSTABLE_WINDOW, includeCi);
        Set<String> waived = new HashSet<>();
        // a waiver counts for the revision it was approved on only, so one of an earlier head never meets a case of this one
        waivers.ofMilestone(head.projectId(), head.milestoneId(), List.of(TestWaiverState.APPROVED)).stream()
                .filter(w -> Objects.equals(head.headRevId(), w.planRevId())).forEach(w -> waived.add(w.caseId()));
        for (TestPlanRepository.Member member : plans.members(head.headRevId()).values()) {
            if (member.disabled()) {
                continue;
            }
            TestRunRepository.CaseState state = states.get(member.caseId());
            boolean isWaived = waived.contains(member.caseId());
            out.put(member.caseId(), state == null ? TestStanding.of(null, false, 0, isWaived)
                    : TestStanding.of(state.outcome(), state.flaky(), window.getOrDefault(member.caseId(), 0), isWaived));
        }
        return out;
    }

    /** Counts the standings of the head of a milestone again and stores them as the summary of the milestone. */
    public TestTally refreshSummary(String project, String milestoneId) {
        return plans.head(project, milestoneId).map(this::refreshSummary).orElse(TestTally.EMPTY);
    }

    /** Refreshes stored milestone summaries for every milestone plan head of {@code project} (e.g. when test_ci_gate changes). */
    public void refreshAllForProject(String project) {
        plans.heads(project).values().forEach(this::refreshSummary);
    }

    private TestTally refreshSummary(TestPlanRepository.Head head) {
        TestTally tally = TestTally.of(of(head, null).values());
        if (head.headRevId() != null) {
            runs.putSummary(new TestRunRepository.Summary(head.projectId(), head.milestoneId(), head.headRevId(),
                    tally.members(), tally.met(), tally.failed() + tally.errored() + tally.unstable(),
                    tally.notRun() + tally.skipped(), tally.waived(), head.publishSeq()));
        }
        return tally;
    }
}
