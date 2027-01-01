// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.TestTally;

/**
 * The test cases that the issues and tasks of a milestone need in order to be completed, and how many of them passed. A case that
 * several of them need counts once, and it is met by the rule of the test summary of the milestone ({@link TestStandings}). Only the
 * page of one milestone shows them: a list of milestones does not read the cases of each. It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor
public class MilestoneItemTests {

    private final ProjectAttributeService attributes;
    private final TestStandings standings;

    /** The cases of one milestone, and those of them that are met. */
    public record Count(long total, long passed) {

        public static final Count NONE = new Count(0, 0);
    }

    /** The count of a milestone; none when the test gate is off. */
    public Count of(String project, String milestoneId) {
        return of(project, milestoneId, attributes.of(project));
    }

    /** As {@link #of(String, String)}, for a page that has read the attributes of the project. */
    public Count of(String project, String milestoneId, ProjectAttributes read) {
        if (!read.testGate()) {
            return Count.NONE;
        }
        TestTally tally = standings.scopedTally(project, milestoneId, read.testCiGate());
        return new Count(tally.members(), tally.met());
    }
}
