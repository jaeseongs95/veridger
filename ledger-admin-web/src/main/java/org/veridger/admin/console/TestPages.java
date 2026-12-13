// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.console.TestsController.CasesFilter;
import org.veridger.admin.console.TestsController.PlansFilter;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.admin.console.TestsController.RunsFilter;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.TestScreens.CaseItemView;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestScreens.PlansView;
import org.veridger.application.admin.TestScreens.RunItemView;
import org.veridger.application.admin.TestScreens.WaiverDecisionOutcome;
import org.veridger.application.read.Page;

/**
 * Presentation model builders and badge-class mappings for the "Tests & Verifications" test screens. Calls no
 * application service.
 */
@Component("testPages")
public class TestPages {

    private static final String CASES = "/tests";
    private static final String PLANS = "/tests/plans";
    private static final String RUNS = "/tests/runs";

    private static final Map<String, String> BADGES = Map.ofEntries(
            Map.entry("PASS", "badge-PASS"),
            Map.entry("MET", "badge-PASS"),
            Map.entry("PUBLISHED", "badge-PASS"),
            Map.entry("ACTIVE", "badge-PASS"),
            Map.entry("ENABLED", "badge-PASS"),
            Map.entry("ADDED", "badge-PASS"),
            Map.entry("APPROVED", "badge-APPROVED"),
            Map.entry("WAIVED", "badge-APPROVED"),
            Map.entry("RENAMED_TO", "badge-APPROVED"),
            Map.entry("LOCAL", "badge-APPROVED"),
            Map.entry("OAUTH", "badge-APPROVED"),
            Map.entry("CI", "badge-APPROVED"),
            Map.entry("HELD", "badge-PENDING"),
            Map.entry("REQUESTED", "badge-PENDING"),
            Map.entry("OPEN", "badge-PENDING"),
            Map.entry("SEALED", "badge-PENDING"),
            Map.entry("STAGING", "badge-PENDING"),
            Map.entry("NOT_RUN", "badge-PENDING"),
            Map.entry("SKIP", "badge-PENDING"),
            Map.entry("UNSTABLE", "badge-PENDING"),
            Map.entry("DISABLED", "badge-PENDING"),
            Map.entry("RENAMED_FROM", "badge-PENDING"),
            Map.entry("FAIL", "badge-FAIL"),
            Map.entry("ERROR", "badge-FAIL"),
            Map.entry("FAILED", "badge-FAIL"),
            Map.entry("FAILED_IMPORT", "badge-FAIL"),
            Map.entry("REMOVED", "badge-FAIL"),
            Map.entry("ABANDONED", "badge-CANCELLED"),
            Map.entry("REJECTED", "badge-CANCELLED"),
            Map.entry("EXPIRED", "badge-CANCELLED"),
            Map.entry("WITHDRAWN", "badge-CANCELLED"),
            Map.entry("RETIRED", "badge-CANCELLED"),
            Map.entry("PURGED", "badge-CANCELLED"));

    private final Links links;

    public TestPages(Links links) {
        this.links = links;
    }

    /** Maps a test state/outcome/standing/change token onto an existing {@code admin.css} badge modifier class. */
    public String badgeClass(String value) {
        if (!StringUtils.hasText(value)) {
            return "badge badge-neutral";
        }
        return "badge " + BADGES.getOrDefault(value, "badge-neutral");
    }

    PageModel cases(CasesFilter filter, ListView<CaseItemView> view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        model.put("page", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", hasAny(filter.q(), filter.state(), filter.framework()));
        model.put("resetHref", links.projectHref(CASES, selected));
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("q", filter.q());
        filters.put("state", filter.state());
        filters.put("framework", filter.framework());
        model.put("paging", Paging.of(CASES, filters, filter.limit(), filter.cursor(), filter.back(),
                view.page().nextCursor()));
        model.put("listHref", Paging.currentHref(CASES, filters, filter.limit(), filter.cursor(), filter.back()));
        return new PageModel(model, view.sessions());
    }

    PageModel caseDetail(String id, PageModel page, Integer limit, String cursor, String back, String from) {
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("testsNavProject") instanceof String p ? p : null;
        model.put("backHref", ListPages.isListOf(CASES, from) ? from : links.projectHref(CASES, project));
        model.put("sizes", Paging.SIZES);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("from", ListPages.isListOf(CASES, from) ? from : null);
        String path = UriComponentsBuilder.fromPath("/tests/{id}").encode().buildAndExpand(id).toUriString();
        model.put("paging", Paging.of(path, filters, limit, cursor, back, nextCursor));
        return new PageModel(model, page.sessions());
    }

    PageModel plans(PlansFilter filter, PlansView view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        model.put("revisionsPage", view.revisions());
        model.put("waiversPage", view.waivers());
        String selected = view.choice().selected();
        model.put("hasFilters", hasAny(filter.milestoneId(), filter.revState(), filter.waiverState()));
        model.put("resetHref", links.projectHref(PLANS, selected));

        Map<String, String> revFilters = new LinkedHashMap<>();
        revFilters.put("project", selected);
        revFilters.put("milestoneId", filter.milestoneId());
        revFilters.put("revState", filter.revState());
        revFilters.put("waiverState", filter.waiverState());
        revFilters.put("waiverCursor", filter.waiverCursor());
        revFilters.put("waiverBack", filter.waiverBack());
        model.put("revPaging", Paging.of(PLANS, revFilters, "revCursor", "revBack", filter.limit(),
                filter.revCursor(), filter.revBack(), view.revisions().nextCursor()));

        Map<String, String> waiverFilters = new LinkedHashMap<>();
        waiverFilters.put("project", selected);
        waiverFilters.put("milestoneId", filter.milestoneId());
        waiverFilters.put("revState", filter.revState());
        waiverFilters.put("waiverState", filter.waiverState());
        waiverFilters.put("revCursor", filter.revCursor());
        waiverFilters.put("revBack", filter.revBack());
        model.put("waiverPaging", Paging.of(PLANS, waiverFilters, "waiverCursor", "waiverBack", filter.limit(),
                filter.waiverCursor(), filter.waiverBack(), view.waivers().nextCursor()));

        Map<String, String> currentFilters = new LinkedHashMap<>();
        currentFilters.put("project", selected);
        currentFilters.put("milestoneId", filter.milestoneId());
        currentFilters.put("revState", filter.revState());
        currentFilters.put("waiverState", filter.waiverState());
        model.put("listHref", Paging.firstHref(PLANS, currentFilters, filter.limit()));
        return new PageModel(model, view.sessions());
    }

    PageModel revision(String id, PageModel page, Integer limit, String cursor, String back, String from) {
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("projectId") instanceof String p ? p : null;
        model.put("backHref", ListPages.isListOf(PLANS, from) ? from : links.projectHref(PLANS, project));
        model.put("sizes", Paging.SIZES);
        String nextCursor = nextCursorOf(page.attributes().get("diffsPage"));
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("from", ListPages.isListOf(PLANS, from) ? from : null);
        String path = UriComponentsBuilder.fromPath("/tests/revisions/{id}").encode().buildAndExpand(id).toUriString();
        model.put("paging", Paging.of(path, filters, limit, cursor, back, nextCursor));
        return new PageModel(model, page.sessions());
    }

    PageModel runs(RunsFilter filter, ListView<RunItemView> view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        model.put("page", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", hasAny(filter.milestoneId(), filter.state(), filter.source()));
        model.put("resetHref", links.projectHref(RUNS, selected));
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("state", filter.state());
        filters.put("source", filter.source());
        model.put("paging", Paging.of(RUNS, filters, filter.limit(), filter.cursor(), filter.back(),
                view.page().nextCursor()));
        model.put("listHref", Paging.currentHref(RUNS, filters, filter.limit(), filter.cursor(), filter.back()));
        return new PageModel(model, view.sessions());
    }

    PageModel runDetail(String id, RunResultsFilter filter, PageModel page) {
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
        String project = page.attributes().get("projectId") instanceof String p ? p : null;
        String from = filter.from();
        model.put("backHref", ListPages.isListOf(RUNS, from) ? from : links.projectHref(RUNS, project));
        model.put("sizes", Paging.SIZES);
        boolean unmetOnly = Boolean.TRUE.equals(filter.unmetOnly());
        model.put("hasFilters", unmetOnly || hasAny(filter.outcome(), filter.q()));
        String path = UriComponentsBuilder.fromPath("/tests/runs/{id}").encode().buildAndExpand(id).toUriString();
        model.put("resetHref", path);
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("unmetOnly", unmetOnly ? "true" : null);
        filters.put("outcome", filter.outcome());
        filters.put("q", filter.q());
        filters.put("from", ListPages.isListOf(RUNS, from) ? from : null);
        String nextCursor = nextCursorOf(page.attributes().get("resultsPage"));
        model.put("paging", Paging.of(path, filters, filter.limit(), filter.cursor(), filter.back(), nextCursor));
        return new PageModel(model, page.sessions());
    }

    String planDecisionFlashKey(String decision) {
        return Objects.equals("PUBLISHED", decision) ? "tests.plans.published" : "tests.plans.abandoned";
    }

    String waiverDecisionFlashKey(String decision) {
        return Objects.equals("APPROVED", decision) ? "tests.waivers.approved" : "tests.waivers.rejected";
    }

    String plansRedirect(WaiverDecisionOutcome outcome) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(PLANS);
        if (StringUtils.hasText(outcome.projectId())) {
            uri.queryParam("project", outcome.projectId());
        }
        if (StringUtils.hasText(outcome.milestoneId())) {
            uri.queryParam("milestoneId", outcome.milestoneId());
        }
        return "redirect:" + uri.build().encode().toUriString() + "#waivers-section";
    }

    private static String nextCursorOf(Object pageObj) {
        if (pageObj instanceof Page<?> p) {
            return p.nextCursor();
        }
        return null;
    }

    private static boolean hasAny(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return true;
            }
        }
        return false;
    }
}
