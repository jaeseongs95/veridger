// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.MilestoneArchiveRepository;
import org.veridger.database.repository.ProjectVersionRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;

/** The readiness counts of the versions of a project that T-0021 must keep when the SQL joins each kind once. */
@DatabaseTest
class VersionReadinessSqlTuningTest {

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    @Test
    @DisplayName("T0021-01: every kind is counted per version, MET criteria count as met, a version without links "
            + "counts 0, a link whose target is gone and an archived criterion count nothing")
    void readinessCountsEachKindPerVersion() {
        Project project = seed.project();
        Project other = seed.project();
        String p = project.code().value();
        var issue1 = seed.issue(project, 1, "i1", LedgerTestContext.START);
        var issue2 = seed.issue(project, 2, "i2", LedgerTestContext.START);
        var spec = seed.spec(project, 1, "s1", LedgerTestContext.START);
        var task = seed.task(project, 1, "t1");
        var met = seed.criterion(project, p + "-C-1", "live", "c1");
        var open = seed.criterion(project, p + "-C-2", "live", "c2");
        var archived = seed.criterion(project, p + "-C-3", "gone", "c3");
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(CriterionRepository.class)
                .save(met.transitioned(CriterionState.MET))));
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(CriterionRepository.class)
                .save(archived.transitioned(CriterionState.MET))));
        ctx.tx(() -> ctx.bean(MilestoneArchiveRepository.class).change(project.id(), "gone", true));
        var otherIssue = seed.issue(other, 1, "other", LedgerTestContext.START);

        ProjectVersionRepository versions = ctx.bean(ProjectVersionRepository.class);
        String projectId = project.id().value();
        ctx.tx(() -> {
            versions.insert(projectId, "va", "a-full", "d");
            versions.insert(projectId, "vb", "b-empty", "d");
            versions.insert(projectId, "vc", "c-issues-only", "d");
            versions.insert(other.id().value(), "vx", "x", "d");
            versions.linkItem(projectId, HistoryEntity.ISSUE, issue1.id().value(), "va");
            versions.linkItem(projectId, HistoryEntity.ISSUE, issue2.id().value(), "va");
            versions.linkItem(projectId, HistoryEntity.ISSUE, issue1.id().value(), "vc");
            versions.linkItem(projectId, HistoryEntity.ISSUE, p + "-I-9999", "va");
            versions.linkItem(projectId, HistoryEntity.SPEC, spec.id().value(), "va");
            versions.linkItem(projectId, HistoryEntity.TASK, task.id().value(), "va");
            versions.linkItem(projectId, HistoryEntity.CRITERION, met.id().value(), "va");
            versions.linkItem(projectId, HistoryEntity.CRITERION, open.id().value(), "va");
            versions.linkItem(projectId, HistoryEntity.CRITERION, archived.id().value(), "va");
            versions.linkItem(other.id().value(), HistoryEntity.ISSUE, otherIssue.id().value(), "vx");
            return null;
        });

        List<ProjectVersionRepository.Readiness> rows = versions.readiness(projectId);
        assertThat(rows).containsExactly(
                new ProjectVersionRepository.Readiness("va", "a-full", 2, 1, 1, 2, 1),
                new ProjectVersionRepository.Readiness("vb", "b-empty", 0, 0, 0, 0, 0),
                new ProjectVersionRepository.Readiness("vc", "c-issues-only", 1, 0, 0, 0, 0));
        assertThat(versions.readiness(other.id().value())).containsExactly(
                new ProjectVersionRepository.Readiness("vx", "x", 1, 0, 0, 0, 0));
        assertThat(versions.readiness("no-such-project")).isEmpty();
    }
}
