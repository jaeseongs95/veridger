// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryPage;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;

/**
 * MCR-H07: the history comes in ascending order of the row id whatever the filter, and the cursor of a page is the last row of
 * that page, so that the pages follow one another without a gap and without an overlap.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HistoryOrderTest {

    private static final String FROM = "2000-01-01T00:00:00Z";
    private static final String TO = "2100-01-01T00:00:00Z";

    private static HistoryQuery query(@Nullable String entity, @Nullable String entityId, @Nullable String project,
            @Nullable String op, @Nullable String author, @Nullable String atFrom, @Nullable String atTo,
            @Nullable Integer limit, @Nullable String cursor) {
        return new HistoryQuery(null, null, null, entity, entityId, project, op, author, atFrom, atTo, null, limit,
                cursor, null, null);
    }

    private static List<Long> ids(HistoryPage page) {
        return page.items().stream().map(HistoryView::id).toList();
    }

    /** Three issues, each created and then edited by two authors in turn, so that every filter has rows from several of them. */
    private static SaveResult populate(Scenario s) {
        SaveResult first = null;
        for (int n = 0; n < 3; n++) {
            SaveResult issue = s.newIssue("ordered " + n);
            s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", issue.id(), 1, Map.of("title", "a" + n)));
            s.bean(SaveService.class).save(Scenario.ISSUE_ONLY, s.edit("issue", issue.id(), 2, Map.of("title", "b" + n)));
            first = first == null ? issue : first;
        }
        return first;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8287")
    @Test
    @DisplayName("MCR-H07: with no filter, the project, the entity, the op, the author or the time range, the rows are strictly ascending by id")
    void everyFilterGivesAscendingIds(Scenario s) {
        SaveResult first = populate(s);
        HistoryService history = s.bean(HistoryService.class);
        String project = s.projectId();

        List<HistoryPage> pages = List.of(
                history.history(query(null, null, project, null, null, null, null, 1000, null)),
                history.history(query("issue", first.id(), null, null, null, null, null, 1000, null)),
                history.history(query(null, null, project, "EDIT", null, null, null, 1000, null)),
                history.history(query(null, null, project, null, Scenario.ISSUE_ONLY, null, null, 1000, null)),
                history.history(query(null, null, project, "EDIT", Scenario.AUTHOR, null, null, 1000, null)),
                history.history(query(null, null, project, null, null, FROM, TO, 1000, null)));

        for (HistoryPage page : pages) {
            assertThat(page.items()).as("the filter finds rows").isNotEmpty();
            assertThat(ids(page)).isSorted();
            assertThat(ids(page)).doesNotHaveDuplicates();
        }
        assertThat(ids(pages.getFirst())).hasSizeGreaterThanOrEqualTo(9);
        assertThat(ids(pages.get(1))).hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8288")
    @Test
    @DisplayName("MCR-H07: the cursor of a page is its last row: following it gives the rows after that row, in ascending order, so the pages joined are the whole list")
    void theCursorIsTheLastRowOfThePage(Scenario s) {
        populate(s);
        HistoryService history = s.bean(HistoryService.class);
        String project = s.projectId();
        List<Long> all = ids(history.history(query(null, null, project, null, null, null, null, 1000, null)));
        assertThat(all).hasSizeGreaterThanOrEqualTo(9);

        List<Long> joined = new ArrayList<>();
        String cursor = null;
        int pagesRead = 0;
        do {
            HistoryPage page = history.history(query(null, null, project, null, null, null, null, 4, cursor));
            List<Long> pageIds = ids(page);
            assertThat(pageIds).isSorted();
            if (!joined.isEmpty()) {
                assertThat(pageIds.getFirst()).as("the page starts after the last row of the page before")
                        .isGreaterThan(joined.getLast());
                assertThat(pageIds.getFirst()).as("and no row is skipped")
                        .isEqualTo(all.get(joined.size()));
            }
            joined.addAll(pageIds);
            cursor = page.nextCursor();
            assertThat(page.truncated()).isEqualTo(cursor != null);
            pagesRead++;
        } while (cursor != null);

        assertThat(joined).isEqualTo(all);
        assertThat(pagesRead).isEqualTo((all.size() + 3) / 4);
    }
}
