// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.TestTally;

/**
 * The test cases that the items of a milestone ask for to be completed, and how many of them are not met. A case that several
 * items ask for counts once, and it is met by the rule of the test summary of the milestone ({@link TestStandings}). It reads in
 * the transaction of its caller.
 */
@Component
@RequiredArgsConstructor
public class MilestoneItemTests {

    private final ProjectAttributeService attributes;
    private final TestScopeRepository scopes;
    private final TestStandings standings;

    /** The cases of one milestone, and those of them that are not met. */
    public record Count(long total, long unmet) {

        public static final Count NONE = new Count(0, 0);
    }

    /** The counts by milestone; a milestone without such a case is left out, and all are when the test gate is off. */
    public Map<String, Count> of(String project, Collection<String> milestoneIds) {
        if (milestoneIds.isEmpty() || !attributes.of(project).testGate()) {
            return Map.of();
        }
        Map<String, Set<String>> cases = new HashMap<>(scopes.caseIdsByMilestone(project));
        cases.keySet().retainAll(Set.copyOf(milestoneIds));
        Map<String, Count> counts = new HashMap<>();
        standings.ofScopes(project, cases).forEach((milestone, scoped) -> {
            TestTally tally = TestTally.of(scoped.standings().values());
            counts.put(milestone, new Count(tally.members(), tally.unmet()));
        });
        return counts;
    }
}
