// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.Code;
import org.commonmark.node.CustomNode;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;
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
    private static final List<Extension> EXTENSIONS = List.of(
            TablesExtension.create(),
            StrikethroughExtension.builder().requireTwoTildes(true).build(),
            TaskListItemsExtension.create());
    private static final List<Extension> NON_TABLE_EXTENSIONS = List.of(
            StrikethroughExtension.builder().requireTwoTildes(true).build(),
            TaskListItemsExtension.create());
    private static final Parser MARKDOWN_PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final Parser NO_TABLES_PARSER = Parser.builder().extensions(NON_TABLE_EXTENSIONS).build();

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

    /**
     * Extracts single-line plain text from {@code raw} via the CommonMark AST (falling back to collapsed raw text when
     * input exceeds the safe parser budget or contains only formatting syntax).
     */
    private static String withoutMarkdown(String raw) {
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.length() > SafeMarkdown.MAX_INPUT_CHARS) {
            return collapseWhitespace(normalized.substring(0, SafeMarkdown.MAX_INPUT_CHARS));
        }
        Parser parser = SafeMarkdown.exceedsTableCellBudget(normalized) ? NO_TABLES_PARSER : MARKDOWN_PARSER;
        Node document = parser.parse(normalized);
        StringBuilder out = new StringBuilder(normalized.length());
        document.accept(new PlainTextVisitor(out));
        String collapsed = collapseWhitespace(out.toString());
        return collapsed.isEmpty() ? collapseWhitespace(raw) : collapsed;
    }

    private static final class PlainTextVisitor extends AbstractVisitor {

        private final StringBuilder out;

        PlainTextVisitor(StringBuilder out) {
            this.out = out;
        }

        @Override
        public void visit(Text text) {
            out.append(text.getLiteral());
        }

        @Override
        public void visit(Code code) {
            out.append(code.getLiteral());
        }

        @Override
        public void visit(FencedCodeBlock fencedCodeBlock) {
            out.append(fencedCodeBlock.getLiteral()).append(' ');
        }

        @Override
        public void visit(IndentedCodeBlock indentedCodeBlock) {
            out.append(indentedCodeBlock.getLiteral()).append(' ');
        }

        @Override
        public void visit(HtmlInline htmlInline) {
            out.append(htmlInline.getLiteral());
        }

        @Override
        public void visit(HtmlBlock htmlBlock) {
            out.append(htmlBlock.getLiteral()).append(' ');
        }

        @Override
        public void visit(SoftLineBreak softLineBreak) {
            out.append(' ');
        }

        @Override
        public void visit(HardLineBreak hardLineBreak) {
            out.append(' ');
        }

        @Override
        public void visit(ThematicBreak thematicBreak) {
            out.append(' ');
        }

        @Override
        public void visit(Image image) {
            int before = out.length();
            visitChildren(image);
            if (out.substring(before).isBlank() && StringUtils.hasText(image.getTitle())) {
                out.append(image.getTitle().strip());
            }
        }

        @Override
        public void visit(Heading heading) {
            visitChildren(heading);
            out.append(' ');
        }

        @Override
        public void visit(Paragraph paragraph) {
            visitChildren(paragraph);
            out.append(' ');
        }

        @Override
        public void visit(BlockQuote blockQuote) {
            visitChildren(blockQuote);
            out.append(' ');
        }

        @Override
        public void visit(ListItem listItem) {
            visitChildren(listItem);
            out.append(' ');
        }

        @Override
        public void visit(CustomNode customNode) {
            visitChildren(customNode);
            if (customNode instanceof TableRow || customNode instanceof TableCell) {
                out.append(' ');
            }
        }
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

    String caseDetailView(String id, CaseDetailResult resolved, @Nullable Integer limit, @Nullable String cursor,
            @Nullable String back, @Nullable String from,
            Model model, RedirectAttributes redirect, Pages pages) {
        if (resolved.redirectToId() != null) {
            redirect.addAttribute("id", resolved.redirectToId());
            return "redirect:/tests/{id}";
        }
        PageModel detail = Objects.requireNonNull(resolved.page(), "page");
        pages.fill(model, caseDetail(id, detail, limit, cursor, back, from));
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
