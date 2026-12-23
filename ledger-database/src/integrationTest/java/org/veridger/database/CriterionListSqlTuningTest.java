// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * Semantics of the criterion list that the change must keep: the dates a criterion shows come from its
 * history (first CREATE or IMPORT, last row of any kind), a criterion without history has no dates, and the date
 * filters and the date order still see the same rows as the list without them.
 */
@VeridgerKind("INT")
@DatabaseTest
class CriterionListSqlTuningTest {

    /** Far from the times other tests use, because the history of all tests shares one database. */
    private static final Instant T0 = LedgerTestContext.START.plus(Duration.ofDays(4000));

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    private void history(String criterionId, HistoryOp op, Instant at) {
        IdAllocator ids = ctx.bean(IdAllocator.class);
        boolean imported = op == HistoryOp.IMPORT;
        ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(ids.next(Counter.HISTORY), at,
                AuthorId.of("claude:alice"), "ledger_author", imported ? ActorAssurance.IMPORTED_LOGIN
                        : ActorAssurance.DECLARED, HistoryEntity.CRITERION, criterionId, op, null, null,
                JsonDocument.EMPTY_OBJECT, null, "a reason of enough length", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), imported ? "legacy" : null, null)));
    }

    /** Criteria 1..5 of a project: created+edited, imported, without history, edited only, created twice. */
    private Project seedFive(List<String> ids) {
        Project project = seed.project();
        String prefix = project.code().value() + "-C-";
        for (int i = 1; i <= 5; i++) {
            seed.criterion(project, prefix + i, i % 2 == 0 ? "r2" : "r1", "c" + i);
            ids.add(prefix + i);
        }
        history(ids.get(0), HistoryOp.CREATE, T0.plusSeconds(10));
        history(ids.get(0), HistoryOp.EDIT, T0.plusSeconds(50));
        history(ids.get(1), HistoryOp.IMPORT, T0.plusSeconds(20));
        history(ids.get(3), HistoryOp.EDIT, T0.plusSeconds(40));
        history(ids.get(4), HistoryOp.CREATE, T0.plusSeconds(30));
        history(ids.get(4), HistoryOp.CREATE, T0.plusSeconds(35));
        return project;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0154")
    @Test
    @DisplayName("the dates shown without a date condition are the first CREATE/IMPORT and the last history row, "
            + "absent without history")
    void datesShownWithoutDateConditionComeFromTheHistoryOfEachRow() {
        List<String> ids = new ArrayList<>();
        Project project = seedFive(ids);
        var page = ctx.bean(CriterionQueryRepository.class).page(project.id(), CriterionQueryRepository.Filter.NONE,
                MaxRows.DEFAULT, null);
        assertThat(page.rows()).extracting(c -> c.id().value()).containsExactly(ids.get(4), ids.get(3), ids.get(2),
                ids.get(1), ids.get(0));
        assertThat(page.rows()).extracting(CriterionQueryRepository.CriterionSummary::createdAt)
                .containsExactly(T0.plusSeconds(30), null, null, T0.plusSeconds(20), T0.plusSeconds(10));
        assertThat(page.rows()).extracting(CriterionQueryRepository.CriterionSummary::updatedAt)
                .containsExactly(T0.plusSeconds(35), T0.plusSeconds(40), null, T0.plusSeconds(20),
                        T0.plusSeconds(50));
        assertThat(page.truncated()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0155")
    @Test
    @DisplayName("pages through ids keep their dates and end exactly where the list ends; count equals the list")
    void pagesKeepDatesAndTheCountEqualsTheList() {
        List<String> ids = new ArrayList<>();
        Project project = seedFive(ids);
        CriterionQueryRepository queries = ctx.bean(CriterionQueryRepository.class);
        var first = queries.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(2), null);
        assertThat(first.truncated()).isTrue();
        var second = queries.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(2),
                first.rows().getLast().id());
        assertThat(second.rows()).extracting(c -> c.id().value()).containsExactly(ids.get(2), ids.get(1));
        assertThat(second.rows().getLast().createdAt()).isEqualTo(T0.plusSeconds(20));
        var third = queries.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(2),
                second.rows().getLast().id());
        assertThat(third.rows()).extracting(c -> c.id().value()).containsExactly(ids.getFirst());
        assertThat(third.truncated()).isFalse();
        assertThat(queries.count(project.id(), CriterionQueryRepository.Filter.NONE, DateQuery.NONE))
                .isEqualTo(5L);
        assertThat(queries.count(project.id(),
                new CriterionQueryRepository.Filter(CriterionState.UNKNOWN, "ms:" + project.id().value() + ":r2"),
                DateQuery.NONE)).isEqualTo(2L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0153")
    @Test
    @DisplayName("a date range or a date order still joins the history: same dates, rows without history "
            + "follow the rule of the order, count equals the filtered list")
    void dateRangeAndDateOrderKeepTheirRowsAndTheCountAgrees() {
        List<String> ids = new ArrayList<>();
        Project project = seedFive(ids);
        CriterionQueryRepository queries = ctx.bean(CriterionQueryRepository.class);
        DateQuery range = new DateQuery(DateQuery.Column.CREATED, T0.plusSeconds(15), T0.plusSeconds(31), null,
                false);
        var ranged = queries.page(project.id(), CriterionQueryRepository.Filter.NONE, MaxRows.DEFAULT, range, null);
        assertThat(ranged.rows()).extracting(c -> c.id().value()).containsExactly(ids.get(4), ids.get(1));
        assertThat(ranged.rows()).extracting(CriterionQueryRepository.CriterionSummary::updatedAt)
                .containsExactly(T0.plusSeconds(35), T0.plusSeconds(20));
        assertThat(queries.count(project.id(), CriterionQueryRepository.Filter.NONE, range)).isEqualTo(2L);
        DateQuery newestFirst = new DateQuery(null, null, null, DateQuery.Column.CREATED, false);
        var ordered = queries.page(project.id(), CriterionQueryRepository.Filter.NONE, MaxRows.DEFAULT,
                newestFirst, null);
        // newest creation first; rows without a creation time come last, by id descending
        assertThat(ordered.rows()).extracting(c -> c.id().value()).containsExactly(ids.get(4), ids.get(1), ids.get(0),
                ids.get(3), ids.get(2));
        var updatedOldestFirst = queries.page(project.id(), CriterionQueryRepository.Filter.NONE, MaxRows.DEFAULT,
                new DateQuery(null, null, null, DateQuery.Column.UPDATED, true), null);
        assertThat(updatedOldestFirst.rows()).extracting(c -> c.id().value()).containsExactly(ids.get(1),
                ids.get(4), ids.get(3), ids.get(0), ids.get(2));
    }
}
