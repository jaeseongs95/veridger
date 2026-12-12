// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.springframework.stereotype.Component;

/**
 * Where each case of the head revision of the plan of a milestone stands: met, unmet or not run, from the states that count for
 * the head ({@link TestRunRepository#countedStates}). A case that its source turned off is not a member that has to pass: it is
 * left out of the standings. Runs inside the transaction of its caller.
 */
@Component
public class TestStandings {

    private final TestPlanRepository plans;
    private final TestRunRepository runs;

    public TestStandings(TestPlanRepository plans, TestRunRepository runs) {
        this.plans = plans;
        this.runs = runs;
    }

    /**
     * The standing of each enabled member of the head revision of a milestone, by case id; empty when the milestone has no
     * head yet.
     */
    public Map<String, TestStanding> of(String project, String milestoneId) {
        return plans.head(project, milestoneId).map(this::of).orElseGet(Map::of);
    }

    private Map<String, TestStanding> of(TestPlanRepository.Head head) {
        Map<String, TestStanding> out = new LinkedHashMap<>();
        if (head.headRevId() == null) {
            return out;
        }
        Map<String, TestRunRepository.CaseState> states = runs.countedStates(head.projectId(), head.milestoneId(),
                head.headRevId(), head.headSeq());
        List<String> flakyPasses = states.values().stream().filter(TestRunRepository.CaseState::flaky)
                .map(TestRunRepository.CaseState::caseId).toList();
        Map<String, Integer> window = flakyPasses.isEmpty() ? Map.of()
                : runs.flakyInWindow(head.projectId(), head.milestoneId(), head.headRevId(), head.headSeq(), flakyPasses,
                        TestStanding.UNSTABLE_WINDOW);
        for (TestPlanRepository.Member member : plans.members(head.headRevId()).values()) {
            if (member.disabled()) {
                continue;
            }
            TestRunRepository.CaseState state = states.get(member.caseId());
            out.put(member.caseId(), state == null ? TestStanding.of(null, false, 0, false)
                    : TestStanding.of(state.outcome(), state.flaky(), window.getOrDefault(member.caseId(), 0), false));
        }
        return out;
    }

    /** Counts the standings of the head of a milestone again and stores them as the summary of the milestone. */
    public TestTally refreshSummary(String project, String milestoneId) {
        return plans.head(project, milestoneId).map(this::refreshSummary).orElse(TestTally.EMPTY);
    }

    private TestTally refreshSummary(TestPlanRepository.Head head) {
        TestTally tally = TestTally.of(of(head).values());
        if (head.headRevId() != null) {
            runs.putSummary(new TestRunRepository.Summary(head.projectId(), head.milestoneId(), head.headRevId(),
                    tally.members(), tally.met(), tally.failed() + tally.errored() + tally.unstable(),
                    tally.notRun() + tally.skipped(), tally.waived(), head.publishSeq()));
        }
        return tally;
    }
}
