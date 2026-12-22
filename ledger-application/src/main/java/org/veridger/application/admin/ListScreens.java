// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ChoiceLists.MilestoneFilter;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.ListService;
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
import org.veridger.application.read.Page;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.CodeGroup;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The list screens of the console: the issues, specifications, tasks and milestone criteria of a project, and the history, each
 * filtered and paged, with the lists the filter forms offer (the projects, the codes, the milestones) and what the rows of the page
 * need beside them (the roll-ups of the milestones, the sessions that name the authors). The milestones of an issue, specification
 * or task row are in the row itself (the list reads them once with the page); only the history, whose rows are of every kind, has
 * them beside its rows. The screen answers the data; the console turns it into the model of its page (the links, the page size
 * choices, the paging).
 */
@Service
@Transactional(readOnly = true)
public class ListScreens {

    /**
     * What a list page is made of.
     *
     * @param choice the projects and the one the page lists
     * @param data what the page shows beside the rows, by the name of the attribute of the template: the lists of the filters, the
     *     milestones of the rows and so on
     * @param page the page of rows; null when no project is selected, so there is nothing to list
     * @param sessions the sessions that name the authors of the rows, or null when the page loaded none
     */
    public record ListScreen<T>(ProjectChoice choice, Map<String, @Nullable Object> data, @Nullable Page<T> page,
            @Nullable List<LedgerSession> sessions) {
    }

    /** The narrowing and the page of the issue list; blank values are absent. */
    public record IssueRequest(@Nullable String project, @Nullable String status, @Nullable String severity,
            @Nullable String category, @Nullable String owner, @Nullable String attention, @Nullable String taskId,
            @Nullable String milestone, int limit, @Nullable String cursor) {
    }

    /** The narrowing and the page of the specification list. */
    public record SpecRequest(@Nullable String project, @Nullable String status, @Nullable String priority,
            @Nullable String owner, @Nullable String attention, @Nullable String milestone, int limit,
            @Nullable String cursor) {
    }

    /** The narrowing and the page of the task list. */
    public record TaskRequest(@Nullable String project, @Nullable String state, @Nullable String owner,
            @Nullable String attention, @Nullable String milestone, int limit, @Nullable String cursor) {
    }

    /** The narrowing and the page of the milestone criteria list. */
    public record CriterionRequest(@Nullable String project, @Nullable String state, @Nullable String milestone,
            int limit, @Nullable String cursor, boolean archived) {
    }

    /** The narrowing and the page of the history; an absent project means every project. */
    public record HistoryRequest(@Nullable String project, @Nullable String entity, @Nullable String entityId,
            @Nullable String op, @Nullable String authorId, @Nullable String milestone, int limit,
            @Nullable String cursor) {
    }

    private final ChoiceLists choices;
    private final ListService lists;
    private final HistoryService history;
    private final PageSessions pageSessions;

    public ListScreens(ChoiceLists choices, ListService lists, HistoryService history, PageSessions pageSessions) {
        this.choices = choices;
        this.lists = lists;
        this.history = history;
        this.pageSessions = pageSessions;
    }

    public ListScreen<IssueItem> issues(IssueRequest request, DateRange dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("severities", choices.codes(CodeGroup.ISSUE_SEVERITY));
        data.put("categories", choices.codes(CodeGroup.ISSUE_CATEGORY));
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        MilestoneFilter milestoneFilter = choices.milestoneFilter(project.selected(), request.milestone());
        putMilestoneFilter(data, milestoneFilter);
        Page<IssueItem> page = !milestoneFilter.listed() ? emptyPage() : lists.issues(new IssuesQuery(project.selected(), request.status(), request.severity(),
                request.category(), null, null, request.owner(), request.attention(), request.taskId(), null,
                request.limit(), request.cursor(), request.milestone()), dates, true);
        return new ListScreen<>(project, data, page, pageSessions.of(page.items().stream().map(IssueItem::owner)));
    }

    public ListScreen<SpecItem> specs(SpecRequest request, DateRange dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        MilestoneFilter milestoneFilter = choices.milestoneFilter(project.selected(), request.milestone());
        putMilestoneFilter(data, milestoneFilter);
        Page<SpecItem> page = !milestoneFilter.listed() ? emptyPage() : lists.specs(new SpecsQuery(project.selected(), request.status(), null, request.priority(),
                request.owner(), request.attention(), request.limit(), request.cursor(), request.milestone()),
                dates, true);
        return new ListScreen<>(project, data, page,
                pageSessions.of(page.items().stream().map(SpecItem::ownerActorId)));
    }

    public ListScreen<TaskItem> tasks(TaskRequest request, DateRange dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        MilestoneFilter milestoneFilter = choices.milestoneFilter(project.selected(), request.milestone());
        putMilestoneFilter(data, milestoneFilter);
        Page<TaskItem> page = !milestoneFilter.listed() ? emptyPage() : lists.tasks(new TasksQuery(project.selected(), request.state(), request.owner(),
                request.attention(), request.limit(), request.cursor(), request.milestone()), dates, true);
        return new ListScreen<>(project, data, page,
                pageSessions.of(page.items().stream().map(TaskItem::ownerActorId)));
    }

    public ListScreen<CriterionItem> criteria(CriterionRequest request, DateRange dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        MilestoneFilter milestoneFilter = choices.milestoneFilter(project.selected(), request.milestone());
        putMilestoneFilter(data, milestoneFilter);
        Page<CriterionItem> page = !milestoneFilter.listed() ? emptyPage() : lists.criteria(new CriteriaQuery(
                project.selected(), request.state(), request.milestone(), request.limit(), request.cursor(),
                request.archived()), dates, true);
        var rollups = !milestoneFilter.listed() ? List.<MilestoneRollup>of()
                : lists.milestoneRollups(project.selected(), request.archived(), request.milestone());
        var rawLinkCounts = lists.criterionLinkCounts(page.items().stream().map(CriterionItem::id).toList());
        Map<String, CriterionLinkCounts> linkCounts = new LinkedHashMap<>();
        for (CriterionItem item : page.items()) {
            linkCounts.put(item.id(), rawLinkCounts.getOrDefault(item.id(), CriterionLinkCounts.ZERO));
        }
        boolean customMilestone = request.milestone() != null && !request.milestone().isBlank()
                && rollups.stream().noneMatch(rollup -> Objects.equals(rollup.milestone(), request.milestone()));
        data.put("rollups", rollups);
        data.put("customMilestone", customMilestone);
        data.put("linkCounts", linkCounts);
        return new ListScreen<>(project, data, page, null);
    }

    /** The history page (active projects in the selector, all display names preserved for history rows). */
    public ListScreen<HistoryView> history(HistoryRequest request, DateRange dates) {
        MilestoneFilter milestoneFilter = choices.milestoneFilter(request.project(), request.milestone());
        // a milestone the project does not have (a stale link) shows an empty page with the filter marked, not an error
        boolean unknownMilestone = !milestoneFilter.listed() && request.project() != null && !request.project().isBlank();
        HistoryService.HistoryPage listed = unknownMilestone ? null : history.history(new HistoryQuery(null, null, null,
                request.entity(), request.entityId(), request.project(), request.op(), request.authorId(), null, null,
                null, request.limit(), request.cursor()), dates, true, request.milestone());
        Page<HistoryView> page = listed == null ? emptyPage() : listed.page();
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("defaultPeriod", listed != null && listed.period().defaulted());
        putMilestoneFilter(data, milestoneFilter);
        var meta = history.pageMeta(page.items());
        var allProjects = choices.projects();
        var projectChoice = ChoiceLists.activeOf(allProjects, request.project());
        Map<String, String> projectNames = new LinkedHashMap<>();
        allProjects.forEach(p -> projectNames.put(p.id(), p.displayName()));
        data.put("itemMilestones", meta.milestones());
        data.put("itemProjects", meta.projects());
        data.put("projectNames", projectNames);
        return new ListScreen<>(projectChoice, data, page,
                pageSessions.of(page.items().stream().map(HistoryView::authorId)));
    }

    /** The page of a list narrowed to a milestone that the project does not have: nothing, and no more. */
    private static <T> Page<T> emptyPage() {
        return new Page<>(List.of(), false, null, 0L);
    }

    private static void putMilestoneFilter(Map<String, @Nullable Object> data, MilestoneFilter filter) {
        data.put("milestoneOptions", filter.options());
        data.put("milestoneListed", filter.listed());
    }
}
