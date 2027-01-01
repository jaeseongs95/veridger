// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.value.JsonDocument;

/** The read types the callers pass and read instead of the types of the repositories, and how the services turn them. */
@VeridgerKind("UNIT")
class RepositoryBoundaryReadTest {

    private static final Instant FROM = Instant.parse("2026-11-07T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-11-08T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6026")
    @ParameterizedTest
    @EnumSource(DateRange.Column.class)
    @DisplayName("FUP-22: a date range reaches the repository as the query of the same column, bounds and order")
    void fup22_dateRangeIsTheSameQuery(DateRange.Column column) {
        DateQuery.Column same = DateQuery.Column.valueOf(column.name());

        assertThat(new DateRange(column, FROM, UNTIL, column, true).query())
                .isEqualTo(new DateQuery(same, FROM, UNTIL, same, true));
        assertThat(new DateRange(column, null, UNTIL, null, false).query())
                .isEqualTo(new DateQuery(same, null, UNTIL, null, false));
        assertThat(new DateRange(null, null, null, column, false).query())
                .isEqualTo(new DateQuery(null, null, null, same, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6027")
    @Test
    @DisplayName("FUP-22: every column of the repository has a column of the range, and no range is the empty query, so the "
            + "cursors of the lists keep their filter digest")
    void fup22_noRangeIsTheEmptyQuery() {
        assertThat(Arrays.stream(DateRange.Column.values()).map(Enum::name))
                .containsExactlyElementsOf(Arrays.stream(DateQuery.Column.values()).map(Enum::name).toList());
        assertThat(DateRange.NONE.query()).isEqualTo(DateQuery.NONE);
        assertThat(DateRange.NONE.query().cursorCriteria("key")).isEqualTo("key");
        DateRange sorted = new DateRange(null, null, null, DateRange.Column.CREATED, false);
        assertThat(String.valueOf(sorted.query().cursorCriteria("key")))
                .isEqualTo(String.valueOf(new DateQuery(null, null, null, DateQuery.Column.CREATED, false)
                        .cursorCriteria("key")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6028")
    @Test
    @DisplayName("FUP-23: the projects and milestones of a page of history rows come back as the application record, entry for "
            + "entry")
    void fup23_pageMetaIsTheApplicationRecord() {
        HistoryQueryRepository queries = mock(HistoryQueryRepository.class);
        HistoryService history = TestBeans.assemble(HistoryService.class, List.of(queries, mock(HistoryRepository.class),
                mock(MilestoneRepository.class), mock(HistoryRedaction.class), Clock.fixed(FROM, ZoneOffset.UTC)));
        when(queries.pageMeta(List.of(7L, 9L))).thenReturn(new HistoryQueryRepository.PageMeta(Map.of(7L, "p1", 9L, "p2"),
                Map.of(7L, List.of("1.0.0", "1.1.0"))));
        List<HistoryView> page = List.of(view(7L), view(9L));

        HistoryService.PageMeta meta = history.pageMeta(page);

        assertThat(meta).isEqualTo(new HistoryService.PageMeta(Map.of(7L, "p1", 9L, "p2"),
                Map.of(7L, List.of("1.0.0", "1.1.0"))));
    }

    private static HistoryView view(long id) {
        return new HistoryView(id, FROM, "claude:a", "claude", "ledger_author", "UNVERIFIED", "issue", "PRJ-I-0001",
                "CREATE", null, null, JsonDocument.EMPTY_OBJECT, null, "reason", null, null,
                "00000000-0000-0000-0000-000000000000", null, null, null);
    }
}
