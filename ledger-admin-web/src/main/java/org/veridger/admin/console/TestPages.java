// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.console.TestsController.CasesFilter;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.TestCaseScreens.CaseDetailResult;
import org.veridger.application.admin.TestCaseViews.CaseItemView;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestRunScreens.RunItemView;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestTagState;

/**
 * Presentation model builders for the "Tests" screens. Calls no
 * application service.
 */
@Component
@RequiredArgsConstructor
public class TestPages {

    static final String CASES_PATH = "/tests";

    /** The rows of one page of the results of a run or of a case: fewer than a list of its own, so that the page stays within about a screen. */
    private static final int RESULT_LIMIT = 10;
    private static final List<Integer> RESULT_SIZES = Stream.concat(Stream.of(RESULT_LIMIT), Paging.SIZES.stream()).toList();

    /** The rows per page of a list of results: those asked for, else {@value #RESULT_LIMIT}. */
    static int resultLimit(@Nullable Integer requested) {
        return requested == null ? RESULT_LIMIT : Paging.limitOf(requested);
    }

    private final Links links;

    /** The model that every test list starts from: the data of the screen, its filter, project choice and page sizes. */
    private static Map<String, @Nullable Object> listModel(Object filter, ListView<?> view) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(view.data());
        model.put("filter", filter);
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        return model;
    }

    PageModel cases(CasesFilter filter, ListView<CaseItemView> view) {
        Map<String, @Nullable Object> model = listModel(filter, view);
        model.put("page", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", Boolean.TRUE.equals(filter.withoutTest())
                || Boolean.TRUE.equals(filter.unlinked()) || ListPages.hasAny(filter.milestoneId(),
                filter.kind(), filter.state(), filter.priority(), filter.tag(), filter.q()));
        model.put("resetHref", links.projectHref(CASES_PATH, selected));
        model.put("tagsOpen", Boolean.TRUE.equals(filter.manageTags()));
        Paging.putLinks(model, CASES_PATH, casesParameters(filter, selected), filter.limit(), filter.cursor(), filter.back(),
                view.page().nextCursor());
        return PageModel.of(model);
    }

    /** The list after a form of the tags was refused: their dialog shows why. */
    PageModel refusedTags(CasesFilter filter, ListView<CaseItemView> view) {
        PageModel page = cases(filter, view);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put("dialogRefused", true);
        return PageModel.of(model);
    }

    /** The address of a page of the cases, with the dialog of the tags open when {@code filter} asks for it. */
    String casesHref(CasesFilter filter) {
        Map<String, @Nullable String> parameters = casesParameters(filter, filter.project());
        parameters.put("manageTags", Boolean.TRUE.equals(filter.manageTags()) ? "true" : null);
        return Paging.currentHref(CASES_PATH, parameters, filter.limit(), filter.cursor(), filter.back());
    }

    private static Map<String, @Nullable String> casesParameters(CasesFilter filter, @Nullable String project) {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        parameters.put("milestoneId", filter.milestoneId());
        parameters.put("kind", filter.kind());
        parameters.put("state", filter.state());
        parameters.put("priority", filter.priority());
        parameters.put("tag", filter.tag());
        parameters.put("withoutTest", Boolean.TRUE.equals(filter.withoutTest()) ? "true" : null);
        parameters.put("unlinked", Boolean.TRUE.equals(filter.unlinked()) ? "true" : null);
        parameters.put("q", filter.q());
        return parameters;
    }

    /** The first page of the results of a case, all of them, as a form of the case shows it again. */
    PageModel caseDetail(String id, PageModel page) {
        return caseDetail(id, page, null, null, null, null, null);
    }

    /** The page of a case whose results are those with {@code outcome}, or all of them without one. */
    PageModel caseDetail(String id, PageModel page, @Nullable String outcome, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back, @Nullable String from) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put("outcome", ListPages.hasAny(outcome) ? outcome : "");
        model.put("outcomes", List.of(TestOutcome.values()));
        String project = page.attributes().get("testsNavProject") instanceof String p ? p : null;
        model.put("backHref", ListPages.isListOf(CASES_PATH, from) ? from : links.projectHref(CASES_PATH, project));
        model.put("sizes", RESULT_SIZES);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("outcome", ListPages.hasAny(outcome) ? outcome : null);
        filters.put("from", ListPages.isListOf(CASES_PATH, from) ? from : null);
        String path = UriComponentsBuilder.fromPath("/tests/{id}").encode().buildAndExpand(id).toUriString();
        model.put("paging", Paging.of(path, filters, resultLimit(limit), cursor, back, nextCursor));
        return PageModel.of(model);
    }

    /** The page of a case whose specification could not be linked or unlinked: a typed id stays in the input of the link form. */
    PageModel refusedCaseSpec(String id, PageModel page, @Nullable String specId, boolean remove) {
        PageModel detail = caseDetail(id, page);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(detail.attributes());
        model.put("typedSpecId", remove ? null : specId);
        return PageModel.of(model);
    }

    /** The page of a case whose milestone could not be linked or unlinked: the card of the milestones opens with the refusal. */
    PageModel refusedCaseMilestone(String id, PageModel page) {
        PageModel detail = caseDetail(id, page);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(detail.attributes());
        model.put("milestoneFormFailed", true);
        return PageModel.of(model);
    }

    String tagStateFlashKey(TestTagState state) {
        return switch (state) {
            case ACTIVE -> "tests.tags.restored";
            case RETIRED -> "tests.tags.retired";
        };
    }

    PageModel runDetail(String id, RunResultsFilter filter, PageModel page) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("projectId") instanceof String p ? p : null;
        String from = filter.from();
        model.put("backHref", backToRuns(page, project, from));
        model.put("sizes", RESULT_SIZES);
        boolean unmetOnly = Boolean.TRUE.equals(filter.unmetOnly());
        model.put("hasFilters", unmetOnly || ListPages.hasAny(filter.outcome(), filter.q()));
        String path = UriComponentsBuilder.fromPath("/tests/runs/{id}").encode().buildAndExpand(id).toUriString();
        model.put("resetHref", path);
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("unmetOnly", unmetOnly ? "true" : null);
        filters.put("outcome", filter.outcome());
        filters.put("q", filter.q());
        filters.put("from", ListPages.isListOf(MilestonePages.WORKSPACE_PATH, from) ? from : null);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        model.put("paging", Paging.of(path, filters, resultLimit(filter.limit()), filter.cursor(), filter.back(), nextCursor));
        return PageModel.of(model);
    }

    /** The page of the milestone the run was opened from, or the runs of its milestone. */
    private static @Nullable String backToRuns(PageModel page, @Nullable String project, @Nullable String from) {
        if (ListPages.isListOf(MilestonePages.WORKSPACE_PATH, from)) {
            return from;
        }
        return project != null && page.attributes().get("run") instanceof RunItemView run
                ? MilestonePages.runsHref(project, run.milestoneId()) : null;
    }

    ModelAndView caseDetailView(String id, CaseDetailResult resolved, @Nullable String outcome, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back, @Nullable String from, Pages pages) {
        if (resolved.redirectToId() != null) {
            return new ModelAndView("redirect:/tests/{id}", "id", resolved.redirectToId());
        }
        PageModel detail = Objects.requireNonNull(resolved.page(), "page");
        return pages.page("tests-case", caseDetail(id, detail, outcome, limit, cursor, back, from));
    }

    String caseMilestoneFlashKey(boolean remove) {
        return remove ? "tests.cases.milestoneUnlinked" : "tests.cases.milestoneLinked";
    }

    String caseSpecFlashKey(boolean remove) {
        return remove ? "tests.cases.specUnlinked" : "tests.cases.specLinked";
    }

    private static @Nullable String nextCursorOf(@Nullable Object pageObj) {
        if (pageObj instanceof Page<?> p) {
            return p.nextCursor();
        }
        return null;
    }

    /** A difference in percentage points with its sign, also for a gain. */
    public String signed(BigDecimal difference) {
        return difference.signum() > 0 ? "+" + difference : difference.toString();
    }
}
