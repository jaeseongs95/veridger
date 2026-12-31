// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ChoiceLists.MilestoneFilter;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.Choices;
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecItem;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TaskItem;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The list screens of the console: the issues, specifications and tasks of a project, and the history, each
 * filtered and paged, with the lists the filter forms offer (the projects, the codes, the milestones). The milestones of an issue,
 * specification or task row are in the row itself (the list reads them once with the page); only the history, whose rows are of every kind, has
 * them beside its rows. The screen answers the data; the console turns it into the model of its page (the links, the page size
 * choices, the paging).
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ListScreens {

    /**
     * What a list page is made of.
     *
     * @param choice the projects and the one the page lists
     * @param data what the page shows beside the rows, by the name of the attribute of the page: the lists of the filters, the
     *     milestones of the rows and so on
     * @param page the page of rows; null when no project is selected, so there is nothing to list
     */
    public record ListScreen<T>(ProjectChoice choice, Map<String, @Nullable Object> data, @Nullable Page<T> page) {
    }

    /** The narrowing and the page of the issue list; blank values are absent, several values of a filter are any of them. */
    public record IssueRequest(@Nullable String project, @Nullable List<String> status, @Nullable List<String> severity,
            @Nullable List<String> category, @Nullable List<String> owner, @Nullable List<String> attention,
            @Nullable String taskId, @Nullable String milestone, int limit, @Nullable String cursor, @Nullable String q) {
    }

    /** The narrowing and the page of the specification list. */
    public record SpecRequest(@Nullable String project, @Nullable List<String> status, @Nullable List<String> priority,
            @Nullable List<String> owner, @Nullable List<String> attention, @Nullable String milestone, int limit,
            @Nullable String cursor, @Nullable String q) {
    }

    /** The narrowing and the page of the task list. */
    public record TaskRequest(@Nullable String project, @Nullable List<String> state, @Nullable List<String> owner,
            @Nullable List<String> attention, @Nullable String milestone, int limit, @Nullable String cursor,
            @Nullable String q) {
    }

    /** The narrowing and the page of the history; an absent project means every project. */
    public record HistoryRequest(@Nullable String project, @Nullable List<String> entity, @Nullable String entityId,
            @Nullable List<String> op, @Nullable List<String> authorId, @Nullable String milestone, int limit,
            @Nullable String cursor) {
    }

    private final ChoiceLists choices;
    private final ListService lists;
    private final HistoryService history;

    public ListScreen<IssueItem> issues(IssueRequest request, DateRange dates) {
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        List<CodeView> codes = choices.activeCodes();
        data.put("severities", ChoiceLists.ofGroup(codes, CodeGroup.ISSUE_SEVERITY));
        data.put("categories", ChoiceLists.ofGroup(codes, CodeGroup.ISSUE_CATEGORY));
        return itemScreen(request.project(), request.milestone(), data,
                project -> newestMilestoneFirst(project, lists.issues(new IssuesQuery(project, null, null, null, null,
                        null, null, null, request.taskId(), null, request.limit(), request.cursor(), request.milestone(),
                        null, request.q()), new Choices(FilterValues.given(request.status()),
                        FilterValues.given(request.severity()), FilterValues.given(request.category()), List.of(),
                        FilterValues.given(request.owner()), FilterValues.given(request.attention())), dates, true, null),
                        IssueItem::milestones,
                        IssueItem::withMilestones));
    }

    public ListScreen<SpecItem> specs(SpecRequest request, DateRange dates) {
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        return itemScreen(request.project(), request.milestone(), data, project -> {
            data.put("priorities", lists.specPriorities(project));
            return newestMilestoneFirst(project, lists.specs(new SpecsQuery(project, null, null, null, null, null,
                    request.limit(), request.cursor(), request.milestone(), null, request.q()),
                    new Choices(FilterValues.given(request.status()), List.of(), List.of(),
                            FilterValues.given(request.priority()), FilterValues.given(request.owner()),
                            FilterValues.given(request.attention())),
                    dates, true), SpecItem::milestones, SpecItem::withMilestones);
        });
    }

    public ListScreen<TaskItem> tasks(TaskRequest request, DateRange dates) {
        return itemScreen(request.project(), request.milestone(), new LinkedHashMap<>(),
                project -> newestMilestoneFirst(project, lists.tasks(new TasksQuery(project, null, null, null,
                        request.limit(), request.cursor(), request.milestone(), null, request.q()),
                        new Choices(FilterValues.given(request.state()), List.of(), List.of(), List.of(),
                                FilterValues.given(request.owner()), FilterValues.given(request.attention())), dates, true),
                        TaskItem::milestones, TaskItem::withMilestones));
    }

    /** The page with the milestones of each row newest first, as the row shows the first of them. */
    private <T> Page<T> newestMilestoneFirst(String project, Page<T> page, Function<T, List<String>> names,
            BiFunction<T, List<String>, T> reordered) {
        if (page.items().stream().allMatch(item -> names.apply(item).size() < 2)) {
            return page;
        }
        List<String> newestFirst = choices.milestoneNamesNewestFirst(project);
        Comparator<String> byAge = Comparator.comparingInt(newestFirst::indexOf);
        List<T> items = page.items().stream()
                .map(item -> reordered.apply(item, names.apply(item).stream().sorted(byAge).toList()))
                .toList();
        return new Page<>(items, page.truncated(), page.nextCursor(), page.matchingCount());
    }

    /** What a list shows of the project that is chosen. */
    @FunctionalInterface
    private interface Narrowed<T> {
        /** @param listed whether the project has the milestone that the list is narrowed to, if it is narrowed to one */
        ListScreen<T> screen(ProjectChoice choice, String project, boolean listed, Map<String, @Nullable Object> data);
    }

    /** The screen of a list of one project, which is empty while none is chosen. */
    private <T> ListScreen<T> screen(@Nullable String project, @Nullable String milestone, Map<String, @Nullable Object> data,
            Narrowed<T> list) {
        ProjectChoice choice = choices.project(project);
        String selected = choice.selected();
        if (selected == null) {
            return new ListScreen<>(choice, data, null);
        }
        MilestoneFilter milestoneFilter = choices.milestoneFilter(selected, milestone);
        putMilestoneFilter(data, milestoneFilter);
        return list.screen(choice, selected, milestoneFilter.listed(), data);
    }

    /** The screen of a list of records, narrowed to the milestone if one is named. */
    private <T> ListScreen<T> itemScreen(@Nullable String requested, @Nullable String milestone,
            Map<String, @Nullable Object> given, Function<String, Page<T>> read) {
        return screen(requested, milestone, given, (choice, project, listed, data) -> {
            Page<T> page = listed ? read.apply(project) : emptyPage();
            return new ListScreen<>(choice, data, page);
        });
    }

    /** The history page (active projects in the selector, all display names preserved for history rows). */
    public ListScreen<HistoryView> history(HistoryRequest request, DateRange dates) {
        MilestoneFilter milestoneFilter = choices.milestoneFilter(request.project(), request.milestone());
        // a milestone the project does not have (a stale link) shows an empty page with the filter marked, not an error
        boolean unknownMilestone = !milestoneFilter.listed() && !VisibleText.token(request.project()).isEmpty();
        HistoryService.HistoryPage listed = unknownMilestone ? null : history.history(new HistoryQuery(null, null, null,
                null, request.entityId(), request.project(), null, null, null, null, null, request.limit(),
                request.cursor(), null, null), new HistoryService.Choices(FilterValues.given(request.entity()),
                        FilterValues.given(request.op()), FilterValues.given(request.authorId())),
                dates, true, request.milestone());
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
        // the filter of the author offers these by name, as nobody knows the id of a session by heart
        data.put("authors", history.authors(request.project()));
        return new ListScreen<>(projectChoice, data, page);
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
