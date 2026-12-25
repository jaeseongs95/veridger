// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * A spec or task that moves to another project leaves the milestones of the project it left (a milestone belongs to one project).
 * Each link that the move removes is recorded in the history of the record, in the same transaction and in the form of an unlink by
 * {@code ledger_batch(op=milestone)}: one {@code UNLINK} row per milestone, with the name of the milestone as the value before and the
 * project of the milestone as its project.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneMoveHistoryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8375")
    @Test
    @DisplayName("a task moved to another project records one UNLINK history row per milestone it leaves, in the form of an op=milestone unlink")
    void aTaskMoveRecordsTheUnlinkOfEachMilestone(Scenario s) {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "task");
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create", "milestone_update");
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "M-A", null);
        milestones.add(s.projectId(), "M-B", null);
        SaveResult moved = freeTask(s, "MV-TASK");
        SaveResult reference = freeTask(s, "REF-TASK");
        link(s, "M-A", List.of(moved.id(), reference.id()), null);
        link(s, "M-B", List.of(moved.id()), null);
        link(s, "M-A", null, List.of(reference.id()));
        // a link to a milestone that is closed is removed and recorded the same way
        milestones.changeStatus(s.projectId(), s.readMilestone(milestoneBId(s)), MilestoneStatus.CLOSED, true, TestOwners.OWNER);

        SaveResult edit = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("task", moved.id(), moved.version(), Map.of("project_id", target)));

        HistoryEntry editRow = s.historyRow(edit.historyId());
        List<HistoryEntry> unlinks = rows(s, HistoryEntity.TASK, moved.id(), HistoryOp.UNLINK);
        assertThat(unlinks).as("one UNLINK history row per milestone that the move left").hasSize(2);
        assertThat(unlinks).extracting(row -> s.changes(Objects.requireNonNull(row.id())).entries().get("milestone").before())
                .containsExactly("M-A", "M-B");
        HistoryEntry referenceUnlink = rows(s, HistoryEntity.TASK, reference.id(), HistoryOp.UNLINK).getFirst();
        assertThat(unlinks.getFirst().changes()).as("the form of an unlink by op=milestone").isEqualTo(referenceUnlink.changes());
        assertSameWrite(unlinks, editRow, s.projectId());
        assertThat(linksOf(s, moved.id())).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8376")
    @Test
    @DisplayName("a spec moved by a batch records the UNLINK history row of the milestone it leaves with the write of the move")
    void aBatchSpecMoveRecordsTheUnlinkOfItsMilestone(Scenario s) {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "spec");
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_create", "milestone_update");
        s.bean(MilestoneService.class).add(s.projectId(), "M-S", null);
        SaveResult spec = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", s.code() + ":MV-SPEC", s.specFields("MV-SPEC")));
        BatchService batch = s.bean(BatchService.class);
        batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "M-S",
                Scenario.REASON, false, null, new BatchOpInput.MilestoneItems(null, List.of(spec.id()), null), null)));

        batch.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Save("spec", Fields.of("project_id", target), Scenario.REASON, spec.id(), spec.version())));

        HistoryEntry editRow = rows(s, HistoryEntity.SPEC, spec.id(), HistoryOp.EDIT).getLast();
        List<HistoryEntry> unlinks = rows(s, HistoryEntity.SPEC, spec.id(), HistoryOp.UNLINK);
        assertThat(unlinks).hasSize(1);
        assertThat(s.changes(Objects.requireNonNull(unlinks.getFirst().id())).entries().get("milestone").before()).isEqualTo("M-S");
        assertThat(s.changes(Objects.requireNonNull(unlinks.getFirst().id())).entries().get("milestone").after()).isNull();
        assertSameWrite(unlinks, editRow, s.projectId());
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM milestone_item WHERE item_kind = 'spec' AND item_id = ?").param(spec.id()).query(Long.class).single())
                .isZero();
    }

    /** The unlink rows belong to the operation that moved the item (author, reason, key) and to the project of the milestones. */
    private static void assertSameWrite(List<HistoryEntry> unlinks, HistoryEntry editRow, String leftProject) {
        assertThat(unlinks).allSatisfy(row -> {
            assertThat(row.projectId()).as("the project of the milestone").isEqualTo(leftProject);
            assertThat(row.authorId()).isEqualTo(editRow.authorId());
            assertThat(row.reason()).isEqualTo(editRow.reason());
            assertThat(row.operationKey()).isEqualTo(editRow.operationKey());
            assertThat(row.id()).isGreaterThan(editRow.id());
        });
    }

    private static void link(Scenario s, String milestone, @Nullable List<String> linkTasks,
            @Nullable List<String> unlinkTasks) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(),
                milestone, Scenario.REASON, false, null,
                linkTasks == null ? null : new BatchOpInput.MilestoneItems(null, null, linkTasks),
                unlinkTasks == null ? null : new BatchOpInput.MilestoneItems(null, null, unlinkTasks))));
    }

    private static List<HistoryEntry> rows(Scenario s, HistoryEntity entity, String id, HistoryOp op) {
        return s.history(entity, id).stream().filter(row -> row.op() == op).toList();
    }

    private static String milestoneBId(Scenario s) {
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream().filter(m -> "M-B".equals(m.name()))
                .findFirst().orElseThrow().id();
    }

    private static SaveResult freeTask(Scenario s, String name) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", s.code() + ":" + name, s.taskFields(name)));
    }

    private static long linksOf(Scenario s, String task) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM milestone_item WHERE item_kind = 'task' AND item_id = ?").param(task).query(Long.class).single();
    }
}
