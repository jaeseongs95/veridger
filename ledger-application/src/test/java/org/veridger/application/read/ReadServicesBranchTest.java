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
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecItem;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TaskItem;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.SearchService.Hit;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.read.StatsService.DayCount;
import org.veridger.application.read.StatsService.Stats;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.application.support.TestBeans;
import org.veridger.application.tests.MilestoneVerdicts;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.AttentionQueryRepository;
import org.veridger.database.repository.CommonCodeRepository;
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
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1293")
    @Test
    @DisplayName("ListService covers version filters, countMatches, rollups, link counts, attention mismatches, and damaged cursors")
    void listServiceBranches() {
        IssueQueryRepository issueRepo = mock(IssueQueryRepository.class);
        SpecQueryRepository specRepo = mock(SpecQueryRepository.class);
        TaskQueryRepository taskRepo = mock(TaskQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = TestBeans.assemble(Cursors.class, List.of());
        ListService service = TestBeans.assemble(ListService.class, List.of(issueRepo, specRepo, taskRepo, milestoneRepo,
                mock(EntityLookupRepository.class)));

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

        // A milestone the project does not have is NOT_FOUND in every list
        when(milestoneRepo.find("p1", "9.9.9")).thenReturn(Optional.empty());
        List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> unknown = List.of(
                () -> service.issues(new IssuesQuery("p1", null, null, null, null, null, null, null, null, null,
                        null, null, "9.9.9"), DateRange.NONE, true),
                () -> service.specs(new SpecsQuery("p1", null, null, null, null, null, null, null, "9.9.9"),
                        DateRange.NONE, true),
                () -> service.tasks(new TasksQuery("p1", null, null, null, null, null, "9.9.9"), DateRange.NONE, true));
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

        // Damaged cursors across issues, specs, and tasks
        Object issueKey = List.of("p1", "Filter[status=null, severity=null, category=null, createdFrom=null, createdTo=null, "
                        + "owner=null, attention=null, taskId=null]",
                IssueQueryRepository.Order.NEWEST_FIRST.name());
        String nullSortIssueCursor = cursors.encode(PageCursor.Kind.ISSUES, issueKey, null, "PRJ-I-0001");
        String badTimeIssueCursor = cursors.encode(PageCursor.Kind.ISSUES, issueKey, "not-a-time", "PRJ-I-0001");
        for (String bad : List.of(nullSortIssueCursor, badTimeIssueCursor)) {
            assertThatThrownBy(() -> service.issues(new IssuesQuery("p1", null, null, null, null, null, null, bad)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }

        Object specKey = List.of("p1", "Filter[status=null, parentId=null, priority=null, owner=null, attention=null]");
        String nullSortSpecCursor = cursors.encode(PageCursor.Kind.SPECS, specKey, null, "PRJ-S-0001");
        String badTimeSpecCursor = cursors.encode(PageCursor.Kind.SPECS, specKey, "not-a-time", "PRJ-S-0001");
        for (String bad : List.of(nullSortSpecCursor, badTimeSpecCursor)) {
            assertThatThrownBy(() -> service.specs(new SpecsQuery("p1", null, null, null, null, null, null, bad)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }

        Object taskKey = List.of("p1", "Filter[state=null, owner=null, attention=null]");
        String nullSortTaskCursor = cursors.encode(PageCursor.Kind.TASKS, taskKey, null, "PRJ-T-0001");
        String badTimeTaskCursor = cursors.encode(PageCursor.Kind.TASKS, taskKey, "not-a-time", "PRJ-T-0001");
        for (String bad : List.of(nullSortTaskCursor, badTimeTaskCursor)) {
            assertThatThrownBy(() -> service.tasks(new TasksQuery("p1", null, null, null, null, bad)))
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1296")
    @Test
    @DisplayName("SearchService validates version scoping, entity kinds, excluded states, null dates, and damaged cursors")
    void searchServiceBranches() {
        SearchQueryRepository searchRepo = mock(SearchQueryRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = TestBeans.assemble(Cursors.class, List.of());
        SearchService service = TestBeans.assemble(SearchService.class, List.of(searchRepo, milestoneRepo));

        // milestone without project -> REQUIRED_WHEN_SET
        assertThatThrownBy(() -> service.search(new SearchQuery(null, null, List.of("kw"), null, null, null, null,
                null, null, "1.0.0")))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET));

        // Missing keywords without version -> REQUIRED
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, null, null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of(), null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));

        // Null keyword element -> MUST_NOT_BE_BLANK
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, Collections.singletonList(null), null, null,
                null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK));
        // so is one that shows nothing, and a control character is refused as what it is
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of(Character.toString(0x3164)), null, null, null, null,
                null,
                null))).satisfies(refusal("keywords", ValidationReason.MUST_NOT_BE_BLANK));
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", null, List.of("\u000B"), null, null, null, null, null,
                null))).satisfies(refusal("keywords", ValidationReason.CONTAINS_CONTROL_CHAR, "U+000B"));

        // Unknown entity kind and unknown/null excluded state -> UNKNOWN_VALUE
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", List.of("spec", "task", "bogus"),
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
        assertThatThrownBy(() -> service.search(new SearchQuery("p1", List.of("task"), null, null,
                List.of(), null, null, 10, null, "missing-v"))).isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.args()).containsExactly("milestone", "missing-v"));

        // Milestone-scoped search with known milestone and one more hit has a cursor to the next page
        when(milestoneRepo.find("p1", "1.0.0"))
                .thenReturn(Optional.of(new MilestoneRepository.Stored("ver-1", "1.0.0", "d", MilestoneStatus.ACTIVE, 1L, 0L)));
        SearchQueryRepository.Hit found = new SearchQueryRepository.Hit(SearchQueryRepository.Kind.TASK,
                "PRJ-T-0001", "p1", "title", "ACTIVE", T1);
        when(searchRepo.page(any(), any(), isNull(), eq("ver-1")))
                .thenReturn(new KeysetPage<>(List.of(found), true));
        Page<Hit> hitPage = service.search(new SearchQuery("p1", List.of("task"), List.of(), null,
                List.of(), null, null, 1, null, "1.0.0"));
        assertThat(hitPage.nextCursor()).isNotNull();
        assertThat(hitPage.items()).singleElement().satisfies(h -> assertThat(h.entity()).isEqualTo("task"));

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
    @DisplayName("StatsService covers day buckets across entities and extra severities")
    void statsServiceBranches() {
        StatsQueryRepository statsRepo = mock(StatsQueryRepository.class);
        CommonCodeRepository codeRepo = mock(CommonCodeRepository.class);
        StatsService service = new StatsService(statsRepo, codeRepo, mock(MilestoneRepository.class),
                mock(org.veridger.database.repository.ProjectAttrRepository.class), mock(MilestoneVerdicts.class));
        when(codeRepo.catalog(CodeGroup.PROJECT_KIND)).thenReturn(new CodeCatalog(CodeGroup.PROJECT_KIND, List.of()));

        // stats with day bucket merging disjoint days across issues, specs, and tasks + unknown severity in actual map
        CodeCatalog severityCatalog = new CodeCatalog(CodeGroup.ISSUE_SEVERITY, List.of(
                new CommonCode(CodeGroup.ISSUE_SEVERITY, CodeValue.of("P1"), "P1", "P1", null, null, 1,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER)));
        when(codeRepo.catalog(CodeGroup.ISSUE_SEVERITY)).thenReturn(severityCatalog);
        when(statsRepo.issueBreakdown(null))
                .thenReturn(new StatsQueryRepository.IssueBreakdown(Map.of("OPEN", 2L), Map.of("LEGACY_SEV", 2L)));
        when(statsRepo.specsByStatus(null)).thenReturn(Map.of("PLANNED", 1L));
        when(statsRepo.tasksByState(null)).thenReturn(Map.of("ACTIVE", 3L));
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
        Cursors cursors = TestBeans.assemble(Cursors.class, List.of());

        // hydrates issue, spec, task, ignores unknown entity, and keeps nulls for missing details
        AttentionService service = TestBeans.assemble(AttentionService.class, List.of(attentionRepo, lookupRepo, milestoneRepo));
        assertThat(service.hydrate(null)).isEmpty();
        assertThat(service.hydrate(List.of())).isEmpty();
        AttentionService.Item issueItem = new AttentionService.Item("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1");
        AttentionService.Item specItem = new AttentionService.Item("SPEC_COMPLETED_NOT_VERIFIED", "spec", "PRJ-S-0001", "p1");
        AttentionService.Item taskItem = new AttentionService.Item("DONE_NOT_VERIFIED", "task", "PRJ-T-0001", "p1");
        AttentionService.Item unknownItem = new AttentionService.Item("OPEN_NO_OWNER", "other", "OTH-1", "p1");

        when(lookupRepo.attentionDetails(Set.of("PRJ-I-0001"), Set.of("PRJ-S-0001"), Set.of("PRJ-T-0001")))
                .thenReturn(List.of(
                        new AttentionDetailRow(HistoryEntity.ISSUE, "PRJ-I-0001", "Issue title", "claude:a", T1),
                        new AttentionDetailRow(HistoryEntity.SPEC, "PRJ-S-0001", "Spec title", null, T2)));

        List<HydratedItem> hydrated = service.hydrate(List.of(issueItem, specItem, taskItem, unknownItem));
        assertThat(hydrated).hasSize(4);
        assertThat(hydrated.get(0)).isEqualTo(
                new HydratedItem("OPEN_NO_OWNER", "issue", "PRJ-I-0001", "p1", "Issue title", "claude:a", T1));
        assertThat(hydrated.get(1).title()).isEqualTo("Spec title");
        assertThat(hydrated.get(2).title()).isNull();
        assertThat(hydrated.get(3).title()).isNull();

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
    @DisplayName("CatalogService and HistoryService cover ProjectView default active, blank code group, missing version, and sort cursor "
            + "checks")
    void catalogAndHistoryServiceBranches() {
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        CommonCodeRepository codeRepo = mock(CommonCodeRepository.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        Cursors cursors = TestBeans.assemble(Cursors.class, List.of());
        org.veridger.database.repository.VerificationRepository verificationRepo =
                mock(org.veridger.database.repository.VerificationRepository.class);
        when(verificationRepo.projectsWithoutVerification()).thenReturn(java.util.Set.of());
        CatalogService catalog = TestBeans.assemble(CatalogService.class, List.of(projectRepo, codeRepo, milestoneRepo,
                verificationRepo, mock(org.veridger.database.repository.ProjectAttrRepository.class),
                mock(org.veridger.database.repository.WorkRuleReadRepository.class),
                mock(org.veridger.database.repository.DefaultProjectRepository.class), mock(MilestoneVerdicts.class)));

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
        HistoryService history = TestBeans.assemble(HistoryService.class, List.of(historyQueryRepo, historyRepo, milestoneRepo,
                mock(HistoryRedaction.class), java.time.Clock.fixed(T1, java.time.ZoneOffset.UTC)));

        HistoryQuery noProject = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, null, null, null);
        assertThatThrownBy(() -> history.history(noProject, DateRange.NONE, false, "1.0.0"))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(e.issues().getFirst().path()).isEqualTo("project");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);
                });

        HistoryQuery withProject = new HistoryQuery(null, null, null, null, null, "p1", null, null, null, null,
                null, 10, null, null, null);
        when(milestoneRepo.find("p1", "9.9.9")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> history.history(withProject, DateRange.NONE, true, "9.9.9"))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.args()).containsExactly("milestone", "9.9.9"));

        // HistoryService historyPosition damaged cursor checks: sortKey mismatch against DateQuery.sort and invalid timestamp
        HistoryQueryRepository.Filter emptyFilter = HistoryQueryRepository.Filter.NONE;
        // the history of one record is in the order of the ids: its cursor holds no time
        HistoryQueryRepository.Filter oneRecord = new HistoryQueryRepository.Filter(List.of(), null, null, List.of(),
                "PRJ-I-0001",
                null, List.of(), List.of(), null, null);
        String unexpectedSortKeyCursor = cursors.encode(PageCursor.Kind.HISTORY, oneRecord, T1.toString(), "10");
        HistoryQuery badNoneCursor = new HistoryQuery(null, null, null, null, "PRJ-I-0001", null, null, null, null, null,
                null, 10, unexpectedSortKeyCursor, null, null);
        assertThatThrownBy(() -> history.history(badNoneCursor, DateRange.NONE))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        DateQuery sortedByOccurred = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, false);
        // without a start every list holds the last seven days
        HistoryQueryRepository.Filter lastWeek = emptyFilter.since(T1.minus(HistoryService.DEFAULT_PERIOD));
        Object sortedKey = sortedByOccurred.cursorCriteria(emptyFilter);
        DateRange occurredOrder = new DateRange(null, null, null, DateRange.Column.OCCURRED, false);
        String missingSortKeyCursor = cursors.encode(PageCursor.Kind.HISTORY, sortedKey, null, "10");
        HistoryQuery badSortedMissing = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, missingSortKeyCursor, null, null);
        assertThatThrownBy(() -> history.history(badSortedMissing, occurredOrder))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        String invalidTimeCursor = cursors.encode(PageCursor.Kind.HISTORY, sortedKey, "bad-instant", "10");
        HistoryQuery badSortedTime = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, invalidTimeCursor, null, null);
        assertThatThrownBy(() -> history.history(badSortedTime, occurredOrder))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        String validSortedCursor = cursors.encode(PageCursor.Kind.HISTORY, sortedKey, T1.toString(), "10");
        HistoryQuery validSortedQuery = new HistoryQuery(null, null, null, null, null, null, null, null, null, null,
                null, 10, validSortedCursor, null, null);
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
                null, null, null, 10, histTruncated.nextCursor(), null, null), DateRange.NONE, true, null);
        assertThat(histPage2.matchingCount()).isEqualTo(5L);
        verify(historyQueryRepo, org.mockito.Mockito.times(2)).count(lastWeek, oldestFirst, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8376")
    @Test
    @DisplayName("a blank criterion of the history filters nothing")
    void blankHistoryCriteriaFilterNothing() {
        HistoryQueryRepository queries = mock(HistoryQueryRepository.class);
        HistoryService history = TestBeans.assemble(HistoryService.class, List.of(queries, mock(HistoryRepository.class),
                mock(MilestoneRepository.class), mock(HistoryRedaction.class),
                java.time.Clock.fixed(T1, java.time.ZoneOffset.UTC)));
        HistoryQueryRepository.Filter lastWeek = HistoryQueryRepository.Filter.NONE
                .since(T1.minus(HistoryService.DEFAULT_PERIOD));
        DateQuery oldestFirst = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, true);
        when(queries.positions(eq(lastWeek), any(), eq(oldestFirst), isNull(), isNull()))
                .thenReturn(new KeysetPage<>(List.of(), false));

        assertThat(history.history(new HistoryQuery(null, null, null, " ", " ", " ", " ", " ", " ", " ", null, 10, null, " ",
                " ")).items()).isEmpty();

        verify(queries).positions(eq(lastWeek), any(), eq(oldestFirst), isNull(), isNull());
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
        ListService listService = TestBeans.assemble(ListService.class, List.of(issueRepo, mock(SpecQueryRepository.class),
                mock(TaskQueryRepository.class), milestoneRepo, listLookup));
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8628")
    @Test
    @DisplayName("a damaged sort key in the cursor of the decision records or of the attention list is answered as a damaged "
            + "cursor, as in the other lists")
    void damagedSortKeysAreDamagedCursors() {
        Cursors cursors = TestBeans.assemble(Cursors.class, List.of());
        AdrReadService adrs = TestBeans.assemble(AdrReadService.class, List.of(mock(AdrRepository.class),
                mock(MilestoneRepository.class), mock(HistoryQueryRepository.class)));
        String badTime = cursors.encode(PageCursor.Kind.ADRS, "p1|[ACCEPTED, PROPOSED]|null|DECIDED_NEWEST", "not-a-time", "1");
        assertThatThrownBy(() -> adrs.list(new AdrReadService.ListQuery("p1", null, null, null, badTime),
                AdrReadService.Order.DECIDED_NEWEST))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));

        AttentionService attention = TestBeans.assemble(AttentionService.class, List.of(mock(AttentionQueryRepository.class),
                mock(EntityLookupRepository.class), mock(MilestoneRepository.class)));
        String badKind = cursors.encode(PageCursor.Kind.ATTENTION, List.of("null", "null", "null"), "NOT_A_KIND", "PRJ-I-0001");
        assertThatThrownBy(() -> attention.attention(new AttentionService.AttentionQuery(null, null, null, null, badKind)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
    }
}
