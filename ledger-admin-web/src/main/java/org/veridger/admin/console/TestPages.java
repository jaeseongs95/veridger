// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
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
import org.veridger.domain.rule.CoverageStanding;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTagState;

/**
 * Presentation model builders and badge-class mappings for the "Tests" screens. Calls no
 * application service.
 */
@Component("testPages")
@RequiredArgsConstructor
public class TestPages {

    static final String CASES_PATH = "/tests";
    private static final int SHORT_TITLE_MAX = 80;

    /**
     * The badge of every token a test screen shows: the name of a constant of one of the test enums. Each enum chooses the
     * tone of each of its constants in an exhaustive switch, so a new constant does not compile without one; a name that two
     * enums share must have the same tone in both.
     */
    private static final Map<String, String> BADGES = badges();

    private static Map<String, String> badges() {
        Map<String, String> out = new LinkedHashMap<>();
        for (TestOutcome v : TestOutcome.values()) {
            put(out, v, switch (v) {
                case PASS -> "badge-PASS";
                case FAIL, ERROR -> "badge-FAIL";
                case SKIP -> "badge-PENDING";
            });
        }
        for (CoverageStanding v : CoverageStanding.values()) {
            put(out, v, switch (v) {
                case MET -> "badge-PASS";
                case NOT_REPORTED, NO_MINIMUM -> "badge-PENDING";
                case NOT_MET -> "badge-FAIL";
            });
        }
        for (TestStanding v : TestStanding.values()) {
            put(out, v, switch (v) {
                case MET -> "badge-PASS";
                case NOT_RUN, SKIP, UNSTABLE -> "badge-PENDING";
                case FAIL, ERROR -> "badge-FAIL";
            });
        }
        for (TestRunState v : TestRunState.values()) {
            put(out, v, switch (v) {
                case PUBLISHED -> "badge-PASS";
                case OPEN, SEALED -> "badge-PENDING";
                case FAILED_IMPORT -> "badge-FAIL";
                case ABANDONED -> "badge-CANCELLED";
            });
        }
        for (TestRunSource v : TestRunSource.values()) {
            put(out, v, switch (v) {
                case LOCAL, OAUTH, CI -> "badge-APPROVED";
            });
        }
        for (TestCaseState v : TestCaseState.values()) {
            put(out, v, switch (v) {
                case ACTIVE -> "badge-PASS";
                case RETIRED -> "badge-CANCELLED";
            });
        }
        for (TestTagState v : TestTagState.values()) {
            put(out, v, switch (v) {
                case ACTIVE -> "badge-PASS";
                case RETIRED -> "badge-CANCELLED";
            });
        }
        return Map.copyOf(out);
    }

    private static void put(Map<String, String> badges, Enum<?> token, String badge) {
        String before = badges.putIfAbsent(token.name(), badge);
        if (before != null && !Objects.equals(before, badge)) {
            throw new IllegalStateException(
                    "the token " + token.name() + " has two badges: " + before + " and " + badge);
        }
    }

    private final Links links;

    /** Maps a test state/outcome/standing/source token onto an existing badge modifier class. */
    public String badgeClass(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "badge badge-neutral";
        }
        return "badge " + BADGES.getOrDefault(value, "badge-neutral");
    }

    /** The title of a test case as its short description in a list: at most 80 code points. */
    public String shortTitle(String title) {
        if (title.codePointCount(0, title.length()) <= SHORT_TITLE_MAX) {
            return title;
        }
        return title.substring(0, title.offsetByCodePoints(0, SHORT_TITLE_MAX)) + "…";
    }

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
        return new PageModel(model, view.sessions());
    }

    /** The list after a form of the tags was refused: their dialog shows why. */
    PageModel refusedTags(CasesFilter filter, ListView<CaseItemView> view) {
        PageModel page = cases(filter, view);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put("dialogRefused", true);
        return new PageModel(model, page.sessions());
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

    PageModel caseDetail(String id, PageModel page, @Nullable Integer limit, @Nullable String cursor, @Nullable String back,
            @Nullable String from) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("testsNavProject") instanceof String p ? p : null;
        model.put("backHref", ListPages.isListOf(CASES_PATH, from) ? from : links.projectHref(CASES_PATH, project));
        model.put("sizes", Paging.SIZES);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("from", ListPages.isListOf(CASES_PATH, from) ? from : null);
        String path = UriComponentsBuilder.fromPath("/tests/{id}").encode().buildAndExpand(id).toUriString();
        model.put("paging", Paging.of(path, filters, limit, cursor, back, nextCursor));
        return new PageModel(model, page.sessions());
    }

    /** The page of a case whose specification could not be linked or unlinked: a typed id stays in the input of the link form. */
    PageModel refusedCaseSpec(String id, PageModel page, @Nullable String specId, boolean remove) {
        PageModel detail = caseDetail(id, page, null, null, null, null);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(detail.attributes());
        model.put("typedSpecId", remove ? null : specId);
        return new PageModel(model, detail.sessions());
    }

    /** The page of a case whose milestone could not be linked or unlinked: the card of the milestones opens with the refusal. */
    PageModel refusedCaseMilestone(String id, PageModel page) {
        PageModel detail = caseDetail(id, page, null, null, null, null);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(detail.attributes());
        model.put("milestoneFormFailed", true);
        return new PageModel(model, detail.sessions());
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
        model.put("sizes", Paging.SIZES);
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
        model.put("paging", Paging.of(path, filters, filter.limit(), filter.cursor(), filter.back(), nextCursor));
        return new PageModel(model, page.sessions());
    }

    /** The page of the milestone the run was opened from, or the runs of its milestone. */
    private static @Nullable String backToRuns(PageModel page, @Nullable String project, @Nullable String from) {
        if (ListPages.isListOf(MilestonePages.WORKSPACE_PATH, from)) {
            return from;
        }
        return project != null && page.attributes().get("run") instanceof RunItemView run
                ? MilestonePages.runsHref(project, run.milestoneId()) : null;
    }

    ModelAndView caseDetailView(String id, CaseDetailResult resolved, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back, @Nullable String from, Pages pages) {
        if (resolved.redirectToId() != null) {
            return new ModelAndView("redirect:/tests/{id}", "id", resolved.redirectToId());
        }
        PageModel detail = Objects.requireNonNull(resolved.page(), "page");
        return pages.page("tests-case", caseDetail(id, detail, limit, cursor, back, from));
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
