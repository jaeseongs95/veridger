// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.console.TestsController.CasesFilter;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.admin.console.TestsController.RunsFilter;
import org.veridger.admin.console.TestsController.TagsFilter;
import org.veridger.admin.console.TestsController.WaiversFilter;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.TestScreens.CaseDetailResult;
import org.veridger.application.admin.TestScreens.CaseItemView;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestScreens.RunItemView;
import org.veridger.application.admin.TestScreens.TagView;
import org.veridger.application.admin.TestScreens.WaiverItemView;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.TestWaiverState;

/**
 * Presentation model builders and badge-class mappings for the "Tests & Verifications" test screens. Calls no
 * application service.
 */
@Component("testPages")
public class TestPages {

    private static final String CASES = "/tests";
    static final String TAGS_PATH = "/tests/tags";
    private static final String WAIVERS = "/tests/waivers";
    private static final String RUNS = "/tests/runs";
    private static final int PURPOSE_PREVIEW_MAX = 80;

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
        for (TestStanding v : TestStanding.values()) {
            put(out, v, switch (v) {
                case MET -> "badge-PASS";
                case WAIVED -> "badge-APPROVED";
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
        for (TestWaiverState v : TestWaiverState.values()) {
            put(out, v, switch (v) {
                case APPROVED -> "badge-APPROVED";
                case REQUESTED -> "badge-PENDING";
                case REJECTED, EXPIRED, WITHDRAWN -> "badge-CANCELLED";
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

    public TestPages(Links links) {
        this.links = links;
    }

    /** Maps a test state/outcome/standing/priority token onto an existing badge modifier class. */
    public String badgeClass(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "badge badge-neutral";
        }
        return "badge " + BADGES.getOrDefault(value, "badge-neutral");
    }

    /** Single-line plain-text preview (Markdown syntax stripped) clipped to 80 code points for table cells. */
    public String textPreview(@Nullable String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String collapsed = SafeMarkdown.plainText(raw);
        if (collapsed.codePointCount(0, collapsed.length()) <= PURPOSE_PREVIEW_MAX) {
            return collapsed;
        }
        int end = collapsed.offsetByCodePoints(0, PURPOSE_PREVIEW_MAX);
        return collapsed.substring(0, end) + "…";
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
        boolean withoutTest = Boolean.TRUE.equals(filter.withoutTest());
        model.put("hasFilters", withoutTest || ListPages.hasAny(filter.milestoneId(), filter.kind(), filter.state(),
                filter.priority(), filter.q()));
        model.put("resetHref", links.projectHref(CASES, selected));
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("kind", filter.kind());
        filters.put("state", filter.state());
        filters.put("priority", filter.priority());
        filters.put("withoutTest", withoutTest ? "true" : null);
        filters.put("q", filter.q());
        Paging.putLinks(model, CASES, filters, filter.limit(), filter.cursor(), filter.back(), view.page().nextCursor());
        return new PageModel(model, view.sessions());
    }

    PageModel caseDetail(String id, PageModel page, @Nullable Integer limit, @Nullable String cursor, @Nullable String back,
            @Nullable String from) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("testsNavProject") instanceof String p ? p : null;
        model.put("backHref", ListPages.isListOf(CASES, from) ? from : links.projectHref(CASES, project));
        model.put("sizes", Paging.SIZES);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("from", ListPages.isListOf(CASES, from) ? from : null);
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

    PageModel tags(TagsFilter filter, ListView<TagView> view) {
        Map<String, @Nullable Object> model = listModel(filter, view);
        model.put("page", view.page());
        Paging.putLinks(model, TAGS_PATH, tagsParameters(view.choice().selected()), filter.limit(), filter.cursor(), filter.back(),
                view.page().nextCursor());
        return new PageModel(model, view.sessions());
    }

    /** The address of a page of the tags. */
    String tagsHref(TagsFilter filter) {
        return Paging.currentHref(TAGS_PATH, tagsParameters(filter.project()), filter.limit(), filter.cursor(), filter.back());
    }

    private static Map<String, @Nullable String> tagsParameters(@Nullable String project) {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        return parameters;
    }

    String tagStateFlashKey(TestTagState state) {
        return switch (state) {
            case ACTIVE -> "tests.tags.restored";
            case RETIRED -> "tests.tags.retired";
        };
    }

    PageModel waivers(WaiversFilter filter, ListView<WaiverItemView> view) {
        Map<String, @Nullable Object> model = listModel(filter, view);
        model.put("waiversPage", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", ListPages.hasAny(filter.milestoneId(), filter.waiverState()));
        model.put("resetHref", links.projectHref(WAIVERS, selected));

        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("waiverState", filter.waiverState());
        model.put("waiverPaging", Paging.of(WAIVERS, filters, "waiverCursor", "waiverBack", filter.limit(),
                filter.waiverCursor(), filter.waiverBack(), view.page().nextCursor()));
        model.put("listHref", Paging.firstHref(WAIVERS, filters, filter.limit()));
        return new PageModel(model, view.sessions());
    }

    PageModel runs(RunsFilter filter, ListView<RunItemView> view) {
        Map<String, @Nullable Object> model = listModel(filter, view);
        model.put("page", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", ListPages.hasAny(filter.milestoneId(), filter.state(), filter.source()));
        model.put("resetHref", links.projectHref(RUNS, selected));
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("state", filter.state());
        filters.put("source", filter.source());
        Paging.putLinks(model, RUNS, filters, filter.limit(), filter.cursor(), filter.back(), view.page().nextCursor());
        return new PageModel(model, view.sessions());
    }

    PageModel runDetail(String id, RunResultsFilter filter, PageModel page) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("projectId") instanceof String p ? p : null;
        String from = filter.from();
        model.put("backHref", ListPages.isListOf(RUNS, from) ? from : links.projectHref(RUNS, project));
        model.put("sizes", Paging.SIZES);
        boolean unmetOnly = Boolean.TRUE.equals(filter.unmetOnly());
        model.put("hasFilters", unmetOnly || ListPages.hasAny(filter.outcome(), filter.q()));
        String path = UriComponentsBuilder.fromPath("/tests/runs/{id}").encode().buildAndExpand(id).toUriString();
        model.put("resetHref", path);
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("unmetOnly", unmetOnly ? "true" : null);
        filters.put("outcome", filter.outcome());
        filters.put("q", filter.q());
        filters.put("from", ListPages.isListOf(RUNS, from) ? from : null);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        model.put("paging", Paging.of(path, filters, filter.limit(), filter.cursor(), filter.back(), nextCursor));
        return new PageModel(model, page.sessions());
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

    String waiverDecisionFlashKey(String decision) {
        return Objects.equals("APPROVED", decision) ? "tests.waivers.approved" : "tests.waivers.rejected";
    }

    String waiversRedirect(@Nullable String projectId, @Nullable String milestoneId, boolean anchorWaivers) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(WAIVERS);
        Map<String, String> vars = new LinkedHashMap<>();
        if (StringUtils.hasText(projectId)) {
            uri.queryParam("project", "{project}");
            vars.put("project", projectId);
        }
        if (StringUtils.hasText(milestoneId)) {
            uri.queryParam("milestoneId", "{milestoneId}");
            vars.put("milestoneId", milestoneId);
        }
        if (anchorWaivers) {
            uri.fragment("waivers-section");
        }
        return "redirect:" + uri.encode().buildAndExpand(vars).toUriString();
    }

    private static @Nullable String nextCursorOf(@Nullable Object pageObj) {
        if (pageObj instanceof Page<?> p) {
            return p.nextCursor();
        }
        return null;
    }

}
