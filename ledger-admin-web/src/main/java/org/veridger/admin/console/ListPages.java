// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.console.AdrsController.AdrFilter;
import org.veridger.admin.console.AdrsController.AdrOrder;
import org.veridger.admin.console.DeliverablesController.DeliverableFilter;
import org.veridger.admin.console.HistoryController.HistoryFilter;
import org.veridger.admin.console.IssuesController.IssueFilter;
import org.veridger.admin.console.SpecsController.SpecFilter;
import org.veridger.admin.console.TasksController.TaskFilter;
import org.veridger.application.admin.ListScreens.ListScreen;
import org.veridger.application.admin.PageModel;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AdrReadService.AdrItem;
import org.veridger.application.read.DeliverableService.DeliverableItem;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.SpecItem;
import org.veridger.application.read.ListService.TaskItem;
import org.veridger.application.read.Page;
import org.veridger.application.read.VerificationReadService;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.FilterValues;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * The model of the list pages of the console, made from what the list screens answer: the data the screen read, and what only the
 * page knows (the closed sets the filters choose from, the page sizes, the links that reset a filter or turn a page, the sort
 * links). The choices a page makes here are of presentation; what is read, and what it is read for, is decided by the screen.
 * This class calls no service.
 */
@Component
@RequiredArgsConstructor
public class ListPages {

    private static final String DELIVERABLES = "/deliverables";
    private static final String VERIFICATIONS = "/verifications";
    private static final String REVIEWS = "/reviews";

    private final Links links;

    /** The filters of the issue list that its links keep. */
    private static Map<String, @Nullable Object> issueFilters(IssueFilter filter, @Nullable String project) {
        Map<String, @Nullable Object> filters = new LinkedHashMap<>();
        filters.put("project", project);
        filters.put("status", filter.status());
        filters.put("severity", filter.severity());
        filters.put("category", filter.category());
        filters.put("attention", filter.attention());
        filters.put("owner", filter.owner());
        filters.put("taskId", filter.taskId());
        filters.put("milestone", filter.milestone());
        filters.put("q", filter.q());
        return filters;
    }

    PageModel issues(IssueFilter filter, ListDateFilter dates, ListScreen<IssueItem> screen) {
        Map<String, @Nullable Object> model = common(screen);
        model.put("statuses", IssueStatus.values());
        model.put("attentions", new AttentionKind[] {AttentionKind.OPEN_WITH_DELIVERABLE,
            AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, AttentionKind.OPEN_NO_OWNER, AttentionKind.RESOLVED_TESTS_WAIVED,
            AttentionKind.RESOLVED_THEN_FAILED});
        model.put("hasFilters", hasAny(filter.status(), filter.severity(), filter.category(), filter.attention(),
                filter.owner(), filter.taskId(), filter.milestone(), filter.q()) || dates.hasRange());
        model.put("resetHref", links.projectHref("/issues", screen.choice().selected()));
        Page<IssueItem> page = screen.page();
        if (page != null) {
            rows(model, page, "/issues", issueFilters(filter, screen.choice().selected()), dates, filter.limit(),
                    filter.cursor(), filter.back());
        }
        return PageModel.of(model);
    }

    PageModel specs(SpecFilter filter, ListDateFilter dates, ListScreen<SpecItem> screen) {
        Map<String, @Nullable Object> model = common(screen);
        model.put("statuses", SpecStatus.values());
        model.put("attentions", new AttentionKind[] {AttentionKind.SPEC_COMPLETED_NOT_VERIFIED});
        model.put("hasFilters", hasAny(filter.status(), filter.priority(), filter.owner(), filter.attention(),
                filter.milestone(), filter.q()) || dates.hasRange());
        model.put("resetHref", links.projectHref("/specs", screen.choice().selected()));
        Page<SpecItem> page = screen.page();
        if (page != null) {
            Map<String, @Nullable Object> filters = new LinkedHashMap<>();
            filters.put("project", screen.choice().selected());
            filters.put("milestone", filter.milestone());
            filters.put("status", filter.status());
            filters.put("priority", filter.priority());
            filters.put("owner", filter.owner());
            filters.put("attention", filter.attention());
            filters.put("q", filter.q());
            rows(model, page, "/specs", filters, dates, filter.limit(), filter.cursor(), filter.back());
        }
        return PageModel.of(model);
    }

    /**
     * The decision record list: the status filter offers the records in force or proposed (the default, also for a blank
     * value), all records, and each status; the list has no date filter, and is sorted by registration or by decision.
     */
    PageModel adrs(AdrFilter filter, AdrOrder order, ListScreen<AdrItem> screen) {
        Map<String, @Nullable Object> model = common(screen);
        List<String> given = FilterValues.given(filter.status());
        List<String> status = given.isEmpty() ? List.of(AdrReadService.VALID) : given;
        model.put("statuses", AdrStatus.values());
        model.put("statusValid", AdrReadService.VALID);
        model.put("statusAll", AdrReadService.ALL);
        model.put("selectedStatus", status);
        model.put("hasFilters", hasAny(filter.q()) || !status.equals(List.of(AdrReadService.VALID)));
        model.put("resetHref", links.projectHref("/adrs", screen.choice().selected()));
        Page<AdrItem> page = screen.page();
        if (page != null) {
            Map<String, @Nullable Object> filters = new LinkedHashMap<>();
            filters.put("project", screen.choice().selected());
            filters.put("status", filter.status());
            filters.put("q", filter.q());
            filters.put("sort", order.sort());
            filters.put("direction", order.direction());
            AdrReadService.Order active = order.order();
            model.put("createdSort", adrSort(filters, filter.limit(), AdrOrder.CREATED,
                    active == AdrReadService.Order.NEWEST, active == AdrReadService.Order.OLDEST));
            model.put("decidedSort", adrSort(filters, filter.limit(), AdrOrder.DECIDED,
                    active == AdrReadService.Order.DECIDED_NEWEST, active == AdrReadService.Order.DECIDED_OLDEST));
            model.put("page", page);
            model.put("paging", Paging.of("/adrs", filters, filter.limit(), filter.cursor(), filter.back(),
                    page.nextCursor()));
        }
        return PageModel.of(model);
    }

    PageModel tasks(TaskFilter filter, ListDateFilter dates, ListScreen<TaskItem> screen) {
        Map<String, @Nullable Object> model = common(screen);
        model.put("states", TaskState.values());
        model.put("attentions", new AttentionKind[] {AttentionKind.TASK_UNKNOWN, AttentionKind.DONE_NOT_VERIFIED,
                AttentionKind.DONE_TESTS_WAIVED, AttentionKind.DONE_THEN_FAILED});
        model.put("hasFilters", hasAny(filter.state(), filter.owner(), filter.attention(), filter.milestone(),
                filter.q()) || dates.hasRange());
        model.put("resetHref", links.projectHref("/tasks", screen.choice().selected()));
        Page<TaskItem> page = screen.page();
        if (page != null) {
            Map<String, @Nullable Object> filters = new LinkedHashMap<>();
            filters.put("project", screen.choice().selected());
            filters.put("milestone", filter.milestone());
            filters.put("state", filter.state());
            filters.put("owner", filter.owner());
            filters.put("attention", filter.attention());
            filters.put("q", filter.q());
            rows(model, page, "/tasks", filters, dates, filter.limit(), filter.cursor(), filter.back());
        }
        return PageModel.of(model);
    }

    PageModel history(HistoryFilter filter, ListDateFilter dates, ListScreen<HistoryView> screen) {
        Map<String, @Nullable Object> filters = new LinkedHashMap<>();
        filters.put("project", filter.project());
        filters.put("milestone", filter.milestone());
        filters.put("entity", filter.entity());
        filters.put("entityId", filter.entityId());
        filters.put("op", filter.op());
        filters.put("authorId", filter.authorId());
        Page<HistoryView> page = Objects.requireNonNull(screen.page(), "page");
        Map<String, @Nullable Object> model = common(screen);
        dates.populate(model, "/history", filters, filter.limit(), null);
        model.put("entities", HistoryEntity.values());
        model.put("ops", HistoryOp.values());
        model.put("page", page);
        // the record of a link, a case or a deliverable is read from the keys of its row, so the server names its page
        Map<Long, String> itemHrefs = new HashMap<>();
        page.items().forEach(row -> {
            String href = links.historyItemHref(row.entity(), row.entityId(), row.ownerKey());
            if (href != null) {
                itemHrefs.put(row.id(), href);
            }
        });
        model.put("itemHrefs", itemHrefs);
        model.put("hasFilters", hasAny(filter.entity(), filter.entityId(), filter.op(),
                filter.authorId(), filter.milestone()) || dates.hasRange());
        model.put("resetHref", links.projectHref("/history", filter.project()));
        model.put("paging", Paging.of("/history", filters, filter.limit(), filter.cursor(), filter.back(),
                page.nextCursor()));
        return PageModel.of(model);
    }

    PageModel deliverables(DeliverableFilter filter, ListDateFilter dates, ListScreen<DeliverableItem> screen) {
        Map<String, @Nullable Object> filters = new LinkedHashMap<>();
        filters.put("project", filter.project());
        filters.put("milestone", filter.milestone());
        filters.put("target", filter.target());
        filters.put("kind", filter.kind());
        filters.put("check", filter.check());
        filters.put("attachment", filter.attachment());
        filters.put("targetId", filter.targetId());
        filters.put("q", (String) screen.data().get("q"));
        Page<DeliverableItem> page = Objects.requireNonNull(screen.page(), "page");
        Map<String, @Nullable Object> model = common(screen);
        dates.populate(model, DELIVERABLES, filters, filter.limit(), null);
        model.put("page", page);
        model.put("hasFilters", hasAny(filter.milestone(), filter.target(), filter.kind(), filter.check(),
                filter.attachment(), filter.targetId(), filters.get("q")) || dates.hasRange());
        listLinks(model, DELIVERABLES, filters, filter.limit(), filter.cursor(), filter.back(), page.nextCursor());
        return PageModel.of(model);
    }

    /**
     * The page of one deliverable with the way back to the list: the list page it was opened from when {@code from} is an
     * address of the deliverable list (anything else, such as another site or another page, is the first page of the list).
     */
    PageModel deliverable(PageModel page, @Nullable String from) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put("backHref", isDeliverableList(from) ? from : DELIVERABLES);
        return PageModel.of(model);
    }

    /** True for the path of the deliverable list with or without a query, and nothing else (no other path, host or scheme). */
    static boolean isDeliverableList(@Nullable String address) {
        return isListOf(DELIVERABLES, address);
    }

    PageModel verifications(VerificationsController.VerificationFilter filter,
            ListScreen<VerificationReadService.Row> screen) {
        Map<String, @Nullable Object> filters = new LinkedHashMap<>();
        filters.put("project", filter.project());
        filters.put("show", filter.show());
        filters.put("targetKind", filter.targetKind());
        filters.put("target", filter.target());
        filters.put("actor", filter.actor());
        filters.put("period", filter.period());
        filters.put("latest", Boolean.TRUE.equals(filter.latest()) ? "true" : null);
        // the next pages keep the start of the default period that this page used, so their cursors keep its filters
        filters.put("since", (String) screen.data().get("since"));
        Page<VerificationReadService.Row> page = Objects.requireNonNull(screen.page(), "page");
        Map<String, @Nullable Object> model = common(screen);
        model.put("page", page);
        model.put("hasFilters", hasAny(filter.show(), filter.targetKind(), filter.target(), filter.actor(),
                filter.period(), filters.get("latest")));
        // a list narrowed by more than its project and period says that nothing matches; otherwise that nothing is recorded yet
        model.put("narrowed", hasAny(filter.show(), filter.targetKind(), filter.target(), filter.actor(), filters.get("latest")));
        listLinks(model, VERIFICATIONS, filters, filter.limit(), filter.cursor(), filter.back(), page.nextCursor());
        return PageModel.of(model);
    }

    /** The work of the independent review; its links keep the project, the kind and the search that the page shows. */
    PageModel reviews(ReviewsController.ReviewFilter filter, ListScreen<?> screen) {
        Map<String, @Nullable Object> filters = new LinkedHashMap<>();
        filters.put("project", filter.project());
        filters.put("show", (String) screen.data().get("show"));
        filters.put("kind", screen.data().get("kind"));
        filters.put("q", (String) screen.data().get("q"));
        Page<?> page = Objects.requireNonNull(screen.page(), "page");
        Map<String, @Nullable Object> model = common(screen);
        model.put("page", page);
        listLinks(model, REVIEWS, filters, filter.limit(), filter.cursor(), filter.back(), page.nextCursor());
        return PageModel.of(model);
    }

    /** The page of one verification record with the way back to the list it was opened from (or the first page of the list). */
    PageModel verification(PageModel page, @Nullable String from) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put("backHref", isListOf(VERIFICATIONS, from) ? from : VERIFICATIONS);
        return PageModel.of(model);
    }

    /** True for the path of the list with or without a query, and nothing else (no other path, host or scheme). */
    static boolean isListOf(String list, @Nullable String address) {
        return address != null && address.startsWith(list)
                && (address.length() == list.length() || address.charAt(list.length()) == '?')
                && address.chars().noneMatch(character -> character == '\\' || Character.isISOControl(character));
    }

    /** The link that sorts the decision records by a column: the newest first, or turned around when it is that already. */
    private static ListDateFilter.SortLink adrSort(Map<String, @Nullable Object> filters, @Nullable Integer limit, String column,
            boolean newest, boolean oldest) {
        Map<String, @Nullable Object> link = new LinkedHashMap<>(filters);
        link.put("sort", column);
        link.put("direction", (newest ? SortDirection.ASC : SortDirection.DESC).wireValue());
        SortDirection current = oldest ? SortDirection.ASC : SortDirection.DESC;
        boolean sorted = newest || oldest;
        return new ListDateFilter.SortLink(Paging.firstHref("/adrs", link, limit), sorted ? current.ariaSort() : null,
                sorted ? current.arrow() : "↕");
    }

    /** What every list page has: the data of the screen, the project choice and the page size choices. */
    private static Map<String, @Nullable Object> common(ListScreen<?> screen) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(screen.data());
        model.put("choice", screen.choice());
        model.put("sizes", Paging.SIZES);
        return model;
    }

    /** The rows of the page, newest first unless the owner sorts them, its sort links and its paging. */
    private static void rows(Map<String, @Nullable Object> model, Page<?> page, String path, Map<String, @Nullable Object> filters,
            ListDateFilter dates, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {
        dates.populate(model, path, filters, limit, ListDateColumn.CREATED);
        model.put("page", page);
        model.put("paging", Paging.of(path, filters, limit, cursor, back, page.nextCursor()));
    }

    /** The links of a list that a record page leads back to: its reset, its paging and its own address. */
    private static void listLinks(Map<String, @Nullable Object> model, String path, Map<String, @Nullable Object> filters,
            @Nullable Integer limit, @Nullable String cursor, @Nullable String back, @Nullable String nextCursor) {
        Map<String, @Nullable Object> projectOnly = new LinkedHashMap<>();
        projectOnly.put("project", filters.get("project"));
        model.put("resetHref", Links.address(path, projectOnly));
        Paging.putLinks(model, path, filters, limit, cursor, back, nextCursor);
    }

    /** Whether any of {@code values} has text; of a list, whether any of its texts has. */
    static boolean hasAny(@Nullable Object... values) {
        return Arrays.stream(values)
                .flatMap(value -> value instanceof Collection<?> many ? many.stream() : Stream.of(value))
                .anyMatch(value -> value != null && StringUtils.hasText(value.toString()));
    }
}
