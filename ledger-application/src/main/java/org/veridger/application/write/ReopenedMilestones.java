// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.springframework.stereotype.Component;
import org.veridger.application.tests.TestStandings;

/**
 * Brings the test scopes and the test summary of a milestone up to date when the owner reopens it. A case that is retired or gets
 * other tags while a milestone is closed or archived leaves the scopes of that milestone as they were, so they are counted again
 * once the milestone takes work.
 */
@Component
public class ReopenedMilestones {

    private final TestScopes scopes;
    private final TestStandings standings;

    ReopenedMilestones(TestScopes scopes, TestStandings standings) {
        this.scopes = scopes;
        this.standings = standings;
    }

    /** Counts the scopes and the summary of the milestone again; the caller holds the row of the project. */
    public void refresh(String project, String milestoneId) {
        scopes.refreshMilestone(project, milestoneId);
        standings.refreshSummary(project, milestoneId);
    }
}
