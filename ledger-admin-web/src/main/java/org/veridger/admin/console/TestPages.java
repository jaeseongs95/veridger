// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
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
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;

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
        for (TestCasePriority v : TestCasePriority.values()) {
            put(out, v, switch (v) {
                case P1 -> "badge-P1";
                case P2 -> "badge-P2";
                case P3 -> "badge-P3";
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
        String collapsed = withoutMarkdown(raw);
        if (collapsed.codePointCount(0, collapsed.length()) <= PURPOSE_PREVIEW_MAX) {
            return collapsed;
        }
        int end = collapsed.offsetByCodePoints(0, PURPOSE_PREVIEW_MAX);
        return collapsed.substring(0, end) + "…";
    }

    /** {@code raw} on one line without its Markdown syntax; {@code raw} on one line when nothing is left without it. */
    private static String withoutMarkdown(String raw) {
        String plain = stripSingleMarkers(stripDoubleMarkers(stripCodeSpans(stripImagesAndLinks(
                stripLinePrefixes(raw)))));
        String collapsed = collapseWhitespace(plain);
        return collapsed.isEmpty() ? collapseWhitespace(raw) : collapsed;
    }

    /** Strips leading heading, blockquote, and list markers on each line in linear time. */
    private static String stripLinePrefixes(String raw) {
        int n = raw.length();
        StringBuilder out = new StringBuilder(n);
        int pos = 0;
        while (pos < n) {
            int lineEnd = pos;
            while (lineEnd < n && raw.charAt(lineEnd) != '\n' && raw.charAt(lineEnd) != '\r') {
                lineEnd++;
            }
            int start = skipHeadingPrefix(raw, pos, lineEnd);
            start = skipBlockquotePrefix(raw, start, lineEnd);
            start = skipListPrefix(raw, start, lineEnd);
            out.append(raw, start, lineEnd);
            if (lineEnd < n) {
                out.append(' ');
                if (raw.charAt(lineEnd) == '\r' && lineEnd + 1 < n && raw.charAt(lineEnd + 1) == '\n') {
                    pos = lineEnd + 2;
                } else {
                    pos = lineEnd + 1;
                }
            } else {
                pos = lineEnd;
            }
        }
        return out.toString();
    }

    private static int skipLeadingSpaces(String text, int start, int end) {
        int i = start;
        int max = Math.min(end, start + 3);
        while (i < max && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipHeadingPrefix(String text, int start, int end) {
        int i = skipLeadingSpaces(text, start, end);
        int hashes = 0;
        while (i + hashes < end && text.charAt(i + hashes) == '#') {
            hashes++;
        }
        if (hashes == 0 || hashes > 6) {
            return start;
        }
        int after = i + hashes;
        int spaces = after;
        while (spaces < end && Character.isWhitespace(text.charAt(spaces))) {
            spaces++;
        }
        return spaces > after ? spaces : start;
    }

    private static int skipBlockquotePrefix(String text, int start, int end) {
        int i = skipLeadingSpaces(text, start, end);
        if (i >= end || text.charAt(i) != '>') {
            return start;
        }
        int after = i + 1;
        return after < end && Character.isWhitespace(text.charAt(after)) ? after + 1 : after;
    }

    private static int skipListPrefix(String text, int start, int end) {
        int i = skipLeadingSpaces(text, start, end);
        if (i >= end) {
            return start;
        }
        char c = text.charAt(i);
        int after;
        if (c == '-' || c == '*' || c == '+') {
            after = i + 1;
        } else if (c >= '0' && c <= '9') {
            int digits = i;
            while (digits < end && text.charAt(digits) >= '0' && text.charAt(digits) <= '9') {
                digits++;
            }
            if (digits >= end || text.charAt(digits) != '.') {
                return start;
            }
            after = digits + 1;
        } else {
            return start;
        }
        int spaces = after;
        while (spaces < end && Character.isWhitespace(text.charAt(spaces))) {
            spaces++;
        }
        return spaces > after ? spaces : start;
    }

    /** Replaces inline images {@code ![alt](url)} and links {@code [text](url)} with their visible text in linear time. */
    private static String stripImagesAndLinks(String text) {
        int n = text.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            boolean image = c == '!' && i + 1 < n && text.charAt(i + 1) == '[';
            if (!image && c != '[') {
                out.append(c);
                i++;
                continue;
            }
            int labelStart = image ? i + 2 : i + 1;
            int closeBracket = text.indexOf(']', labelStart);
            if (closeBracket == -1) {
                out.append(text, i, n);
                break;
            }
            boolean hasLabel = image || closeBracket > labelStart;
            if (hasLabel && closeBracket + 1 < n && text.charAt(closeBracket + 1) == '(') {
                int closeParen = text.indexOf(')', closeBracket + 2);
                if (closeParen == -1) {
                    out.append(text, i, n);
                    break;
                }
                out.append(text, labelStart, closeBracket);
                i = closeParen + 1;
            } else {
                // Any bracket inside [labelStart, closeBracket) shares this unmatched ']', so skipping past it stays O(n).
                out.append(text, i, closeBracket + 1);
                i = closeBracket + 1;
            }
        }
        return out.toString();
    }

    /** Strips inline code backticks (1 to 3) around non-backtick text in linear time. */
    private static String stripCodeSpans(String text) {
        int n = text.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            if (text.charAt(i) != '`') {
                out.append(text.charAt(i));
                i++;
                continue;
            }
            int openEnd = i;
            while (openEnd < n && text.charAt(openEnd) == '`') {
                openEnd++;
            }
            int openLen = openEnd - i;
            if (openLen > 3 || openEnd >= n) {
                out.append(text, i, openEnd);
                i = openEnd;
                continue;
            }
            int closeStart = text.indexOf('`', openEnd);
            if (closeStart == -1) {
                out.append(text, i, n);
                break;
            }
            int closeEnd = closeStart;
            while (closeEnd < n && text.charAt(closeEnd) == '`') {
                closeEnd++;
            }
            if (closeEnd - closeStart <= 3) {
                out.append(text, openEnd, closeStart);
            } else {
                out.append(text, i, closeEnd);
            }
            i = closeEnd;
        }
        return out.toString();
    }

    /** Strips {@code **...**}, {@code __...__}, and {@code ~~...~~} spans without nested marker chars in linear time. */
    private static String stripDoubleMarkers(String text) {
        int n = text.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (!isDoubleMarker(c) || i + 1 >= n || text.charAt(i + 1) != c) {
                out.append(c);
                i++;
                continue;
            }
            int bodyStart = i + 2;
            int end = bodyStart;
            while (end < n && !isDoubleMarker(text.charAt(end))) {
                end++;
            }
            if (end > bodyStart && end + 1 < n && text.charAt(end) == c && text.charAt(end + 1) == c) {
                out.append(text, bodyStart, end);
                i = end + 2;
            } else {
                out.append(text, i, end);
                i = end;
            }
        }
        return out.toString();
    }

    /** Strips {@code *...*} and {@code _..._} emphasis when not adjacent to word characters, in linear time. */
    private static String stripSingleMarkers(String text) {
        int n = text.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            boolean prevWord = i > 0 && isWordChar(text.charAt(i - 1));
            if ((c != '*' && c != '_') || prevWord || i + 1 >= n) {
                out.append(c);
                i++;
                continue;
            }
            int bodyStart = i + 1;
            int end = bodyStart;
            while (end < n && text.charAt(end) != '*' && text.charAt(end) != '_') {
                end++;
            }
            boolean nextWord = end + 1 < n && isWordChar(text.charAt(end + 1));
            if (end > bodyStart && end < n && text.charAt(end) == c && !nextWord) {
                out.append(text, bodyStart, end);
                i = end + 1;
            } else {
                out.append(text, i, end);
                i = end;
            }
        }
        return out.toString();
    }

    private static boolean isDoubleMarker(char c) {
        return c == '*' || c == '_' || c == '~';
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static String collapseWhitespace(String text) {
        int n = text.length();
        StringBuilder out = new StringBuilder(n);
        boolean inSpace = true;
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                inSpace = true;
            } else {
                if (inSpace && !out.isEmpty()) {
                    out.append(' ');
                }
                out.append(c);
                inSpace = false;
            }
        }
        return out.toString();
    }

    /** The model that every test list starts from: the data of the screen, its filter, project choice and page sizes. */
    private static Map<String, Object> listModel(Object filter, ListView<?> view) {
        Map<String, Object> model = new LinkedHashMap<>(view.data());
        model.put("filter", filter);
        model.put("choice", view.choice());
        model.put("testsEnabled", view.testsEnabled());
        model.put("sizes", Paging.SIZES);
        return model;
    }

    PageModel cases(CasesFilter filter, ListView<CaseItemView> view) {
        Map<String, Object> model = listModel(filter, view);
        model.put("page", view.page());
        String selected = view.choice().selected();
        model.put("hasFilters", ListPages.hasAny(filter.milestoneId(), filter.kind(), filter.state(), filter.priority(),
                filter.framework(), filter.q()));
        model.put("resetHref", links.projectHref(CASES, selected));
        Map<String, @Nullable String> filters = new LinkedHashMap<>();
        filters.put("project", selected);
        filters.put("milestoneId", filter.milestoneId());
        filters.put("kind", filter.kind());
        filters.put("state", filter.state());
        filters.put("priority", filter.priority());
        filters.put("framework", filter.framework());
        filters.put("q", filter.q());
        Paging.putLinks(model, CASES, filters, filter.limit(), filter.cursor(), filter.back(), view.page().nextCursor());
        return new PageModel(model, view.sessions());
    }

    PageModel caseDetail(String id, PageModel page, @Nullable Integer limit, @Nullable String cursor, @Nullable String back,
            @Nullable String from) {
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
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

    PageModel waivers(WaiversFilter filter, ListView<WaiverItemView> view) {
        Map<String, Object> model = listModel(filter, view);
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
        Map<String, Object> model = listModel(filter, view);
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
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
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

    String caseDetailView(String id, CaseDetailResult resolved, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back, @Nullable String from,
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
