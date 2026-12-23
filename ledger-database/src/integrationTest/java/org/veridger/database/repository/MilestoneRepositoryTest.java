// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;

/** The milestones of a project: listed, named, placed in their order and renumbered, and the issues, specifications, tasks and criteria they hold. */
@VeridgerKind("INT")
@DatabaseTest
class MilestoneRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");

    private LedgerTestContext ctx;
    private MilestoneRepository milestones;
    private Seed seed;
    private Project project;
    private String pid;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        milestones = ctx.bean(MilestoneRepository.class);
        seed = new Seed(ctx);
        project = seed.project();
        pid = project.id().value();
    }

    private String milestone(String name) {
        String id = pid + "|" + name;
        ctx.tx(() -> milestones.insert(pid, id, name, "about " + name));
        return id;
    }

    private void link(HistoryEntity kind, String item, String milestoneId) {
        assertThat(ctx.tx(() -> milestones.linkItem(pid, kind, item, milestoneId))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7437")
    @Test
    @DisplayName("the milestones of some projects are listed per project in their order, the closed ones only when asked for; no "
            + "projects have none")
    void milestonesAreListedInTheirOrder() {
        String first = milestone("1.0");
        String second = milestone("2.0");
        String third = milestone("3.0");
        Project other = seed.project();
        String foreign = other.id().value() + "|9.0";
        ctx.tx(() -> milestones.insert(other.id().value(), foreign, "9.0", null));
        ctx.tx(() -> milestones.updateStatus(pid, second, MilestoneStatus.CLOSED));

        assertThat(milestones.list(List.of(pid), true)).extracting(MilestoneRepository.Entry::id).containsExactly(first, second, third);
        assertThat(milestones.list(List.of(pid), false)).extracting(MilestoneRepository.Entry::id).containsExactly(first, third);
        assertThat(milestones.list(List.of(pid, other.id().value()), false)).extracting(MilestoneRepository.Entry::projectId)
                .containsOnly(pid, other.id().value()).hasSize(3);
        assertThat(milestones.list(List.of(pid), true).getFirst()).isEqualTo(new MilestoneRepository.Entry(pid, first, "1.0",
                "about 1.0", MilestoneStatus.ACTIVE, 1));
        assertThat(milestones.list(List.of(), true)).isEmpty();
        assertThat(milestones.list(null, true)).isEmpty();
        assertThat(milestones.projectsWithMilestones()).contains(pid, other.id().value());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7438")
    @Test
    @DisplayName("a milestone is found by its id in its project only, and its current name by its id")
    void aMilestoneIsFoundById() {
        String first = milestone("1.0");
        ctx.txVoid(() -> milestones.update(pid, first, "1.0-final", null));

        assertThat(milestones.findById(pid, first)).contains(new MilestoneRepository.Stored(first, "1.0-final", null,
                MilestoneStatus.ACTIVE, 1));
        assertThat(milestones.findById(seed.project().id().value(), first)).isEmpty();
        assertThat(milestones.names(List.of(first, "no-such-milestone"))).containsExactly(Map.entry(first, "1.0-final"));
        assertThat(milestones.names(List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7439")
    @Test
    @DisplayName("renumbering gives the milestones their new places even where a new place is the old place of another; an empty "
            + "order changes nothing")
    void milestonesAreRenumbered() {
        String first = milestone("1.0");
        String second = milestone("2.0");
        String third = milestone("3.0");

        assertThat(ctx.tx(() -> milestones.renumber(pid, Map.of(first, 3L, third, 1L)))).isEqualTo(2);
        assertThat(milestones.placements(pid)).containsExactly(new MilestoneRepository.Placement(third, "3.0", 1),
                new MilestoneRepository.Placement(second, "2.0", 2), new MilestoneRepository.Placement(first, "1.0", 3));
        assertThat(ctx.tx(() -> milestones.renumber(pid, Map.of()))).isZero();
        assertThat(ctx.tx(() -> milestones.renumber(pid, Map.of("no-such-milestone", 7L)))).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7440")
    @Test
    @DisplayName("a milestone that is not numbered yet sorts first and puts its project among those to number")
    void unnumberedMilestonesAreFound() {
        milestone("1.0");
        String upgraded = pid + "|0.9";
        ctx.bean(JdbcClient.class).sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES (:id, :project, '0.9', "
                + "-1, 'ACTIVE')").param("id", upgraded).param("project", pid).update();

        assertThat(milestones.projectsToNumber()).contains(pid);
        assertThat(milestones.placements(pid)).extracting(MilestoneRepository.Placement::id).first().isEqualTo(upgraded);
        assertThat(ctx.tx(() -> milestones.insert(pid, pid + "|2.0", "2.0", null))).as("after the largest number").isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7441")
    @Test
    @DisplayName("an item is unlinked from one milestone once; a milestone of another kind of item is refused")
    void anItemIsUnlinked() {
        String first = milestone("1.0");
        String issue = seed.issue(project, 1, "an issue", T0).id().value();
        link(HistoryEntity.ISSUE, issue, first);

        assertThat(ctx.tx(() -> milestones.unlinkItem(pid, HistoryEntity.ISSUE, issue, first))).isTrue();
        assertThat(ctx.tx(() -> milestones.unlinkItem(pid, HistoryEntity.ISSUE, issue, first))).isFalse();
        assertThat(milestones.milestonesForItem(pid, HistoryEntity.ISSUE, issue)).isEmpty();
        assertThatThrownBy(() -> milestones.unlinkItem(pid, HistoryEntity.MILESTONE, issue, first))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7442")
    @Test
    @DisplayName("the items of a milestone of each kind are listed by id after a key, at most as many as asked for, with their title "
            + "and state")
    void theItemsOfAMilestone() {
        String first = milestone("1.0");
        String other = milestone("2.0");
        String issue1 = seed.issue(project, 1, "first issue", T0).id().value();
        String issue2 = seed.issue(project, 2, "second issue", T0).id().value();
        String issue3 = seed.issue(project, 3, "elsewhere", T0).id().value();
        String spec = seed.spec(project, 1, "a spec", T0).id().value();
        String task = seed.task(project, 1, "a task").id().value();
        link(HistoryEntity.ISSUE, issue2, first);
        link(HistoryEntity.ISSUE, issue1, first);
        link(HistoryEntity.ISSUE, issue3, other);
        link(HistoryEntity.SPEC, spec, first);
        link(HistoryEntity.TASK, task, first);

        assertThat(milestones.items(pid, first, HistoryEntity.ISSUE, null, 10)).containsExactly(
                new MilestoneRepository.Item(issue1, "first issue", "OPEN"), new MilestoneRepository.Item(issue2, "second issue", "OPEN"));
        assertThat(milestones.items(pid, first, HistoryEntity.ISSUE, issue1, 10)).extracting(MilestoneRepository.Item::id)
                .containsExactly(issue2);
        assertThat(milestones.items(pid, first, HistoryEntity.ISSUE, null, 1)).extracting(MilestoneRepository.Item::id)
                .containsExactly(issue1);
        assertThat(milestones.items(pid, first, HistoryEntity.SPEC, null, 10)).extracting(MilestoneRepository.Item::id,
                MilestoneRepository.Item::title).containsExactly(tuple(spec, "a spec"));
        assertThat(milestones.items(pid, first, HistoryEntity.TASK, null, 10)).singleElement()
                .satisfies(item -> assertThat(item.state()).isNotBlank());
        assertThat(milestones.items(pid, other, HistoryEntity.TASK, null, 10)).isEmpty();
        assertThatThrownBy(() -> milestones.items(pid, first, HistoryEntity.MILESTONE, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7443")
    @Test
    @DisplayName("the criteria of a milestone are listed by id after a key with their code and state")
    void theCriteriaOfAMilestone() {
        String first = milestone("1.0");
        JdbcClient jdbc = ctx.bean(JdbcClient.class);
        for (String n : List.of("2", "1", "3")) {
            String id = pid + "-C-" + n;
            jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, state, version, created_by) "
                    + "VALUES (:id, :id, :project, :milestone, :code, 'PLANNED', 1, 'user:owner')").param("id", id).param("project", pid)
                    .param("milestone", first).param("code", "G" + n).update();
        }

        assertThat(milestones.items(pid, first, HistoryEntity.CRITERION, null, 10)).containsExactly(
                new MilestoneRepository.Item(pid + "-C-1", "G1", "PLANNED"), new MilestoneRepository.Item(pid + "-C-2", "G2", "PLANNED"),
                new MilestoneRepository.Item(pid + "-C-3", "G3", "PLANNED"));
        assertThat(milestones.items(pid, first, HistoryEntity.CRITERION, pid + "-C-1", 1)).extracting(MilestoneRepository.Item::id)
                .containsExactly(pid + "-C-2");
    }
}
