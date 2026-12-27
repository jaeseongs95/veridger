// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryPage;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.time.UtcTime;

/**
 * A list of the history and its count always have a period. Without a start it is the last seven days up to the end; only the
 * rows asked for by their ids or by one record come from all of the history.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HistoryPeriodTest {

    /** Issues whose rows were written the given numbers of days ago, and the rows, in that order. */
    private record Rows(List<String> issues, List<Long> ids) {
    }

    private static Rows rowsOfDaysAgo(Scenario s, double... days) {
        Rows rows = new Rows(new ArrayList<>(), new ArrayList<>());
        for (double ago : days) {
            String issue = s.newIssue("days " + ago).id();
            long id = s.ctx().jdbc().sql("SELECT MAX(id) FROM history WHERE entity_id = :issue").param("issue", issue)
                    .query(Long.class).single();
            s.ctx().jdbc().sql("UPDATE history SET occurred_at = :at WHERE id = :id").param("id", id)
                    .param("at", UtcTime.toDb(now(s).minus(hours(ago)))).update();
            rows.issues().add(issue);
            rows.ids().add(id);
        }
        return rows;
    }

    private static Duration hours(double days) {
        return Duration.ofHours(Math.round(days * 24));
    }

    private static Instant now(Scenario s) {
        return s.ctx().clock().instant();
    }

    private static HistoryPage read(Scenario s, @Nullable List<Long> ids, @Nullable Long idFrom, @Nullable String entityId,
            @Nullable String atFrom, @Nullable String atTo, int limit, @Nullable String cursor) {
        return s.bean(HistoryService.class).history(new HistoryQuery(ids, idFrom, null, null, entityId, s.projectId(), null, null,
                atFrom, atTo, null, limit, cursor, null, null), DateRange.NONE, true, null);
    }

    private static HistoryPage readNewestFirst(Scenario s, int limit, @Nullable String cursor) {
        return s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null, s.projectId(), null, null,
                null, null, null, limit, cursor,
                null, null), new DateRange(null, null, null, DateRange.Column.OCCURRED, false), true, null);
    }

    private static List<Long> ids(HistoryPage page) {
        return page.items().stream().map(HistoryView::id).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9871")
    @Test
    @DisplayName("without a start the list and the count hold the last seven days, also with a range of ids, and the page names the start; a given start is taken as it is")
    void aListWithoutAStartHasTheLastSevenDays(Scenario s) {
        List<Long> rows = rowsOfDaysAgo(s, 30, 7.5, 6.5, 1).ids();
        Instant start = now(s).minus(HistoryService.DEFAULT_PERIOD);

        HistoryPage recent = read(s, null, null, null, null, null, 100, null);
        assertThat(ids(recent)).containsExactly(rows.get(2), rows.get(3));
        assertThat(recent.matchingCount()).isEqualTo(2L);
        assertThat(recent.period()).isEqualTo(new HistoryService.Period(start, null, true));
        assertThat(ids(read(s, null, rows.getFirst(), null, null, null, 100, null))).as("a range of ids has the period too")
                .containsExactly(rows.get(2), rows.get(3));

        Instant end = now(s).minus(hours(2));
        HistoryPage untilThen = read(s, null, null, null, null, end.toString(), 100, null);
        assertThat(ids(untilThen)).as("the seven days up to the end").containsExactly(rows.get(1), rows.get(2));
        assertThat(untilThen.period()).isEqualTo(new HistoryService.Period(end.minus(HistoryService.DEFAULT_PERIOD), end, true));

        Instant from = now(s).minus(hours(40));
        HistoryPage all = read(s, null, null, null, from.toString(), null, 100, null);
        assertThat(ids(all)).containsExactlyElementsOf(rows);
        assertThat(all.period()).isEqualTo(new HistoryService.Period(from, null, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9872")
    @Test
    @DisplayName("the rows of one record and the rows of a list of ids come without a period")
    void aRecordAndAListOfIdsHaveNoPeriod(Scenario s) {
        Rows rows = rowsOfDaysAgo(s, 400, 1);

        HistoryPage ofRecord = read(s, null, null, rows.issues().getFirst(), null, null, 100, null);
        assertThat(ids(ofRecord)).containsExactly(rows.ids().getFirst());
        assertThat(ofRecord.period()).isEqualTo(new HistoryService.Period(null, null, false));
        assertThat(ids(read(s, rows.ids(), null, null, null, null, 100, null))).containsExactlyElementsOf(rows.ids());
        assertThat(ids(read(s, List.of(), null, null, null, null, 100, null))).as("an empty list of ids names no row")
                .containsExactly(rows.ids().getLast());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9873")
    @Test
    @DisplayName("a row that leaves the last seven days while the pages are read is still shown, from the oldest row and from the newest, and the count stays")
    void noRowIsLostBetweenThePages(Scenario s) {
        List<Long> rows = rowsOfDaysAgo(s, 6.9, 6.8, 6.7, 1).ids();

        HistoryPage oldest = read(s, null, null, null, null, null, 1, null);
        HistoryPage newest = readNewestFirst(s, 1, null);
        s.ctx().clock().advance(Duration.ofHours(12));
        HistoryPage afterOldest = read(s, null, null, null, null, null, 100, oldest.nextCursor());
        HistoryPage afterNewest = readNewestFirst(s, 100, newest.nextCursor());

        assertThat(ids(read(s, null, null, null, null, null, 100, null))).as("a new list has lost the three rows")
                .containsExactly(rows.getLast());
        assertThat(ids(oldest)).containsExactly(rows.getFirst());
        assertThat(ids(afterOldest)).containsExactlyElementsOf(rows.subList(1, 4));
        assertThat(ids(newest)).containsExactly(rows.getLast());
        assertThat(ids(afterNewest)).containsExactlyElementsOf(rows.subList(0, 3).reversed());
        assertThat(List.of(afterOldest, afterNewest)).allSatisfy(page -> {
            assertThat(page.matchingCount()).isEqualTo(4L);
            assertThat(page.period()).isEqualTo(oldest.period());
        });
    }
}
