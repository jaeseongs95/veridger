// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;

@VeridgerKind("UNIT")
class LeftBehindWorkTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8423")
    @Test
    @DisplayName("work is left behind in a milestone of any status with an open issue, specification or task that another milestone follows; the order stays oldest first")
    void milestonesWithOpenItemsThatHaveALaterOne() {
        List<Readiness> inOrder = List.of(
                milestone("issue", MilestoneStatus.ACTIVE, 1, 0, 0),
                milestone("done", MilestoneStatus.ACTIVE, 0, 0, 0),
                milestone("closed", MilestoneStatus.CLOSED, 1, 0, 0),
                milestone("spec", MilestoneStatus.ACTIVE, 0, 1, 0),
                milestone("task", MilestoneStatus.ACTIVE, 0, 0, 1),
                milestone("archived", MilestoneStatus.ARCHIVED, 0, 0, 0));

        assertThat(LeftBehindWork.of(inOrder)).extracting(Readiness::name).containsExactly("issue", "closed", "spec", "task");
        // the newest has nothing after it
        assertThat(LeftBehindWork.of(inOrder.subList(0, 5))).extracting(Readiness::name).containsExactly("issue", "closed", "spec");
        assertThat(LeftBehindWork.of(List.of(milestone("only", MilestoneStatus.ACTIVE, 3, 0, 0)))).isEmpty();
        assertThat(LeftBehindWork.of(List.of())).isEmpty();
    }

    private static Readiness milestone(String name, MilestoneStatus status, long openIssues, long openSpecs, long openTasks) {
        return new Readiness(name, name, null, status, openIssues, openIssues, openSpecs, openSpecs, openTasks, openTasks,
                MilestoneReadinessState.BLOCKED, 1L);
    }
}
