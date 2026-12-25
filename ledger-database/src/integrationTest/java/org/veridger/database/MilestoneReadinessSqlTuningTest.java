// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;

/** Readiness counts per milestone in single-query joins across issue, spec, task, and criterion. */
@VeridgerKind("INT")
@DatabaseTest
class MilestoneReadinessSqlTuningTest {

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0342")
    @Test
    @DisplayName("every kind is counted per milestone, gate progress reflects MET/NOT_MET/COMPLETED, and includeInactive toggles CLOSED/ARCHIVED")
    void readinessCountsEachKindPerMilestone() {
        Project project = seed.project();
        Project other = seed.project();
        String p = project.code().value();
        var issue1 = seed.issue(project, 1, "i1", LedgerTestContext.START);
        var issue2 = seed.issue(project, 2, "i2", LedgerTestContext.START);
        var spec = seed.spec(project, 1, "s1", LedgerTestContext.START);
        var task = seed.task(project, 1, "t1");
        var otherIssue = seed.issue(other, 1, "other", LedgerTestContext.START);

        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String projectId = project.id().value();
        ctx.txVoid(() -> {
            milestones.insert(projectId, "ma", "a-full", "d");
            milestones.insert(projectId, "mb", "b-empty", "d");
            milestones.insert(projectId, "mc", "c-issues-only", "d");
            milestones.insert(projectId, "md", "d-archived", "d");
            milestones.updateStatus(projectId, "mc", MilestoneStatus.CLOSED);
            milestones.updateStatus(projectId, "md", MilestoneStatus.ARCHIVED);
            milestones.insert(other.id().value(), "mx", "x", "d");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, issue1.id().value(), "ma");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, issue2.id().value(), "ma");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, issue1.id().value(), "mc");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, p + "-I-9999", "ma");
            milestones.linkItem(projectId, HistoryEntity.SPEC, spec.id().value(), "ma");
            milestones.linkItem(projectId, HistoryEntity.TASK, task.id().value(), "ma");
            milestones.linkItem(other.id().value(), HistoryEntity.ISSUE, otherIssue.id().value(), "mx");
        });

        var met = seed.criterion(project, p + "-C-1", "a-full", "c1");
        var open = seed.criterion(project, p + "-C-2", "a-full", "c2");
        var notMet = seed.criterion(project, p + "-C-3", "a-full", "c3");
        var comp = seed.criterion(project, p + "-C-4", "a-full", "c4");
        var archived = seed.criterion(project, p + "-C-5", "d-archived", "c5");
        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
            CriterionRepository repo = ctx.bean(CriterionRepository.class);
            repo.save(met.transitioned(CriterionState.MET));
            repo.save(notMet.transitioned(CriterionState.NOT_MET));
            repo.save(comp.transitioned(CriterionState.COMPLETED));
            repo.save(archived.transitioned(CriterionState.MET));
        }));
        assertThat(open.state()).isEqualTo(CriterionState.UNKNOWN);

        List<MilestoneRepository.Readiness> activeOnly = milestones.readiness(projectId, false);
        assertThat(activeOnly).containsExactly(
                new MilestoneRepository.Readiness("ma", "a-full", "d", MilestoneStatus.ACTIVE,
                        2, 2, 1, 1, 1, 1, 4, 1, 1, 1, 1L),
                new MilestoneRepository.Readiness("mb", "b-empty", "d", MilestoneStatus.ACTIVE,
                        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2L));

        List<MilestoneRepository.Readiness> all = milestones.readiness(projectId, true);
        assertThat(all).containsExactly(
                new MilestoneRepository.Readiness("ma", "a-full", "d", MilestoneStatus.ACTIVE,
                        2, 2, 1, 1, 1, 1, 4, 1, 1, 1, 1L),
                new MilestoneRepository.Readiness("mb", "b-empty", "d", MilestoneStatus.ACTIVE,
                        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2L),
                new MilestoneRepository.Readiness("mc", "c-issues-only", "d", MilestoneStatus.CLOSED,
                        1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 3L, 0L, 0L, 0L, 0L, 0L, 1L),
                new MilestoneRepository.Readiness("md", "d-archived", "d", MilestoneStatus.ARCHIVED,
                        0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 4L, 0L, 0L, 0L, 0L, 0L, 1L));

        assertThat(milestones.readinessForProjects(List.of(projectId, other.id().value()), false))
                .containsKeys(projectId, other.id().value());
        assertThat(milestones.readinessForProjects(List.of(), false)).isEmpty();
        assertThat(milestones.readiness("no-such-project", false)).isEmpty();
    }
}
