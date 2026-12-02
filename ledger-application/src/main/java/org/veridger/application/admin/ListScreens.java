// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.ChoiceLists.VersionFilter;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.read.ListService.CriterionItem;
import org.veridger.application.read.ListService.CriterionLinkCounts;
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecItem;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TaskItem;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.Page;
import org.veridger.database.repository.DateQuery;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The list screens of the console: the issues, specifications, tasks and milestone criteria of a project, and the history, each
 * filtered and paged, with the lists the filter forms offer (the projects, the codes, the versions) and what the rows of the page
 * need beside them (the versions of each row, the roll-ups of the milestones, the sessions that name the authors). The screen
 * answers the data; the console turns it into the model of its page (the links, the page size choices, the paging).
 */
@Service
@Transactional(readOnly = true)
public class ListScreens {

    /**
     * What a list page is made of.
     *
     * @param choice the projects and the one the page lists
     * @param data what the page shows beside the rows, by the name of the attribute of the template: the lists of the filters, the
     *     versions of the rows and so on (without a project there is no version list and no page)
     * @param page the page of rows; null when no project is selected, so there is nothing to list
     * @param sessions the sessions that name the authors of the rows, or null when the page loaded none
     */
    public record ListScreen<T>(ProjectChoice choice, Map<String, Object> data, Page<T> page,
            List<LedgerSession> sessions) {
    }

    /** The narrowing and the page of the issue list; blank values are absent. */
    public record IssueRequest(String project, String status, String severity, String category, String owner,
            String attention, String taskId, String projectVersion, int limit, String cursor) {
    }

    /** The narrowing and the page of the specification list. */
    public record SpecRequest(String project, String status, String priority, String owner, String attention,
            String projectVersion, int limit, String cursor) {
    }

    /** The narrowing and the page of the task list. */
    public record TaskRequest(String project, String state, String owner, String attention, String projectVersion,
            int limit, String cursor) {
    }

    /** The narrowing and the page of the milestone criteria list. */
    public record CriterionRequest(String project, String state, String milestone, String projectVersion, int limit,
            String cursor, boolean archived) {
    }

    /** The narrowing and the page of the history; an absent project means every project. */
    public record HistoryRequest(String project, String entity, String entityId, String op, String authorId,
            String projectVersion, int limit, String cursor) {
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

    public ListScreen<IssueItem> issues(IssueRequest request, DateQuery dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("severities", choices.codes(CodeGroup.ISSUE_SEVERITY));
        data.put("categories", choices.codes(CodeGroup.ISSUE_CATEGORY));
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        putVersionFilter(data, choices.versionFilter(project.selected(), request.projectVersion()));
        Page<IssueItem> page = lists.issues(new IssuesQuery(project.selected(), request.status(), request.severity(),
                request.category(), null, null, request.owner(), request.attention(), request.taskId(), null,
                request.limit(), request.cursor(), request.projectVersion()), dates, true);
        return new ListScreen<>(project, data, page, pageSessions.of(page.items().stream().map(IssueItem::owner)));
    }

    public ListScreen<SpecItem> specs(SpecRequest request, DateQuery dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, Object> data = new LinkedHashMap<>();
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        putVersionFilter(data, choices.versionFilter(project.selected(), request.projectVersion()));
        Page<SpecItem> page = lists.specs(new SpecsQuery(project.selected(), request.status(), null, request.priority(),
                request.owner(), request.attention(), request.limit(), request.cursor(), request.projectVersion()),
                dates, true);
        data.put("itemVersions", choices.itemVersions(project.selected(), HistoryEntity.SPEC,
                page.items().stream().map(SpecItem::id).toList()));
        return new ListScreen<>(project, data, page,
                pageSessions.of(page.items().stream().map(SpecItem::ownerActorId)));
    }

    public ListScreen<TaskItem> tasks(TaskRequest request, DateQuery dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, Object> data = new LinkedHashMap<>();
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        putVersionFilter(data, choices.versionFilter(project.selected(), request.projectVersion()));
        Page<TaskItem> page = lists.tasks(new TasksQuery(project.selected(), request.state(), request.owner(),
                request.attention(), request.limit(), request.cursor(), request.projectVersion()), dates, true);
        data.put("itemVersions", choices.itemVersions(project.selected(), HistoryEntity.TASK,
                page.items().stream().map(TaskItem::id).toList()));
        return new ListScreen<>(project, data, page,
                pageSessions.of(page.items().stream().map(TaskItem::ownerActorId)));
    }

    public ListScreen<CriterionItem> criteria(CriterionRequest request, DateQuery dates) {
        ProjectChoice project = choices.project(request.project());
        Map<String, Object> data = new LinkedHashMap<>();
        if (project.selected() == null) {
            return new ListScreen<>(project, data, null, null);
        }
        putVersionFilter(data, choices.versionFilter(project.selected(), request.projectVersion()));
        Page<CriterionItem> page = lists.criteria(new CriteriaQuery(project.selected(), request.state(),
                request.milestone(), request.limit(), request.cursor(), request.projectVersion(), request.archived()),
                dates, true);
        data.put("itemVersions", choices.itemVersions(project.selected(), HistoryEntity.CRITERION,
                page.items().stream().map(CriterionItem::id).toList()));
        var rollups = lists.milestoneRollups(project.selected(), request.archived(), request.projectVersion());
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
    public ListScreen<HistoryView> history(HistoryRequest request, DateQuery dates) {
        Page<HistoryView> page = history.history(new HistoryQuery(null, null, null, request.entity(),
                request.entityId(), request.project(), request.op(), request.authorId(), null, null, null,
                request.limit(), request.cursor()), dates, true, request.projectVersion());
        Map<String, Object> data = new LinkedHashMap<>();
        putVersionFilter(data, choices.versionFilter(request.project(), request.projectVersion()));
        var meta = history.pageMeta(page.items());
        var allProjects = choices.projects();
        var projectChoice = ChoiceLists.activeOf(allProjects, request.project());
        Map<String, String> projectNames = new LinkedHashMap<>();
        allProjects.forEach(p -> projectNames.put(p.id(), p.displayName()));
        data.put("itemVersions", meta.versions());
        data.put("itemProjects", meta.projects());
        data.put("projectNames", projectNames);
        return new ListScreen<>(projectChoice, data, page,
                pageSessions.of(page.items().stream().map(HistoryView::authorId)));
    }

    private static void putVersionFilter(Map<String, Object> data, VersionFilter filter) {
        data.put("versionOptions", filter.options());
        data.put("versionListed", filter.listed());
    }
}
