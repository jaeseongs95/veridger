// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;

/** Readiness counts per milestone in single-query joins across issue, spec and task. */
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
    @DisplayName("every kind of item is counted per milestone and includeInactive toggles CLOSED/ARCHIVED")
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
        // a milestone id is unique in the whole database: the prefix of the project keeps the order of the ids
        String ms = projectId + "|";
        ctx.txVoid(() -> {
            milestones.insert(projectId, ms + "ma", "a-full", "d");
            milestones.insert(projectId, ms + "mb", "b-empty", "d");
            milestones.insert(projectId, ms + "mc", "c-issues-only", "d");
            milestones.insert(projectId, ms + "md", "d-archived", "d");
            milestones.updateStatus(projectId, ms + "mc", MilestoneStatus.CLOSED);
            milestones.updateStatus(projectId, ms + "md", MilestoneStatus.ARCHIVED);
            milestones.insert(other.id().value(), ms + "mx", "x", "d");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, issue1.id().value(), ms + "ma");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, issue2.id().value(), ms + "ma");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, issue1.id().value(), ms + "mc");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, p + "-I-9999", ms + "ma");
            milestones.linkItem(projectId, HistoryEntity.SPEC, spec.id().value(), ms + "ma");
            milestones.linkItem(projectId, HistoryEntity.TASK, task.id().value(), ms + "ma");
            milestones.linkItem(other.id().value(), HistoryEntity.ISSUE, otherIssue.id().value(), ms + "mx");
        });

        var full = new MilestoneRepository.Readiness(ms + "ma", "a-full", "d", MilestoneStatus.ACTIVE,
                2, 2, 1, 1, 1, 1, 1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
        var empty = new MilestoneRepository.Readiness(ms + "mb", "b-empty", "d", MilestoneStatus.ACTIVE,
                0, 0, 0, 0, 0, 0, 2L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 3L, 0L, 0L, 0L);
        List<MilestoneRepository.Readiness> activeOnly = milestones.readiness(projectId, false);
        assertThat(activeOnly).containsExactly(full, empty);

        List<MilestoneRepository.Readiness> all = milestones.readiness(projectId, true);
        assertThat(all).containsExactly(full, empty,
                new MilestoneRepository.Readiness(ms + "mc", "c-issues-only", "d", MilestoneStatus.CLOSED,
                        1, 1, 0, 0, 0, 0, 3L, 0L, 0L, 0L, 0L, 0L, 0L, 1L, 3L, 0L, 0L, 0L),
                new MilestoneRepository.Readiness(ms + "md", "d-archived", "d", MilestoneStatus.ARCHIVED,
                        0, 0, 0, 0, 0, 0, 4L, 0L, 0L, 0L, 0L, 0L, 0L, 1L, 4L, 0L, 0L, 0L));

        assertReadAlone(milestones, projectId);

        assertThat(milestones.readinessForProjects(List.of(projectId, other.id().value()), false))
                .containsKeys(projectId, other.id().value());
        assertThat(milestones.readinessForProjects(List.of(), false)).isEmpty();
        assertThat(milestones.readiness("no-such-project", false)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10484")
    @Test
    @DisplayName("open_earlier counts the open items of earlier milestones, of any status, that neither the milestone nor a later one holds; finished items and other projects count nothing")
    void openEarlierCountsTheWorkLeftBehind() {
        Project project = seed.project();
        Project other = seed.project();
        var onlyInA = seed.issue(project, 1, "only in a", LedgerTestContext.START);
        var onlyInB = seed.issue(project, 2, "only in b", LedgerTestContext.START);
        var verified = seed.issue(project, 3, "verified", LedgerTestContext.START);
        var notAnIssue = seed.issue(project, 4, "not an issue", LedgerTestContext.START);
        var spec = seed.spec(project, 1, "open spec", LedgerTestContext.START);
        var cancelledSpec = seed.spec(project, 2, "cancelled spec", LedgerTestContext.START);
        var carried = seed.task(project, 1, "carried to c");
        var cancelledTask = seed.task(project, 2, "cancelled task");
        var foreign = seed.issue(other, 1, "foreign", LedgerTestContext.START);
        ctx.jdbc().sql("UPDATE issue SET status = 'VERIFIED' WHERE id = :id").param("id", verified.id().value()).update();
        ctx.jdbc().sql("UPDATE issue SET status = 'NOT_AN_ISSUE' WHERE id = :id").param("id", notAnIssue.id().value())
                .update();
        ctx.jdbc().sql("UPDATE spec SET status = 'CANCELLED' WHERE id = :id").param("id", cancelledSpec.id().value())
                .update();
        ctx.jdbc().sql("UPDATE task SET state = 'CANCELLED' WHERE id = :id").param("id", cancelledTask.id().value())
                .update();

        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String projectId = project.id().value();
        String otherId = other.id().value();
        // a milestone id is unique in the whole database; its name stays the letter
        String ms = projectId + "|";
        ctx.txVoid(() -> {
            for (String name : List.of("a", "b", "c", "d")) {
                milestones.insert(projectId, ms + name, name, null);
            }
            milestones.insert(otherId, ms + "x", "x", null);
            milestones.insert(otherId, ms + "y", "y", null);
            for (String id : List.of(onlyInA.id().value(), verified.id().value(), notAnIssue.id().value())) {
                milestones.linkItem(projectId, HistoryEntity.ISSUE, id, ms + "a");
            }
            milestones.linkItem(projectId, HistoryEntity.SPEC, spec.id().value(), ms + "a");
            milestones.linkItem(projectId, HistoryEntity.SPEC, cancelledSpec.id().value(), ms + "a");
            milestones.linkItem(projectId, HistoryEntity.TASK, carried.id().value(), ms + "a");
            milestones.linkItem(projectId, HistoryEntity.TASK, cancelledTask.id().value(), ms + "a");
            milestones.linkItem(projectId, HistoryEntity.ISSUE, onlyInB.id().value(), ms + "b");
            milestones.linkItem(projectId, HistoryEntity.TASK, carried.id().value(), ms + "c");
            milestones.linkItem(otherId, HistoryEntity.ISSUE, foreign.id().value(), ms + "x");
            milestones.updateStatus(projectId, ms + "a", MilestoneStatus.CLOSED);
            milestones.updateStatus(projectId, ms + "c", MilestoneStatus.ARCHIVED);
        });

        assertThat(milestones.readiness(projectId, true))
                .extracting(MilestoneRepository.Readiness::id, MilestoneRepository.Readiness::openEarlier)
                .containsExactly(tuple(ms + "a", 0L), tuple(ms + "b", 2L), tuple(ms + "c", 3L), tuple(ms + "d", 4L));
        assertThat(milestones.readiness(projectId, false))
                .extracting(MilestoneRepository.Readiness::id, MilestoneRepository.Readiness::openEarlier)
                .containsExactly(tuple(ms + "b", 2L), tuple(ms + "d", 4L));
        assertThat(milestones.readiness(otherId, true))
                .extracting(MilestoneRepository.Readiness::id, MilestoneRepository.Readiness::openEarlier)
                .containsExactly(tuple(ms + "x", 0L), tuple(ms + "y", 1L));
        assertReadAlone(milestones, projectId);
        assertReadAlone(milestones, otherId);
        assertThat(milestones.readinessOf(otherId, ms + "a")).as("a milestone of another project").isEmpty();

        // the list holds what the count counts: the carried task only until the milestone that holds it, finished items never
        var openA = new MilestoneRepository.OpenItem("issue", onlyInA.id().value(), "only in a",
                stateOf("issue", onlyInA.id().value()));
        var openSpec = new MilestoneRepository.OpenItem("spec", spec.id().value(), "open spec", stateOf("spec", spec.id().value()));
        var openCarried = new MilestoneRepository.OpenItem("task", carried.id().value(), "carried to c",
                stateOf("task", carried.id().value()));
        var openB = new MilestoneRepository.OpenItem("issue", onlyInB.id().value(), "only in b",
                stateOf("issue", onlyInB.id().value()));
        assertThat(openEarlierItems(milestones, projectId, ms + "a")).isEmpty();
        assertThat(openEarlierItems(milestones, projectId, ms + "b")).containsExactly(openA, openSpec);
        assertThat(openEarlierItems(milestones, projectId, ms + "c")).containsExactly(openA, openSpec, openB);
        assertThat(openEarlierItems(milestones, projectId, ms + "d")).containsExactly(openA, openSpec, openCarried, openB);
        assertThat(openEarlierItems(milestones, otherId, ms + "y")).extracting(MilestoneRepository.OpenItem::id)
                .containsExactly(foreign.id().value());
    }

    /** One milestone read alone gives the row that it has among all milestones of its project. */
    private static void assertReadAlone(MilestoneRepository milestones, String project) {
        assertThat(milestones.readiness(project, true)).isNotEmpty()
                .allSatisfy(row -> assertThat(milestones.readinessOf(project, row.id())).contains(row));
    }

    private static List<MilestoneRepository.OpenItem> openEarlierItems(MilestoneRepository milestones, String project,
            String milestoneId) {
        return List.copyOf(milestones.openEarlierItems(project,
                milestones.findById(project, milestoneId).orElseThrow().sortOrder()).keySet());
    }

    /** The stored state of a seeded record. */
    private String stateOf(String table, String id) {
        String column = "task".equals(table) ? "state" : "status";
        return ctx.jdbc().sql("SELECT " + column + " FROM " + table + " WHERE id = :id").param("id", id)
                .query(String.class).single();
    }
}
