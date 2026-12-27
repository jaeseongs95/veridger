// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.AttentionService.BoundedCount;
import org.veridger.application.read.AttentionService.HydratedItem;
import org.veridger.application.read.CatalogService.CodesQuery;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.read.ListService.CriterionItem;
import org.veridger.application.read.ListService.CriterionLinkCounts;
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.MilestoneRollup;
import org.veridger.application.read.ListService.SpecItem;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TaskItem;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.SearchService.Hit;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.read.StatsService.DayCount;
import org.veridger.application.read.StatsService.Stats;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.database.repository.AttentionQueryRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.EntityLookupRepository.AttentionDetailRow;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.IssueSummary;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.KeywordMatch;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SearchQueryRepository;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.SpecSummary;
import org.veridger.database.repository.StatsQueryRepository;
import org.veridger.database.repository.TaskQueryRepository;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Branch and boundary unit tests for {@link ListService}, {@link SearchService}, {@link StatsService},
 * and {@link AttentionService}.
 */
@VeridgerKind("UNIT")
class ReadServicesBranchTest {

    private static final Instant T1 = Instant.parse("2026-11-05T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-05T11:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1295")
    @Test
    @DisplayName("AWM-01: a damaged or foreign cursor is refused by the criteria list as by its sibling lists, also when the milestone named does not exist; an unknown milestone with no cursor is NOT_FOUND")
    void criteriaCheckTheCursorBeforeAnUnknownMilestone() {
        CriterionQueryRepository criterionRepo = mock(CriterionQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = new Cursors();
        ListService service = new ListService(mock(IssueQueryRepository.class), mock(SpecQueryRepository.class),
                mock(TaskQueryRepository.class), criterionRepo, cursors, milestoneRepo,
                mock(EntityLookupRepository.class));
        when(milestoneRepo.find("p1", "9.9.9")).thenReturn(Optional.empty());
        String foreign = cursors.encode(PageCursor.Kind.SPECS, List.of("p1"), T1.toString(), "PRJ-S-0001");

        for (String bad : List.of("not-a-cursor", foreign)) {
            ValidationReason sibling = refusalOf(() -> service.issues(new IssuesQuery("p1", null, null, null, null, null,
                    null, null, null, null, null, bad, "9.9.9"), DateRange.NONE, true));
            ValidationReason criteria = refusalOf(() -> service.criteria(
                    new CriteriaQuery("p1", null, "9.9.9", null, bad, false), DateRange.NONE, true));
            assertThat(criteria).as("criteria refusal of cursor " + bad).isEqualTo(sibling).isNotNull();
        }
        // with no cursor, the unknown milestone itself is the refusal
        assertThatThrownBy(() -> service.criteria(new CriteriaQuery("p1", null, "9.9.9", null, null, false),
                DateRange.NONE, true)).isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.args()).containsExactly("milestone", "9.9.9"));
        verify(criterionRepo, never()).page(any(), any(), any(), any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1292")
    @Test
    @DisplayName("AWM-02: the roll-ups of a milestone named explicitly are not narrowed by the archive, as its criteria are not; without a name the archive side is kept")
    void rollupsOfANamedMilestoneIgnoreTheArchiveSide() {
        CriterionQueryRepository criterionRepo = mock(CriterionQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        ListService service = new ListService(mock(IssueQueryRepository.class), mock(SpecQueryRepository.class),
                mock(TaskQueryRepository.class), criterionRepo, new Cursors(), milestoneRepo,
                mock(EntityLookupRepository.class));
        when(milestoneRepo.find("p1", "old")).thenReturn(
                Optional.of(new MilestoneRepository.Stored("ms-old", "old", null, MilestoneStatus.ARCHIVED, 1L, 0L)));

        service.milestoneRollups("p1", false, "old");
        service.milestoneRollups("p1", true, "old");
        service.milestoneRollups("p1", false, null);
        service.milestoneRollups("p1", true, null);

        verify(criterionRepo).milestoneRollups(eq(ProjectId.of("p1")), isNull(), eq("ms-old"));
        verify(criterionRepo).milestoneRollups(ProjectId.of("p1"), Boolean.TRUE, "ms-old");
        verify(criterionRepo).milestoneRollups(ProjectId.of("p1"), Boolean.FALSE, null);
        verify(criterionRepo).milestoneRollups(ProjectId.of("p1"), Boolean.TRUE, null);
    }

    private static @Nullable ValidationReason refusalOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (ValidationException e) {
            return e.issues().getFirst().reason();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1293")
    @Test
    @DisplayName("ListService covers version filters, countMatches, rollups, link counts, attention mismatches, and damaged cursors")
    void listServiceBranches() {
        IssueQueryRepository issueRepo = mock(IssueQueryRepository.class);
        SpecQueryRepository specRepo = mock(SpecQueryRepository.class);
        TaskQueryRepository taskRepo = mock(TaskQueryRepository.class);
        CriterionQueryRepository criterionRepo = mock(CriterionQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = new Cursors();
        ListService service = new ListService(issueRepo, specRepo, taskRepo, criterionRepo, cursors, milestoneRepo,
                mock(EntityLookupRepository.class));

        // Value helpers: MilestoneRollup.metPercent and CriterionLinkCounts
        assertThat(new MilestoneRollup("m0", 0L, 0L, 0L, 0L, 0L, 0L, 0L).metPercent()).isZero();
        assertThat(new MilestoneRollup("m1", 3L, 2L, 0L, 1L, 0L, 0L, 0L).metPercent()).isEqualTo(67);
        assertThat(CriterionLinkCounts.ZERO.total()).isZero();
        assertThat(new CriterionLinkCounts(2L, 3L, 5L).total()).isEqualTo(10L);

        // Blank project rejected
        assertThatThrownBy(() -> service.issues(new IssuesQuery("  ", null, null, null, null, null, null, null)))
                .satisfies(refusal("project", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.issues(new IssuesQuery("\t", null, null, null, null, null, null, null)))
                .satisfies(refusal("project", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));

        // Attention kind belonging to a different entity is rejected for issues, specs, and tasks
        assertThatThrownBy(() -> service.issues(new IssuesQuery("p1", null, null, null, null, "TASK_UNKNOWN", null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> service.specs(new SpecsQuery("p1", null, null, null, null, "OPEN_NO_OWNER", null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> service.tasks(new TasksQuery("p1", null, null, "OPEN_NO_OWNER", null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        // A milestone the project does not have is NOT_FOUND in every list and in the roll-ups
        when(milestoneRepo.find("p1", "9.9.9")).thenReturn(Optional.empty());
        List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> unknown = List.of(
                () -> service.issues(new IssuesQuery("p1", null, null, null, null, null, null, null, null, null,
                        null, null, "9.9.9"), DateRange.NONE, true),
                () -> service.specs(new SpecsQuery("p1", null, null, null, null, null, null, null, "9.9.9"),
                        DateRange.NONE, true),
                () -> service.tasks(new TasksQuery("p1", null, null, null, null, null, "9.9.9"), DateRange.NONE, true),
                () -> service.criteria(new CriteriaQuery("p1", null, "9.9.9", null, null, false), DateRange.NONE, true),
                () -> service.milestoneRollups("p1", false, "9.9.9"));
        for (var call : unknown) {
            assertThatThrownBy(call).isInstanceOfSatisfying(LookupException.class,
                    e -> assertThat(e.args()).containsExactly("milestone", "9.9.9"));
        }

        // Resolved milestone with countMatches = true and full filter fields
        when(milestoneRepo.find("p1", "1.0.0"))
                .thenReturn(Optional.of(new MilestoneRepository.Stored("ver-1", "1.0.0", "First", MilestoneStatus.ACTIVE, 1L, 0L)));
        IssueSummary mergedIssue = new IssueSummary(IssueId.of("PRJ-I-0001"), "merged", CodeValue.of("ARC"),
                CodeValue.of("P1"), IssueStatus.MERGED, IssueId.of("PRJ-I-0002"), "claude:a", 2L, T1, T2);
        when(issueRepo.page(eq(ProjectId.of("p1")), any(), any(), eq(IssueQueryRepository.Order.OLDEST_FIRST),
                eq(DateQuery.NONE), isNull(), eq("ver-1")))
                .thenReturn(new KeysetPage<>(List.of(mergedIssue), false));
        when(milestoneRepo.namesForItems("p1", HistoryEntity.ISSUE, List.of("PRJ-I-0001")))
                .thenReturn(Map.of("PRJ-I-0001", List.of("1.0.0")));
        when(issueRepo.count(eq(ProjectId.of("p1")), any(), eq(DateQuery.NONE), eq("ver-1"))).thenReturn(1L);

        Page<IssueItem> issuePage = service.issues(new IssuesQuery("p1", "MERGED", "P1", "ARC",
                "2026-11-05T00:00:00Z", "2026-11-05T23:59:59Z", "claude:a", null, "PRJ-T-0001", "OLDEST_FIRST",
                10, null, "1.0.0"), DateRange.NONE, true);
        assertThat(issuePage.matchingCount()).isEqualTo(1L);
        assertThat(issuePage.items()).singleElement().satisfies(item -> {
            assertThat(item.mergedInto()).isEqualTo("PRJ-I-0002");
            assertThat(item.milestones()).containsExactly("1.0.0");
        });
        assertThat(service.issues(new IssuesQuery("p1", "MERGED", "P1", "ARC",
                "2026-11-05T00:00:00Z", "2026-11-05T23:59:59Z", "claude:a", null, "PRJ-T-0001", "OLDEST_FIRST",
                10, null, "1.0.0"), DateRange.NONE).matchingCount()).isNull();

        // Specs with versionId and countMatches = true (parentId present vs null)
        SpecSummary specWithParent = new SpecSummary(SpecId.of("PRJ-S-0002"), SpecId.of("PRJ-S-0001"), "child",
                SpecStatus.PLANNED, "P1", "claude:a", 1L, T1, T2);
        when(specRepo.page(eq(ProjectId.of("p1")), any(), any(), eq(DateQuery.NONE), isNull(), eq("ver-1")))
                .thenReturn(new KeysetPage<>(List.of(specWithParent), false));
        when(specRepo.count(eq(ProjectId.of("p1")), any(), eq(DateQuery.NONE), eq("ver-1"))).thenReturn(1L);
        Page<SpecItem> specPage = service.specs(
                new SpecsQuery("p1", "PLANNED", "PRJ-S-0001", "P1", "claude:a", null, 10, null, "1.0.0"),
                DateRange.NONE, true);
        assertThat(specPage.matchingCount()).isEqualTo(1L);
        assertThat(specPage.items().getFirst().parentId()).isEqualTo("PRJ-S-0001");
        assertThat(service.specs(
                new SpecsQuery("p1", "PLANNED", "PRJ-S-0001", "P1", "claude:a", null, 10, null, "1.0.0"),
                DateRange.NONE).matchingCount()).isNull();

        // Tasks with versionId and countMatches = true
        TaskQueryRepository.TaskSummary taskRow = new TaskQueryRepository.TaskSummary(TaskId.of("PRJ-T-0001"), "t1",
                TaskState.ACTIVE, "claude:a", 1L, T1, T2);
        when(taskRepo.page(eq(ProjectId.of("p1")), any(), any(), eq(DateQuery.NONE), isNull(), eq("ver-1")))
                .thenReturn(new KeysetPage<>(List.of(taskRow), false));
        when(taskRepo.count(eq(ProjectId.of("p1")), any(), eq(DateQuery.NONE), eq("ver-1"))).thenReturn(1L);
        Page<TaskItem> taskPage = service.tasks(new TasksQuery("p1", "ACTIVE", "claude:a", null, 10, null, "1.0.0"),
                DateRange.NONE, true);
        assertThat(taskPage.matchingCount()).isEqualTo(1L);
        assertThat(service.tasks(new TasksQuery("p1", "ACTIVE", "claude:a", null, 10, null, "1.0.0"),
                DateRange.NONE).matchingCount()).isNull();
        // Non-truncated page 1 short-circuits count() on issues, specs, and tasks
        verify(issueRepo, never()).count(any(), any(), any(), any());
        verify(specRepo, never()).count(any(), any(), any(), any());
        verify(taskRepo, never()).count(any(), any(), any(), any());

        // Truncated page 1 and page 2 still invoke count()
        when(issueRepo.page(eq(ProjectId.of("p1")), any(), any(), eq(IssueQueryRepository.Order.OLDEST_FIRST),
                eq(DateQuery.NONE), any(), eq("ver-1")))
                .thenReturn(new KeysetPage<>(List.of(mergedIssue), true))
                .thenReturn(new KeysetPage<>(List.of(mergedIssue), false));
        Page<IssueItem> truncatedIssues = service.issues(new IssuesQuery("p1", "MERGED", "P1", "ARC",
                "2026-11-05T00:00:00Z", "2026-11-05T23:59:59Z", "claude:a", null, "PRJ-T-0001", "OLDEST_FIRST",
                10, null, "1.0.0"), DateRange.NONE, true);
        assertThat(truncatedIssues.matchingCount()).isEqualTo(1L);
        Page<IssueItem> page2Issues = service.issues(new IssuesQuery("p1", "MERGED", "P1", "ARC",
                "2026-11-05T00:00:00Z", "2026-11-05T23:59:59Z", "claude:a", null, "PRJ-T-0001", "OLDEST_FIRST",
                10, truncatedIssues.nextCursor(), "1.0.0"), DateRange.NONE, true);
        assertThat(page2Issues.matchingCount()).isEqualTo(1L);
        verify(issueRepo, org.mockito.Mockito.times(2)).count(eq(ProjectId.of("p1")), any(), eq(DateQuery.NONE),
                eq("ver-1"));

        // Criteria with DateQuery sort (both non-null createdAt and null createdAt) and cursor positioning
        DateQuery sortedByCreated = new DateQuery(null, null, null, DateQuery.Column.CREATED, false);
        DateRange createdOrder = new DateRange(null, null, null, DateRange.Column.CREATED, false);
        CriterionQueryRepository.CriterionSummary critDated = new CriterionQueryRepository.CriterionSummary(
                CriterionId.of("PRJ-C-1"), "m1", "ver-1", "g1", "c1", "text", CriterionState.MET, 1L, T1, T2);
        CriterionQueryRepository.CriterionSummary critNullDate = new CriterionQueryRepository.CriterionSummary(
                CriterionId.of("PRJ-C-2"), "m1", "ver-1", "g1", "c2", "text 2", CriterionState.UNKNOWN, 1L, null, null);
        when(criterionRepo.page(eq(ProjectId.of("p1")), any(), any(), eq(sortedByCreated), any()))
                .thenReturn(new KeysetPage<>(List.of(critDated), true))
                .thenReturn(new KeysetPage<>(List.of(critNullDate), true));
        when(criterionRepo.count(eq(ProjectId.of("p1")), any(), eq(sortedByCreated))).thenReturn(2L);
        Page<CriterionItem> critPage1 = service.criteria(
                new CriteriaQuery("p1", null, "1.0.0", 1, null, false), createdOrder, true);
        assertThat(critPage1.matchingCount()).isEqualTo(2L);
        assertThat(critPage1.nextCursor()).isNotNull();
        Page<CriterionItem> critPage2 = service.criteria(
                new CriteriaQuery("p1", null, "1.0.0", 1, critPage1.nextCursor(), false), createdOrder);
        assertThat(critPage2.items().getFirst().criterionText()).isEqualTo("text 2");
        assertThat(critPage2.nextCursor()).isNotNull();

        // Damaged cursors across issues, specs, tasks, and criteria
        Object issueKey = List.of("p1", new IssueQueryRepository.Filter(null, null, null, null, null, null, null, null).toString(),
                IssueQueryRepository.Order.NEWEST_FIRST.name());
        String nullSortIssueCursor = cursors.encode(PageCursor.Kind.ISSUES, issueKey, null, "PRJ-I-0001");
        String badTimeIssueCursor = cursors.encode(PageCursor.Kind.ISSUES, issueKey, "not-a-time", "PRJ-I-0001");
        for (String bad : List.of(nullSortIssueCursor, badTimeIssueCursor)) {
            assertThatThrownBy(() -> service.issues(new IssuesQuery("p1", null, null, null, null, null, null, bad)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }

        Object specKey = List.of("p1", new SpecQueryRepository.Filter(null, null, null, null, null).toString());
        String nullSortSpecCursor = cursors.encode(PageCursor.Kind.SPECS, specKey, null, "PRJ-S-0001");
        String badTimeSpecCursor = cursors.encode(PageCursor.Kind.SPECS, specKey, "not-a-time", "PRJ-S-0001");
        for (String bad : List.of(nullSortSpecCursor, badTimeSpecCursor)) {
            assertThatThrownBy(() -> service.specs(new SpecsQuery("p1", null, null, null, null, null, null, bad)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }

        Object taskKey = List.of("p1", new TaskQueryRepository.Filter(null, null, null).toString());
        String nullSortTaskCursor = cursors.encode(PageCursor.Kind.TASKS, taskKey, null, "PRJ-T-0001");
        String badTimeTaskCursor = cursors.encode(PageCursor.Kind.TASKS, taskKey, "not-a-time", "PRJ-T-0001");
        for (String bad : List.of(nullSortTaskCursor, badTimeTaskCursor)) {
            assertThatThrownBy(() -> service.tasks(new TasksQuery("p1", null, null, null, null, bad)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }

        Object critNoneKey = List.of("p1", new CriterionQueryRepository.Filter(null, null, false).toString());
        String unexpectedSortCritCursor = cursors.encode(PageCursor.Kind.CRITERIA, critNoneKey, T1.toString(), "PRJ-C-1");
        assertThatThrownBy(() -> service.criteria(new CriteriaQuery("p1", null, null, null, unexpectedSortCritCursor)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        Object critSortedKey = sortedByCreated.cursorCriteria(critNoneKey);
        String badTimeCritCursor = cursors.encode(PageCursor.Kind.CRITERIA, critSortedKey, "bad-time", "PRJ-C-1");
        assertThatThrownBy(() -> service.criteria(
                new CriteriaQuery("p1", null, null, null, badTimeCritCursor), createdOrder))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        // milestoneRollups (with version and without version) and criterionLinkCounts (null, empty, populated)
        when(criterionRepo.milestoneRollups(ProjectId.of("p1"), false, null))
                .thenReturn(List.of(new CriterionQueryRepository.MilestoneRollup("id-r1", "r1", 2, 1, 0, 1, 0, 0, 0)));
        when(criterionRepo.milestoneRollups(ProjectId.of("p1"), true, "ver-1"))
                .thenReturn(List.of(new CriterionQueryRepository.MilestoneRollup("id-r2", "r2", 1, 1, 0, 0, 0, 0, 0)));
        assertThat(service.milestoneRollups("p1", false, null)).singleElement()
                .satisfies(r -> assertThat(r.metPercent()).isEqualTo(50));
        assertThat(service.milestoneRollups("p1", true, "1.0.0")).singleElement()
                .satisfies(r -> assertThat(r.milestone()).isEqualTo("r2"));

        assertThat(service.criterionLinkCounts(null)).isEmpty();
        assertThat(service.criterionLinkCounts(List.of())).isEmpty();
        when(criterionRepo.linkCounts(List.of("PRJ-C-1")))
                .thenReturn(Map.of("PRJ-C-1", new CriterionQueryRepository.LinkCounts(1L, 2L, 3L)));
        assertThat(service.criterionLinkCounts(List.of("PRJ-C-1")).get("PRJ-C-1").total()).isEqualTo(6L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1296")
    @Test
    @DisplayName("SearchService validates version scoping, entity kinds, excluded states, null dates, and damaged cursors")
    void searchServiceBranches() {
        SearchQueryRepository searchRepo = mock(SearchQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = new Cursors();
        SearchService service = new SearchService(searchRepo, cursors, milestoneRepo);

        // milestone without project -> REQUIRED_WHEN_SET
        assertThatThrownBy(() -> service.search(new SearchQuery(null, null, List.of("kw"), null, null, null, null,
                null, null, "1.0.0")))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET));

        // Missing keywords without version -> MUST_HOLD_ITEMS
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, null, null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS));
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of(), null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS));

        // Null keyword element -> MUST_NOT_BE_BLANK
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, Collections.singletonList(null), null, null,
                null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK));
        // so is one that shows nothing, and a control character is refused as what it is
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of(Character.toString(0x3164)), null, null, null, null, null,
                null))).satisfies(refusal("keywords", ValidationReason.MUST_NOT_BE_BLANK));
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of("\u000B"), null, null, null, null, null,
                null))).satisfies(refusal("keywords", ValidationReason.CONTAINS_CONTROL_CHAR, "U+000B"));

        // Unknown entity kind and unknown/null excluded state -> UNKNOWN_VALUE
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", List.of("spec", "task", "criterion", "bogus"),
                List.of("kw"), null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", List.of(), List.of("kw"), null,
                Collections.singletonList(null), null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of("kw"), null,
                List.of("NOT_A_STATE"), null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        // Milestone-scoped search allows empty/null keywords; an unknown milestone is NOT_FOUND
        when(milestoneRepo.find("p1", "missing-v")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", List.of("criterion"), null, null,
                List.of(), null, null, 10, null, "missing-v"))).isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.args()).containsExactly("milestone", "missing-v"));

        // Milestone-scoped search with known milestone and hit having null createdAt encodes EPOCH in cursor
        when(milestoneRepo.find("p1", "1.0.0"))
                .thenReturn(Optional.of(new MilestoneRepository.Stored("ver-1", "1.0.0", "d", MilestoneStatus.ACTIVE, 1L, 0L)));
        SearchQueryRepository.Hit nullDateHit = new SearchQueryRepository.Hit(SearchQueryRepository.Kind.CRITERION,
                "PRJ-C-1", "p1", "title", "MET", null);
        when(searchRepo.page(any(), any(), isNull(), eq("ver-1")))
                .thenReturn(new KeysetPage<>(List.of(nullDateHit), true));
        Page<Hit> hitPage = service.search(new SearchQuery("p1", List.of("criterion"), List.of(), null,
                List.of(), null, null, 1, null, "1.0.0"));
        assertThat(hitPage.items()).singleElement().satisfies(h -> assertThat(h.entity()).isEqualTo("criterion"));
        assertThat(hitPage.nextCursor()).isNotNull();

        // Damaged search cursors: null sortKey, missing '|', leading '|', trailing '|', invalid date, invalid kind
        SearchQueryRepository.Filter filter = new SearchQueryRepository.Filter(ProjectId.of("p1"),
                Set.of(SearchQueryRepository.Kind.values()), List.of("kw"), KeywordMatch.ANY, Set.of(), null, null);
        for (String badSortKey : Arrays.asList(null, "nobar", "|issue", "2026-11-05T10:00:00Z|",
                "bad-date|issue", "2026-11-05T10:00:00Z|unknown")) {
            String cursor = cursors.encode(PageCursor.Kind.SEARCH, filter, badSortKey, "PRJ-I-0001");
            assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of("kw"), null, null,
                    null, null, 10, cursor)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1290")
    @Test
    @DisplayName("StatsService covers lightweight project counts, day buckets across entities, and extra severities")
    void statsServiceBranches() {
        StatsQueryRepository statsRepo = mock(StatsQueryRepository.class);
        CommonCodeRepository codeRepo = mock(CommonCodeRepository.class);
        StatsService service = new StatsService(statsRepo, codeRepo, mock(MilestoneRepository.class),
                mock(org.veridger.database.repository.ProjectAttrRepository.class));
        when(codeRepo.catalog(CodeGroup.PROJECT_KIND)).thenReturn(new CodeCatalog(CodeGroup.PROJECT_KIND, List.of()));

        // Lightweight count methods with null, blank, and project scopes
        when(statsRepo.countIssues(null)).thenReturn(10L);
        when(statsRepo.countIssues(ProjectId.of("p1"))).thenReturn(3L);
        when(statsRepo.countSpecs(null)).thenReturn(8L);
        when(statsRepo.countSpecs(ProjectId.of("p1"))).thenReturn(2L);
        when(statsRepo.countTasks(null)).thenReturn(6L);
        when(statsRepo.countTasks(ProjectId.of("p1"))).thenReturn(1L);
        when(statsRepo.countCriteria(null)).thenReturn(4L);
        when(statsRepo.countCriteria(ProjectId.of("p1"))).thenReturn(5L);

        assertThat(service.countIssues(null)).isEqualTo(10L);
        assertThat(service.countIssues("  ")).isEqualTo(10L);
        assertThat(service.countIssues("p1")).isEqualTo(3L);
        assertThat(service.countSpecs(null)).isEqualTo(8L);
        assertThat(service.countSpecs("p1")).isEqualTo(2L);
        assertThat(service.countTasks("  ")).isEqualTo(6L);
        assertThat(service.countTasks("p1")).isEqualTo(1L);
        assertThat(service.countCriteria(null)).isEqualTo(4L);
        assertThat(service.countCriteria("p1")).isEqualTo(5L);

        // stats with day bucket merging disjoint days across issues, specs, and tasks + unknown severity in actual map
        CodeCatalog severityCatalog = new CodeCatalog(CodeGroup.ISSUE_SEVERITY, List.of(
                new CommonCode(CodeGroup.ISSUE_SEVERITY, CodeValue.of("P1"), "P1", "P1", null, null, 1,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER)));
        when(codeRepo.catalog(CodeGroup.ISSUE_SEVERITY)).thenReturn(severityCatalog);
        when(statsRepo.issueBreakdown(null))
                .thenReturn(new StatsQueryRepository.IssueBreakdown(Map.of("OPEN", 2L), Map.of("LEGACY_SEV", 2L)));
        when(statsRepo.specsByStatus(null)).thenReturn(Map.of("PLANNED", 1L));
        when(statsRepo.tasksByState(null)).thenReturn(Map.of("ACTIVE", 3L));
        when(statsRepo.criteriaByState(null)).thenReturn(Map.of());
        LocalDate d1 = LocalDate.of(2026, 11, 1);
        LocalDate d2 = LocalDate.of(2026, 11, 2);
        LocalDate d3 = LocalDate.of(2026, 11, 3);
        when(statsRepo.issuesCreatedPerDay(null)).thenReturn(Map.of(d1, 2L));
        when(statsRepo.specsCreatedPerDay(null)).thenReturn(Map.of(d2, 1L));
        when(statsRepo.tasksCreatedPerDay(null)).thenReturn(Map.of(d3, 3L));

        Stats stats = service.stats(new StatsQuery("  ", "day"));
        assertThat(stats.projectsByKind()).containsExactly(Map.entry(StatsService.UNSPECIFIED_KIND, 0L));
        assertThat(stats.issuesBySeverity()).containsEntry("P1", 0L).containsEntry("LEGACY_SEV", 2L);
        assertThat(stats.createdPerDay()).containsExactly(
                new DayCount(d1, 2L, 0L, 0L),
                new DayCount(d2, 0L, 1L, 0L),
                new DayCount(d3, 0L, 0L, 3L));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1294")
    @Test
    @DisplayName("AttentionService hydrates mixed entity details, keeps nulls for missing details, and bounds counts")
    void attentionServiceBranches() {
        AttentionQueryRepository attentionRepo = mock(AttentionQueryRepository.class);
        EntityLookupRepository lookupRepo = mock(EntityLookupRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = new Cursors();

        // hydrates issue, spec, task, criterion, ignores unknown entity, and keeps nulls for missing details
        AttentionService service = new AttentionService(attentionRepo, cursors, lookupRepo, milestoneRepo);
        assertThat(service.hydrate(null)).isEmpty();
        assertThat(service.hydrate(List.of())).isEmpty();
        AttentionService.Item issueItem = new AttentionService.Item("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1");
        AttentionService.Item specItem = new AttentionService.Item("SPEC_COMPLETED_NOT_VERIFIED", "spec", "PRJ-S-0001", "p1");
        AttentionService.Item taskItem = new AttentionService.Item("DONE_NOT_VERIFIED", "task", "PRJ-T-0001", "p1");
        AttentionService.Item critItem = new AttentionService.Item("CRITERION_NOT_MET", "criterion", "PRJ-C-1", "p1");
        AttentionService.Item unknownItem = new AttentionService.Item("OPEN_NO_OWNER", "other", "OTH-1", "p1");

        when(lookupRepo.attentionDetails(Set.of("PRJ-I-0001"), Set.of("PRJ-S-0001"), Set.of("PRJ-T-0001"),
                Set.of("PRJ-C-1")))
                .thenReturn(List.of(
                        new AttentionDetailRow(HistoryEntity.ISSUE, "PRJ-I-0001", "Issue title", "claude:a", T1),
                        new AttentionDetailRow(HistoryEntity.SPEC, "PRJ-S-0001", "Spec title", null, T2),
                        new AttentionDetailRow(HistoryEntity.CRITERION, "PRJ-C-1", "C1: Release gate", "claude:c", null)));

        List<HydratedItem> hydrated = service.hydrate(List.of(issueItem, specItem, taskItem, critItem, unknownItem));
        assertThat(hydrated).hasSize(5);
        assertThat(hydrated.get(0)).isEqualTo(
                new HydratedItem("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1", "Issue title", "claude:a", T1));
        assertThat(hydrated.get(1).title()).isEqualTo("Spec title");
        assertThat(hydrated.get(2).title()).isNull();
        assertThat(hydrated.get(3)).isEqualTo(
                new HydratedItem("CRITERION_NOT_MET", "criterion", "PRJ-C-1", "p1", "C1: Release gate", "claude:c", null));
        assertThat(hydrated.get(4).title()).isNull();

        // counts with blank/null project and explicit project
        Map<AttentionKind, AttentionQueryRepository.BoundedCount> rawCounts = new EnumMap<>(AttentionKind.class);
        rawCounts.put(AttentionKind.OPEN_NO_OWNER, new AttentionQueryRepository.BoundedCount(5, true));
        when(attentionRepo.counts(null, 5)).thenReturn(rawCounts);
        when(attentionRepo.counts(ProjectId.of("p1"), 5)).thenReturn(rawCounts);

        assertThat(service.counts("  ", 5)).containsEntry(AttentionKind.OPEN_NO_OWNER, new BoundedCount(5, true));
        assertThat(service.counts("p1", 5)).containsEntry(AttentionKind.OPEN_NO_OWNER, new BoundedCount(5, true));
        verify(attentionRepo).counts(null, 5);
        verify(attentionRepo).counts(ProjectId.of("p1"), 5);

        // filtered counts overload
        assertThat(service.counts("p1", 5, null)).isEmpty();
        assertThat(service.counts("p1", 5, Set.of())).isEmpty();
        Set<AttentionKind> subset = Set.of(AttentionKind.OPEN_NO_OWNER, AttentionKind.OPEN_WITH_DELIVERABLE);
        when(attentionRepo.counts(ProjectId.of("p1"), 5, subset)).thenReturn(rawCounts);
        assertThat(service.counts("p1", 5, subset)).containsEntry(AttentionKind.OPEN_NO_OWNER, new BoundedCount(5, true));
        verify(attentionRepo).counts(ProjectId.of("p1"), 5, subset);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1289")
    @Test
    @DisplayName("CatalogService and HistoryService cover ProjectView default active, blank code group, missing version, and sort cursor checks")
    void catalogAndHistoryServiceBranches() {
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        CommonCodeRepository codeRepo = mock(CommonCodeRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = new Cursors();
        org.veridger.database.repository.VerificationRepository verificationRepo =
                mock(org.veridger.database.repository.VerificationRepository.class);
        when(verificationRepo.projectsWithoutVerification()).thenReturn(java.util.Set.of());
        CatalogService catalog = new CatalogService(projectRepo, codeRepo, cursors, milestoneRepo, verificationRepo,
                mock(org.veridger.database.repository.ProjectAttrRepository.class),
                mock(org.veridger.database.repository.WorkRuleReadRepository.class),
                mock(org.veridger.database.repository.DefaultProjectRepository.class));

        // ProjectView 5-arg convenience constructor sets active=true (and, as the 6-arg one, the verification rule on)
        ProjectView defaultActiveView = new ProjectView("p1", "PRJ", "Title", "Display", 3L);
        assertThat(defaultActiveView.active()).isTrue();
        assertThat(defaultActiveView.verificationRequired()).isTrue();
        assertThat(defaultActiveView.version()).isEqualTo(3L);

        // projectName fallback and display-name filter on projects()
        Project inactive = new Project(ProjectId.of("p1"), ProjectCode.of("PRJ"), "Title", "Alpha",
                0L, 0L, 0L, 0, 1L, AuthorId.OWNER);
        when(projectRepo.findById(ProjectId.of("p1"))).thenReturn(Optional.of(inactive));
        when(projectRepo.findById(ProjectId.of("p2"))).thenReturn(Optional.empty());
        assertThat(catalog.projectName(ProjectId.of("p1"))).isEqualTo("Alpha");
        assertThat(catalog.projectName(ProjectId.of("p2"))).isEqualTo("p2");

        when(projectRepo.findAllByOrderByCode()).thenReturn(List.of(inactive));
        Page<ProjectView> filtered = catalog.projects(new ProjectsQuery(10, null, "p1", "alp"));
        assertThat(filtered.items()).singleElement().satisfies(v -> assertThat(v.active()).isFalse());

        // CatalogService.codes with blank group treats group as null (all groups)
        for (CodeGroup g : CodeGroup.values()) {
            when(codeRepo.catalog(g)).thenReturn(new CodeCatalog(g, List.of()));
        }
        assertThat(catalog.codes(new CodesQuery("   ", null, 10, null)).items()).isEmpty();

        // HistoryService: milestone without project -> REQUIRED_WHEN_SET; unknown milestone -> NOT_FOUND
        HistoryQueryRepository historyQueryRepo = mock(HistoryQueryRepository.class);
        HistoryRepository historyRepo = mock(HistoryRepository.class);
        HistoryService history = new HistoryService(historyQueryRepo, historyRepo, cursors, milestoneRepo,
                mock(HistoryRedaction.class), java.time.Clock.fixed(T1, java.time.ZoneOffset.UTC));

        HistoryQuery noProject = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, null);
        assertThatThrownBy(() -> history.history(noProject, DateRange.NONE, false, "1.0.0"))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(e.issues().getFirst().path()).isEqualTo("project");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);
                });

        HistoryQuery withProject = new HistoryQuery(null, null, null, null, null, "p1", null, null, null, null,
                null, 10, null);
        when(milestoneRepo.find("p1", "9.9.9")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> history.history(withProject, DateRange.NONE, true, "9.9.9"))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.args()).containsExactly("milestone", "9.9.9"));

        // HistoryService historyPosition damaged cursor checks: sortKey mismatch against DateQuery.sort and invalid timestamp
        HistoryQueryRepository.Filter emptyFilter = HistoryQueryRepository.Filter.NONE;
        // the history of one record is in the order of the ids: its cursor holds no time
        HistoryQueryRepository.Filter oneRecord = new HistoryQueryRepository.Filter(List.of(), null, null, null, "PRJ-I-0001",
                null, null, null, null, null);
        String unexpectedSortKeyCursor = cursors.encode(PageCursor.Kind.HISTORY, oneRecord, T1.toString(), "10");
        HistoryQuery badNoneCursor = new HistoryQuery(null, null, null, null, "PRJ-I-0001", null, null, null, null, null,
                null, 10, unexpectedSortKeyCursor);
        assertThatThrownBy(() -> history.history(badNoneCursor, DateRange.NONE))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        DateQuery sortedByOccurred = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, false);
        // without a start every list holds the last seven days
        HistoryQueryRepository.Filter lastWeek = emptyFilter.since(T1.minus(HistoryService.DEFAULT_PERIOD));
        DateRange occurredOrder = new DateRange(null, null, null, DateRange.Column.OCCURRED, false);
        Object sortedCriteria = sortedByOccurred.cursorCriteria(emptyFilter);
        String missingSortKeyCursor = cursors.encode(PageCursor.Kind.HISTORY, sortedCriteria, null, "10");
        HistoryQuery badSortedMissing = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, missingSortKeyCursor);
        assertThatThrownBy(() -> history.history(badSortedMissing, occurredOrder))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        String invalidTimeCursor = cursors.encode(PageCursor.Kind.HISTORY, sortedCriteria, "bad-instant", "10");
        HistoryQuery badSortedTime = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, invalidTimeCursor);
        assertThatThrownBy(() -> history.history(badSortedTime, occurredOrder))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        String validSortedCursor = cursors.encode(PageCursor.Kind.HISTORY, sortedCriteria, T1.toString(), "10");
        HistoryQuery validSortedQuery = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, validSortedCursor);
        when(historyQueryRepo.positions(eq(lastWeek), any(), eq(sortedByOccurred),
                eq(new HistoryQueryRepository.Position(10L, T1)), isNull()))
                .thenReturn(new KeysetPage<>(List.of(), false));
        assertThat(history.history(validSortedQuery, occurredOrder).items()).isEmpty();

        // pageMeta delegates empty list
        when(historyQueryRepo.pageMeta(List.of())).thenReturn(HistoryQueryRepository.PageMeta.EMPTY);
        assertThat(history.pageMeta(List.of())).isEqualTo(new HistoryService.PageMeta(Map.of(), Map.of()));

        // HistoryService short-circuits COUNT(*) on non-truncated page 1 (empty and non-empty), counts on truncated/page 2
        DateQuery oldestFirst = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, true);
        when(historyQueryRepo.positions(eq(lastWeek), any(), eq(oldestFirst), isNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(), false))
                .thenReturn(new KeysetPage<>(List.of(new HistoryQueryRepository.Position(1L, T1)), false))
                .thenReturn(new KeysetPage<>(List.of(new HistoryQueryRepository.Position(1L, T1)), true));
        HistoryEntry histRow = new HistoryEntry(1L, T1, AuthorId.OWNER, "ledger_owner",
                org.veridger.domain.rule.ActorAssurance.DECLARED, HistoryEntity.ISSUE, "PRJ-I-0001",
                org.veridger.domain.rule.HistoryOp.CREATE, null, null, null, null, "valid reason for test", null,
                null, null, org.veridger.domain.value.OperationKey.parse("k1"), null, null, null, "p1");
        when(historyRepo.findByIdIn(List.of(1L))).thenReturn(List.of(histRow));

        HistoryService.HistoryPage histEmpty = history.history(noProject, DateRange.NONE, true, null);
        assertThat(histEmpty.matchingCount()).isZero();
        HistoryService.HistoryPage histSingle = history.history(noProject, DateRange.NONE, true, null);
        assertThat(histSingle.matchingCount()).isEqualTo(1L);
        verify(historyQueryRepo, never()).count(any(), any(), any());

        when(historyQueryRepo.count(lastWeek, oldestFirst, null)).thenReturn(5L);
        HistoryService.HistoryPage histTruncated = history.history(noProject, DateRange.NONE, true, null);
        assertThat(histTruncated.matchingCount()).isEqualTo(5L);
        when(historyQueryRepo.positions(eq(lastWeek), any(), eq(oldestFirst),
                eq(new HistoryQueryRepository.Position(1L, T1)), isNull()))
                .thenReturn(new KeysetPage<>(List.of(), false));
        HistoryService.HistoryPage histPage2 = history.history(new HistoryQuery(null, null, null, null, null, null, null, null,
                null, null, null, 10, histTruncated.nextCursor()), DateRange.NONE, true, null);
        assertThat(histPage2.matchingCount()).isEqualTo(5L);
        verify(historyQueryRepo, org.mockito.Mockito.times(2)).count(lastWeek, oldestFirst, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1291")
    @Test
    @DisplayName("GetService and ListService fail closed on null-project targets and return matchingCount=0 on disallowed taskId")
    void getServiceAndListServiceIsolationEdgeBranches() {
        ProjectId p1 = ProjectId.of("p1");
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        GetService getService = new GetService(lookup);

        // Found item with null projectId is dropped when allowedProjects != null; issue without mergedInto skips target lookup
        EntityLookupRepository.Found nullProj = new EntityLookupRepository.Found("NULL-I-1", null, "OPEN", 1L, null);
        EntityLookupRepository.Found plainIssue = new EntityLookupRepository.Found("P1-I-1", "p1", "OPEN", 1L, null);
        when(lookup.findAny(List.of("NULL-I-1", "P1-I-1"))).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE, nullProj),
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE, plainIssue)));
        GetService.Result plainRes = getService.get(List.of("NULL-I-1", "P1-I-1"), Set.of(p1));
        assertThat(plainRes.items()).extracting(GetService.Item::id).containsExactly("P1-I-1");
        assertThat(plainRes.notFound()).containsExactly("NULL-I-1");
        verify(lookup, never()).issues(any());

        // Issue merged into a target whose projectId is null is masked fail-closed
        EntityLookupRepository.Found mergedToNullProj = new EntityLookupRepository.Found(
                "P1-I-0002", "p1", "MERGED", 1L, "GHOST-I-0009");
        EntityLookupRepository.Found targetWithNullProj = new EntityLookupRepository.Found(
                "GHOST-I-0009", null, "OPEN", 1L, null);
        when(lookup.findAny(List.of("P1-I-0002"))).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE, mergedToNullProj)));
        when(lookup.issues(Set.of("GHOST-I-0009"))).thenReturn(List.of(targetWithNullProj));
        GetService.Result maskedRes = getService.get(List.of("P1-I-0002"), Set.of(p1));
        assertThat(maskedRes.items()).singleElement().extracting(GetService.Item::mergedInto).isNull();

        // ListService.issues with countMatches=true and a null-project task returns empty page with matchingCount=0
        IssueQueryRepository issueRepo = mock(IssueQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        EntityLookupRepository listLookup = mock(EntityLookupRepository.class);
        ListService listService = new ListService(issueRepo, mock(SpecQueryRepository.class),
                mock(TaskQueryRepository.class), mock(CriterionQueryRepository.class), new Cursors(), milestoneRepo,
                listLookup);
        when(listLookup.tasks(List.of("P2-T-0001"))).thenReturn(
                List.of(new EntityLookupRepository.Found("P2-T-0001", null, "PLANNED", 1L, null)));
        Page<IssueItem> emptyCounted = listService.issues(
                new IssuesQuery("p1", null, null, null, null, null, null, null, "P2-T-0001", null, 10, null),
                DateRange.NONE, true, Set.of(p1));
        assertThat(emptyCounted.items()).isEmpty();
        assertThat(emptyCounted.matchingCount()).isZero();
        verify(issueRepo, never()).page(any(), any(), any(), any(), any(), any(), any());

        // ListService.issues masks mergedInto when the merged target has null projectId
        IssueSummary mergedRow = new IssueSummary(org.veridger.domain.value.IssueId.of("P1-I-0003"), "Merged",
                org.veridger.domain.value.CodeValue.of("BUG"), org.veridger.domain.value.CodeValue.of("MEDIUM"),
                org.veridger.domain.rule.IssueStatus.MERGED,
                org.veridger.domain.value.IssueId.of("GHOST-I-0009"), null, 1L, T1, T1);
        when(issueRepo.page(eq(p1), any(), any(), any(), any(), isNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(mergedRow), false));
        when(milestoneRepo.namesForItems("p1", HistoryEntity.ISSUE, List.of("P1-I-0003"))).thenReturn(Map.of());
        when(listLookup.issues(Set.of("GHOST-I-0009"))).thenReturn(List.of(targetWithNullProj));
        Page<IssueItem> maskedPage = listService.issues(
                new IssuesQuery("p1", null, null, null, null, null, null, null, null, null, 10, null),
                DateRange.NONE, false, Set.of(p1));
        assertThat(maskedPage.items()).singleElement().extracting(IssueItem::mergedInto).isNull();
    }
}
