// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.console.TestsController.CasesFilter;
import org.veridger.admin.console.TestsController.RunResultsFilter;
import org.veridger.admin.console.TestsController.RunsFilter;
import org.veridger.admin.console.TestsController.WaiversFilter;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.TestScreens.CaseDetailResult;
import org.veridger.application.admin.TestScreens.CaseItemView;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestScreens.RunItemView;
import org.veridger.application.admin.TestScreens.WaiverItemView;
import org.veridger.application.read.Page;

/**
 * Presentation model builders and badge-class mappings for the "Tests & Verifications" test screens. Calls no
 * application service.
 */
@Component("testPages")
public class TestPages {

    private static final String CASES = "/tests";
    private static final String WAIVERS = "/tests/waivers";
    private static final String RUNS = "/tests/runs";
    private static final int PURPOSE_PREVIEW_MAX = 80;

    private static final Map<String, String> BADGES = Map.ofEntries(
            Map.entry("PASS", "badge-PASS"),
            Map.entry("MET", "badge-PASS"),
            Map.entry("PUBLISHED", "badge-PASS"),
            Map.entry("ACTIVE", "badge-PASS"),
            Map.entry("ENABLED", "badge-PASS"),
            Map.entry("APPROVED", "badge-APPROVED"),
            Map.entry("WAIVED", "badge-APPROVED"),
            Map.entry("LOCAL", "badge-APPROVED"),
            Map.entry("OAUTH", "badge-APPROVED"),
            Map.entry("CI", "badge-APPROVED"),
            Map.entry("P1", "badge-P1"),
            Map.entry("P2", "badge-P2"),
            Map.entry("P3", "badge-P3"),
            Map.entry("REQUESTED", "badge-PENDING"),
            Map.entry("OPEN", "badge-PENDING"),
            Map.entry("SEALED", "badge-PENDING"),
            Map.entry("NOT_RUN", "badge-PENDING"),
            Map.entry("SKIP", "badge-PENDING"),
            Map.entry("UNSTABLE", "badge-PENDING"),
            Map.entry("DISABLED", "badge-PENDING"),
            Map.entry("FAIL", "badge-FAIL"),
            Map.entry("ERROR", "badge-FAIL"),
            Map.entry("FAILED", "badge-FAIL"),
            Map.entry("FAILED_IMPORT", "badge-FAIL"),
            Map.entry("REJECTED", "badge-CANCELLED"),
            Map.entry("EXPIRED", "badge-CANCELLED"),
            Map.entry("WITHDRAWN", "badge-CANCELLED"),
            Map.entry("RETIRED", "badge-CANCELLED"),
            Map.entry("PURGED", "badge-CANCELLED"));

    private final Links links;

    public TestPages(Links links) {
        this.links = links;
    }

    /** Maps a test state/outcome/standing/priority token onto an existing badge modifier class. */
    public String badgeClass(String value) {
        if (!StringUtils.hasText(value)) {
            return "badge badge-neutral";
        }
        return "badge " + BADGES.getOrDefault(value, "badge-neutral");
    }

    /** Single-line plain-text preview (Markdown syntax stripped) clipped to 80 code points for table cells. */
    public String textPreview(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String plain = raw
                .replaceAll("(?m)^\\s{0,3}#{1,6}\\s+", "")
                .replaceAll("(?m)^\\s{0,3}>\\s?", "")
                .replaceAll("(?m)^\\s{0,3}(?:[-*+]|\\d+\\.)\\s+", "")
                .replaceAll("!\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
                .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("`{1,3}([^`]+)`{1,3}", "$1")
                .replaceAll("(\\*\\*|__|~~)([^*_~]+)\\1", "$2")
                .replaceAll("(?<!\\w)[*_]([^*_]+)[*_](?!\\w)", "$1");
        String collapsed = plain.replaceAll("\\s+", " ").strip();
        if (collapsed.isEmpty()) {
            collapsed = raw.replaceAll("\\s+", " ").strip();
        }
        if (collapsed.codePointCount(0, collapsed.length()) <= PURPOSE_PREVIEW_MAX) {
            return collapsed;
        }
        int end = collapsed.offsetByCodePoints(0, PURPOSE_PREVIEW_MAX);
        return collapsed.substring(0, end) + "…";
    }

    PageModel cases(CasesFilter filter, ListView<CaseItemView> view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("filter", filter);
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        model.put("page", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", hasAny(filter.milestoneId(), filter.kind(), filter.state(), filter.priority(),
                filter.framework(), filter.q()));
        model.put("resetHref", links.projectHref(CASES, selected));
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("kind", filter.kind());
        filters.put("state", filter.state());
        filters.put("priority", filter.priority());
        filters.put("framework", filter.framework());
        filters.put("q", filter.q());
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

    PageModel waivers(WaiversFilter filter, ListView<WaiverItemView> view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("filter", filter);
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        model.put("waiversPage", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", hasAny(filter.milestoneId(), filter.waiverState()));
        model.put("resetHref", links.projectHref(WAIVERS, selected));

        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("waiverState", filter.waiverState());
        model.put("waiverPaging", Paging.of(WAIVERS, filters, "waiverCursor", "waiverBack", filter.limit(),
                filter.waiverCursor(), filter.waiverBack(), view.page().nextCursor()));
        model.put("listHref", Paging.firstHref(WAIVERS, filters, filter.limit()));
        return new PageModel(model, view.sessions());
    }

    PageModel runs(RunsFilter filter, ListView<RunItemView> view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("filter", filter);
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

    String caseDetailView(String id, CaseDetailResult resolved, Integer limit, String cursor, String back, String from,
            Model model, RedirectAttributes redirect, Pages pages) {
        if (resolved.redirectToId() != null) {
            redirect.addAttribute("id", resolved.redirectToId());
            return "redirect:/tests/{id}";
        }
        pages.fill(model, caseDetail(id, resolved.page(), limit, cursor, back, from));
        return "tests-case";
    }

    String caseMilestoneFlashKey(boolean remove) {
        return remove ? "tests.cases.milestoneUnlinked" : "tests.cases.milestoneLinked";
    }

    String waiverDecisionFlashKey(String decision) {
        return Objects.equals("APPROVED", decision) ? "tests.waivers.approved" : "tests.waivers.rejected";
    }

    String waiversRedirect(String projectId, String milestoneId, boolean anchorWaivers) {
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
