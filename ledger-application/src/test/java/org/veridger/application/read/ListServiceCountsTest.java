// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.SpecSummary;
import org.veridger.database.repository.TaskQueryRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** How the lists count the matching rows, and the edges of the cursors of the lists. */
@VeridgerKind("UNIT")
class ListServiceCountsTest {

    private static final Instant T1 = Instant.parse("2026-11-05T10:00:00Z");
    private static final ProjectId P1 = ProjectId.of("p1");

    private final SpecQueryRepository specs = mock(SpecQueryRepository.class);
    private final TaskQueryRepository tasks = mock(TaskQueryRepository.class);
    private final CriterionQueryRepository criteria = mock(CriterionQueryRepository.class);
    private final ListService service = new ListService(mock(IssueQueryRepository.class), specs, tasks, criteria,
            new Cursors(), mock(MilestoneRepository.class), mock(EntityLookupRepository.class));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1641")
    @Test
    @DisplayName("FUP-25: a spec list whose first page is the whole list counts its rows; a first page with more after it and "
            + "the page after it count the matching rows in the repository")
    void fup25_specsCountWhenMoreFollow() {
        SpecSummary row = new SpecSummary(SpecId.of("PRJ-S-0001"), null, "s", SpecStatus.PLANNED, "P1", "claude:a", 1L, T1,
                T1);
        when(specs.page(eq(P1), any(), any(), eq(DateQuery.NONE), isNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(row), false))
                .thenReturn(new KeysetPage<>(List.of(row), true));
        when(specs.page(eq(P1), any(), any(), eq(DateQuery.NONE), notNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(row), false));
        when(specs.count(eq(P1), any(), eq(DateQuery.NONE), isNull())).thenReturn(7L);

        assertThat(service.specs(new SpecsQuery("p1", null, null, null, null, null, 1, null), DateRange.NONE, true)
                .matchingCount()).isEqualTo(1L);
        verify(specs, never()).count(any(), any(), any(), any());
        Page<ListService.SpecItem> first = service.specs(new SpecsQuery("p1", null, null, null, null, null, 1, null),
                DateRange.NONE, true);
        assertThat(first.matchingCount()).isEqualTo(7L);
        assertThat(service.specs(new SpecsQuery("p1", null, null, null, null, null, 1, first.nextCursor()), DateRange.NONE,
                true).matchingCount()).isEqualTo(7L);
        verify(specs, times(2)).count(eq(P1), any(), eq(DateQuery.NONE), isNull());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1639")
    @Test
    @DisplayName("FUP-25: a task list counts the matching rows in the repository when more follow its first page and on the "
            + "page after it")
    void fup25_tasksCountWhenMoreFollow() {
        TaskQueryRepository.TaskSummary row = new TaskQueryRepository.TaskSummary(TaskId.of("PRJ-T-0001"), "t",
                TaskState.ACTIVE, "claude:a", 1L, T1, T1);
        when(tasks.page(eq(P1), any(), any(), eq(DateQuery.NONE), isNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(row), true));
        when(tasks.page(eq(P1), any(), any(), eq(DateQuery.NONE), notNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(row), false));
        when(tasks.count(eq(P1), any(), eq(DateQuery.NONE), isNull())).thenReturn(4L);

        Page<ListService.TaskItem> first = service.tasks(new TasksQuery("p1", null, null, null, 1, null), DateRange.NONE,
                true);
        assertThat(first.matchingCount()).isEqualTo(4L);
        assertThat(service.tasks(new TasksQuery("p1", null, null, null, 1, first.nextCursor()), DateRange.NONE, true)
                .matchingCount()).isEqualTo(4L);
        verify(tasks, times(2)).count(eq(P1), any(), eq(DateQuery.NONE), isNull());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1640")
    @Test
    @DisplayName("FUP-25: a criteria list counts its rows when its first page is the whole list, and the repository on the "
            + "page after a cursor")
    void fup25_criteriaCountOnThePageAfter() {
        CriterionQueryRepository.CriterionSummary row = new CriterionQueryRepository.CriterionSummary(
                CriterionId.of("PRJ-C-1"), "m1", "ver-1", "g1", "c1", "text", CriterionState.MET, 1L, T1, T1);
        when(criteria.page(eq(P1), any(), any(), eq(DateQuery.NONE), isNull()))
                .thenReturn(new KeysetPage<>(List.of(row), false))
                .thenReturn(new KeysetPage<>(List.of(row), true));
        when(criteria.page(eq(P1), any(), any(), eq(DateQuery.NONE), notNull()))
                .thenReturn(new KeysetPage<>(List.of(row), false));
        when(criteria.count(eq(P1), any(), eq(DateQuery.NONE))).thenReturn(9L);

        assertThat(service.criteria(new CriteriaQuery("p1", null, null, 1, null), DateRange.NONE, true).matchingCount())
                .isEqualTo(1L);
        verify(criteria, never()).count(any(), any(), any());
        String next = service.criteria(new CriteriaQuery("p1", null, null, 1, null), DateRange.NONE).nextCursor();
        assertThat(service.criteria(new CriteriaQuery("p1", null, null, 1, next), DateRange.NONE, true).matchingCount())
                .isEqualTo(9L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1638")
    @Test
    @DisplayName("FUP-25: a blank project is refused as required; the issue query without a task is the one with no task")
    void fup25_blankProjectAndShortIssueQuery() {
        assertThatThrownBy(() -> service.tasks(new TasksQuery(" ", null, null, null, 1, null)))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("project");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });
        assertThat(new IssuesQuery("p1", "OPEN", "P1", "BUG", null, null, "claude:a", null, "NEWEST_FIRST", 5, "c"))
                .isEqualTo(new IssuesQuery("p1", "OPEN", "P1", "BUG", null, null, "claude:a", null, null, "NEWEST_FIRST", 5,
                        "c"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1637")
    @Test
    @DisplayName("FUP-25: a blank cursor is the first page, a cursor without filter digest is one of other filters, and a "
            + "page that says more rows follow but holds none has no next cursor")
    void fup25_cursorEdges() {
        Cursors cursors = new Cursors();

        assertThat(cursors.decode("  ", PageCursor.Kind.TASKS, "f")).isEmpty();
        assertThatThrownBy(() -> cursors.decode("\t", PageCursor.Kind.TASKS, "f"))
                .as("a control character is not a cursor left out").isInstanceOfSatisfying(ValidationException.class,
                        invalid -> assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        String bare = new PageCursor(PageCursor.Kind.TASKS, null, "PRJ-T-0001").encode();
        assertThatThrownBy(() -> cursors.decode(bare, PageCursor.Kind.TASKS, "f"))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> assertThat(invalid.issues().getFirst()
                        .reason()).isEqualTo(ValidationReason.CURSOR_OTHER_FILTERS));
        Page<String> empty = cursors.page(new KeysetPage<String>(List.of(), true), PageCursor.Kind.TASKS, "f",
                value -> value, value -> value, value -> value);
        assertThat(empty.items()).isEmpty();
        assertThat(empty.nextCursor()).isNull();
    }
}
