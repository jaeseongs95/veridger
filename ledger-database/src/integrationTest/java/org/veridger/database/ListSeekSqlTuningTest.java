// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.IssueSummary;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.SpecSummary;
import org.veridger.database.repository.TaskQueryRepository;
import org.veridger.database.time.UtcTime;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.MaxRows;

/**
 * a deep page starts at the position after the last row of the previous page. Walking a list page by page
 * has to give every row once, in the order of the list read in one piece, whichever date and direction orders it
 * and whatever equal times the rows have.
 */
@VeridgerKind("INT")
@DatabaseTest
class ListSeekSqlTuningTest {

    private static final Instant T0 = LedgerTestContext.START;
    /** Rows 1..7: equal creation times in groups; the update times run against the creation times. */
    private static final long[] CREATED = {0, 0, 1, 1, 1, 5, 5};
    private static final long[] UPDATED = {9, 7, 7, 3, 3, 3, 0};

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    private void times(String table, String id, int index) {
        ctx.tx(() -> ctx.bean(JdbcClient.class).sql("UPDATE " + table + " SET created_at = :c, updated_at = :u "
                + "WHERE id = :id").param("c", UtcTime.toDb(T0.plusSeconds(CREATED[index])))
                .param("u", UtcTime.toDb(T0.plusSeconds(UPDATED[index]))).param("id", id).update());
    }

    private record Row(String id, Instant created, Instant updated) {
    }

    private static Instant sortKey(DateQuery dates, Row row) {
        return Objects.requireNonNull(dates.sortKey(row.created(), row.updated()), "sort key");
    }

    /** Walks the list with a page size of 2 and compares with the one-piece list ordered the same way. */
    private void walk(DateQuery dates, List<Row> all, BiFunction<MaxRows, @Nullable Row, KeysetPage<Row>> page) {
        Comparator<Row> key = Comparator.comparing((Row r) -> sortKey(dates, r)).thenComparing(Row::id);
        List<String> expected = all.stream().sorted(dates.ascending() ? key : key.reversed()).map(Row::id).toList();
        List<String> seen = new ArrayList<>();
        Row last = null;
        KeysetPage<Row> current;
        do {
            current = page.apply(new MaxRows(2), last);
            current.rows().forEach(r -> seen.add(r.id()));
            last = current.rows().isEmpty() ? null : current.rows().getLast();
        } while (current.truncated());
        assertThat(seen).containsExactlyElementsOf(expected);
        assertThat(page.apply(MaxRows.DEFAULT, null).rows()).extracting(Row::id).containsExactlyElementsOf(expected);
    }

    private static List<DateQuery> orders() {
        List<DateQuery> orders = new ArrayList<>();
        for (DateQuery.Column column : List.of(DateQuery.Column.CREATED, DateQuery.Column.UPDATED)) {
            orders.add(new DateQuery(null, null, null, column, false));
            orders.add(new DateQuery(null, null, null, column, true));
        }
        return orders;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0119")
    @Test
    @DisplayName("an issue list walked page by page in each of the four date orders gives every row once, "
            + "in the order of the one-piece list, through equal times")
    void issueListWalksEveryDateOrderThroughEqualTimes() {
        Project project = seed.project();
        List<Row> all = new ArrayList<>();
        for (int i = 0; i < CREATED.length; i++) {
            var issue = seed.issue(project, i + 1, "issue " + i, T0);
            times("issue", issue.id().value(), i);
            all.add(new Row(issue.id().value(), T0.plusSeconds(CREATED[i]), T0.plusSeconds(UPDATED[i])));
        }
        IssueQueryRepository queries = ctx.bean(IssueQueryRepository.class);
        for (DateQuery dates : orders()) {
            Function<IssueSummary, Row> row = s -> new Row(s.id().value(), s.createdAt(), s.updatedAt());
            walk(dates, all, (max, after) -> {
                var found = queries.page(project.id(), IssueQueryRepository.Filter.NONE, max,
                        IssueQueryRepository.Order.NEWEST_FIRST, dates, after == null ? null
                                : new IssueQueryRepository.Position(sortKey(dates, after),
                                        org.veridger.domain.value.IssueId.of(after.id())), null);
                return new KeysetPage<>(found.rows().stream().map(row).toList(), found.truncated());
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0118")
    @Test
    @DisplayName("spec and task lists walked page by page in each date order give every row once, in the "
            + "order of the one-piece list")
    void specAndTaskListsWalkEveryDateOrder() {
        Project project = seed.project();
        List<Row> specs = new ArrayList<>();
        List<Row> tasks = new ArrayList<>();
        for (int i = 0; i < CREATED.length; i++) {
            var spec = seed.spec(project, i + 1, "spec " + i, T0);
            var task = seed.task(project, i + 1, "task " + i);
            times("spec", spec.id().value(), i);
            times("task", task.id().value(), i);
            specs.add(new Row(spec.id().value(), T0.plusSeconds(CREATED[i]), T0.plusSeconds(UPDATED[i])));
            tasks.add(new Row(task.id().value(), T0.plusSeconds(CREATED[i]), T0.plusSeconds(UPDATED[i])));
        }
        SpecQueryRepository specQueries = ctx.bean(SpecQueryRepository.class);
        TaskQueryRepository taskQueries = ctx.bean(TaskQueryRepository.class);
        for (DateQuery dates : orders()) {
            walk(dates, specs, (max, after) -> {
                var found = specQueries.page(project.id(), SpecQueryRepository.Filter.NONE, max, dates,
                        after == null ? null : new SpecQueryRepository.Position(
                                sortKey(dates, after),
                                org.veridger.domain.value.SpecId.of(after.id())), null);
                return new KeysetPage<>(found.rows().stream()
                        .map((SpecSummary s) -> new Row(s.id().value(), s.createdAt(), s.updatedAt())).toList(),
                        found.truncated());
            });
            walk(dates, tasks, (max, after) -> {
                var found = taskQueries.page(project.id(), TaskQueryRepository.Filter.NONE, max, dates,
                        after == null ? null : new TaskQueryRepository.Position(
                                sortKey(dates, after),
                                org.veridger.domain.value.TaskId.of(after.id())), null);
                return new KeysetPage<>(found.rows().stream()
                        .map(t -> new Row(t.id().value(), t.createdAt(), t.updatedAt())).toList(),
                        found.truncated());
            });
        }
    }
}
