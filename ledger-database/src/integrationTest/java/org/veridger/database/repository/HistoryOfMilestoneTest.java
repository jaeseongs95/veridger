// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.veridger.domain.value.FilterValues;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.HistoryQueryRepository.Filter;
import org.veridger.database.repository.HistoryQueryRepository.Position;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/** The history of one milestone: the rows that were stored with it, with and without the other conditions of a list. */
@VeridgerKind("INT")
@DatabaseTest
class HistoryOfMilestoneTest {

    private static final Instant T0 = LedgerTestContext.START;
    private static final DateQuery OLDEST_FIRST = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, true);
    private static final DateQuery NEWEST_FIRST = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, false);

    private LedgerTestContext ctx;
    private Project project;
    private String milestone;
    private String other;

    /** The rows of the milestone; every third one is a task row, the others are issue rows, and the ids and the times differ in order. */
    private final List<Position> expected = new ArrayList<>();

    @BeforeEach
    void twoMilestones(LedgerTestContext context) {
        ctx = context;
        project = new Seed(ctx).project();
        milestone = project.id().value() + "|1.0";
        other = project.id().value() + "|2.0";
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(project.id().value(), milestone, "1.0", null);
            ctx.bean(MilestoneRepository.class).insert(project.id().value(), other, "2.0", null);
            for (int i = 0; i < 9; i++) {
                Instant at = T0.minusSeconds(i / 2);
                HistoryEntity kind = i % 3 == 0 ? HistoryEntity.TASK : HistoryEntity.ISSUE;
                expected.add(new Position(row(kind, at, milestone), at));
                row(HistoryEntity.ISSUE, at, other);
                row(HistoryEntity.ISSUE, at, null);
            }
        });
    }

    private long row(HistoryEntity kind, Instant at, @Nullable String of) {
        long id = ctx.bean(IdAllocator.class).next(Counter.HISTORY);
        ctx.bean(HistoryRepository.class).insert(new HistoryEntry(id, at, Seed.ALICE, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, kind, "record-" + id, HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null,
                "the history of a milestone", null, null, null, new OperationKey("milestone-row-" + id), null, null, null,
                project.id().value()));
        if (of != null) {
            ctx.bean(HistoryMilestoneRepository.class).insert(List.of(new HistoryMilestoneRepository.Row(id, of,
                    project.id().value(), "at the time", at)));
        }
        return id;
    }

    private Filter filter(@Nullable HistoryEntity kind, @Nullable Instant from, @Nullable Instant to) {
        return new Filter(List.of(), null, null, FilterValues.one(kind), null, project.id(), List.of(), List.of(), from, to,
                Set.of(project.id()));
    }

    /** Every row of the list, read in pages of two. */
    private List<Position> read(Filter filter, DateQuery dates) {
        HistoryQueryRepository history = ctx.bean(HistoryQueryRepository.class);
        KeysetPage<Position> page = history.positions(filter, new MaxRows(2), dates, null, milestone);
        List<Position> read = new ArrayList<>(page.rows());
        while (page.truncated()) {
            page = history.positions(filter, new MaxRows(2), dates, page.rows().getLast(), milestone);
            read.addAll(page.rows());
        }
        assertThat(history.count(filter, dates, milestone)).isEqualTo(read.size());
        return read;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9942")
    @Test
    @DisplayName("the list and the count of a milestone hold its rows and no row of another milestone or of none, page by page in every order")
    void theRowsOfTheMilestone() {
        Comparator<Position> byTime = Comparator.comparing((Position p) -> Objects.requireNonNull(p.at()))
                .thenComparingLong(Position::id);
        Filter all = filter(null, null, null);

        assertThat(read(all, OLDEST_FIRST)).isEqualTo(expected.stream().sorted(byTime).toList());
        assertThat(read(all, NEWEST_FIRST)).isEqualTo(expected.stream().sorted(byTime.reversed()).toList());
        assertThat(read(all, DateQuery.NONE)).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9943")
    @Test
    @DisplayName("a period and a kind narrow the rows of the milestone, both ends of the period included")
    void theOtherConditionsNarrow() {
        Instant from = T0.minusSeconds(3);
        Instant to = T0.minusSeconds(1);
        List<Position> inPeriod = expected.stream().filter(p -> !Objects.requireNonNull(p.at()).isBefore(from)
                && !p.at().isAfter(to)).toList();

        assertThat(inPeriod).hasSize(6);
        assertThat(read(filter(null, from, to), DateQuery.NONE)).isEqualTo(inPeriod);
        assertThat(read(filter(HistoryEntity.TASK, from, to), DateQuery.NONE))
                .isEqualTo(inPeriod.stream().filter(p -> expected.indexOf(p) % 3 == 0).toList()).hasSize(2);
    }
}
