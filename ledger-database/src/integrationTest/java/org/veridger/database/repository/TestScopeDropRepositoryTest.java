// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/** The cases that were taken out before they were met, and how they are forgotten when their owner has them again. */
@VeridgerKind("INT")
@DatabaseTest
class TestScopeDropRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");

    private LedgerTestContext ctx;
    private Project project;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        project = new Seed(ctx).project();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d25-3")
    @Test
    @DisplayName("a dropped case is forgotten when its task or its milestone has it again and stays otherwise, only the named cases "
            + "are looked at when they are given, and nothing is deleted when there is no drop")
    void returnedCasesAreForgotten() {
        TestCaseRows rows = new TestCaseRows(ctx.jdbc(), project, T0);
        String id = project.id().value();
        String milestone = rows.milestone("1.0", 1);
        List<String> cases = rows.numbered(1, 2, 3);
        Owner task = new Owner(HistoryEntity.TASK.token(), project.code().value() + "-T-0001");
        Owner ofMilestone = new Owner(HistoryEntity.MILESTONE.name(), milestone);
        TestCaseRepository catalog = ctx.bean(TestCaseRepository.class);
        TestScopeRepository scopes = ctx.bean(TestScopeRepository.class);
        TestScopeDropRepository drops = ctx.bean(TestScopeDropRepository.class);
        ctx.spy().clear();
        ctx.txVoid(() -> drops.deleteReturned(milestone));
        assertThat(ctx.spy().statements()).noneMatch(sql -> sql.startsWith("DELETE"));

        long history = historyRow();
        ctx.txVoid(() -> {
            // the milestone has the first case again, its link of the third is switched off
            catalog.linkCases(List.of(
                    new TestCaseRepository.MilestoneLink(id, cases.get(0), milestone, false, 0, Seed.ALICE.value(), T0),
                    new TestCaseRepository.MilestoneLink(id, cases.get(2), milestone, true, 0, Seed.ALICE.value(), T0)));
            scopes.replaceMembers(task, id, milestone, List.of(cases.get(0)));
            drops.replace(task, id, milestone, cases.subList(0, 2), history);
            drops.replace(ofMilestone, id, milestone, List.of(cases.get(0), cases.get(2)), history);
        });

        ctx.txVoid(() -> drops.deleteReturned(milestone, List.of(cases.get(1), cases.get(2))));
        assertThat(kept(milestone)).hasSize(4);

        ctx.txVoid(() -> drops.deleteReturned(milestone));
        assertThat(kept(milestone)).containsExactlyInAnyOrder(task.entity() + " " + cases.get(1),
                ofMilestone.entity() + " " + cases.get(2));
    }

    private List<String> kept(String milestone) {
        return ctx.jdbc().sql("SELECT owner_entity, case_id FROM test_scope_drop WHERE milestone_id = ?").param(milestone)
                .query((rs, _) -> rs.getString(1) + " " + rs.getString(2)).list();
    }

    private long historyRow() {
        long id = ctx.tx(() -> ctx.bean(IdAllocator.class).next(Counter.HISTORY));
        ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(id, T0, Seed.ALICE, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.TASK, project.code().value() + "-T-0001", HistoryOp.EDIT, null, null,
                JsonDocument.EMPTY_OBJECT, null, "the case is not needed", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null, null, project.id().value())));
        return id;
    }
}
