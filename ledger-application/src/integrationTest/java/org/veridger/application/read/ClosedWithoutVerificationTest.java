// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneReadinessState;

/**
 * The items of a milestone that were closed without a verification: rejected, merged or cancelled. The readiness counts them
 * as done, and tells how many they are.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ClosedWithoutVerificationTest {

    private static void move(Scenario s, String entity, String id, String to) {
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move(entity, id, 1, to, Scenario.EVIDENCE)));
    }

    private static MilestoneService.Readiness readiness(Scenario s, String name) {
        return s.bean(MilestoneService.class).readiness(s.projectId(), true).stream()
                .filter(row -> name.equals(row.name())).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10025")
    @Test
    @DisplayName("the readiness, the statistics and the project list count the rejected, merged and cancelled items, and the state stays")
    void countsWhatWasNeverVerified(Scenario s) {
        s.ensureMilestone("m");
        s.ensureMilestone("other");
        String milestone = s.bean(MilestoneRepository.class).find(s.projectId(), "m").orElseThrow().id();
        String rejected = s.newIssue("rejected").id();
        String merged = s.newIssue("merged").id();
        String verified = s.verifiedIssue("verified").id();
        String spec = s.newSpec("cancelled").id();
        String task = s.newTask("cancelled").id();
        s.ctx().tx(() -> {
            MilestoneRepository links = s.bean(MilestoneRepository.class);
            for (String issue : List.of(rejected, merged, verified)) {
                links.linkItem(s.projectId(), HistoryEntity.ISSUE, issue, milestone);
            }
            links.linkItem(s.projectId(), HistoryEntity.SPEC, spec, milestone);
            links.linkItem(s.projectId(), HistoryEntity.TASK, task, milestone);
            return true;
        });
        assertThat(readiness(s, "m").closedUnverified()).isZero();

        move(s, "issue", rejected, "NOT_AN_ISSUE");
        MergeFixture.merge(s, merged, 1, s.newIssue("target").id());
        move(s, "spec", spec, "CANCELLED");
        move(s, "task", task, "CANCELLED");

        assertThat(readiness(s, "m").closedUnverified()).isEqualTo(4);
        assertThat(readiness(s, "m").readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        assertThat(readiness(s, "other").closedUnverified()).isZero();
        assertThat(Objects.requireNonNull(s.bean(StatsService.class).stats(new StatsQuery(s.projectId(), null, "m"))
                .readiness()).closedUnverified()).isEqualTo(4);
        ProjectView project = new ProjectView(s.projectId(), s.code(), "t", "t", 1);
        assertThat(s.bean(CatalogService.class).milestonesByProject(List.of(project), false).get(s.projectId()))
                .filteredOn(row -> milestone.equals(row.milestoneId())).singleElement()
                .satisfies(row -> assertThat(row.closedUnverified()).isEqualTo(4));
    }
}
