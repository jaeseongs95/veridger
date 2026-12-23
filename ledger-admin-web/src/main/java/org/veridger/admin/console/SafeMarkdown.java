// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.io.Serial;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.stream.IntStream;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Heading;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.AttributeProvider;
import org.commonmark.renderer.html.HtmlNodeRendererContext;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.html.HtmlWriter;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.veridger.domain.value.VisibleText;

/**
 * Safe server-side CommonMark (GFM) renderer exposed to Thymeleaf via model attribute {@code markdown}
 * ({@code th:utext="${markdown.render(text)}"}).
 *
 * <p>Security and CSP invariants:
 * <ol>
 *   <li>Raw HTML is always escaped ({@code escapeHtml(true)}): no raw HTML tags pass through.</li>
 *   <li>Link destinations are whitelisted to {@code http://}, {@code https://}, or safe single-slash relative paths
 *       ({@code /...}, never {@code //...} or control chars); disallowed links render as plain text.</li>
 *   <li>External {@code http(s)://} links always receive {@code rel="noopener noreferrer"}.</li>
 *   <li>Markdown images never emit {@code <img>} tags or clickable tracker links (preventing remote tracking and CSP
 *       {@code img-src} violations); they fall back to escaped plain alt text only.</li>
 *   <li>Inline {@code style} attributes are stripped on every element (strict CSP {@code style-src 'self'}); GFM table
 *       alignment becomes {@code data-align} with one of three fixed values ({@code left}, {@code center}, {@code right}).</li>
 *   <li>Headings are offset by +2 levels ({@code #} becomes {@code <h3>}, {@code <h6>} is the deepest) to preserve card {@code <h2>}
 *       accessibility hierarchy, or below a deeper section heading ({@link #renderBelow}), and GFM tables are wrapped in
 *       {@code <div class="md-table-wrap">}.</li>
 *   <li>Single newlines render as {@code <br />\n} so existing plain-text records retain line breaks cleanly.</li>
 * </ol>
 */
@Component("markdown")
public class SafeMarkdown {

    private static final Logger LOG = LoggerFactory.getLogger(SafeMarkdown.class);

    /** Maximum raw input length accepted by the full Markdown parser before falling back to escaped plain text. */
    static final int MAX_INPUT_CHARS = 65_536;

    /** Maximum estimated GFM table cells across a single document before disabling GFM table expansion. */
    static final int MAX_TABLE_CELLS = 2_000;

    /** Hard ceiling on rendered HTML output characters for a single Markdown field. */
    static final int MAX_OUTPUT_CHARS = 131_072;

    /** The indentation from which a mark at the start of a line is text and starts no block. */
    private static final int CODE_INDENT = 4;

    /** Minimum output budget granted to short inputs (so normal tags/links never hit the multiplier cap). */
    private static final int MIN_OUTPUT_BUDGET = 16_384;

    /** Maximum output-to-input expansion multiplier above {@link #MIN_OUTPUT_BUDGET}. */
    private static final int MAX_EXPANSION_FACTOR = 8;

    private static final Extension STRIKETHROUGH = StrikethroughExtension.builder()
            .requireTwoTildes(true)
            .build();

    private static final List<Extension> EXTENSIONS = List.of(
            TablesExtension.create(),
            STRIKETHROUGH,
            TaskListItemsExtension.create());

    private static final List<Extension> NON_TABLE_EXTENSIONS = List.of(
            STRIKETHROUGH,
            TaskListItemsExtension.create());

    /** The messages of the admin pages, without the fallback to the language of the machine. */
    private static final ResourceBundle.Control MESSAGES_WITHOUT_FALLBACK =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    private static final Parser PARSER = Parser.builder()
            .extensions(EXTENSIONS)
            .build();

    private static final Parser NO_TABLES_PARSER = Parser.builder()
            .extensions(NON_TABLE_EXTENSIONS)
            .build();

    /** The level of the heading that a text sits under on a card: its own headings start one level below it. */
    private static final int CARD_HEADING_LEVEL = 2;

    /** The deepest heading a text may sit under: its own headings are then all {@code <h6>}. */
    private static final int DEEPEST_HEADING_LEVEL = 5;

    /** A renderer for each level of the heading a text sits under, from {@link #CARD_HEADING_LEVEL}. */
    private static final List<HtmlRenderer> RENDERERS = IntStream.rangeClosed(CARD_HEADING_LEVEL, DEEPEST_HEADING_LEVEL)
            .mapToObj(SafeMarkdown::renderer)
            .toList();

    private static HtmlRenderer renderer(int underLevel) {
        return HtmlRenderer.builder()
                .nodeRendererFactory(context -> new SafeNodeRenderer(context, underLevel))
                .extensions(EXTENSIONS)
                .escapeHtml(true)
                .sanitizeUrls(true)
                .softbreak("<br />\n")
                .attributeProviderFactory(_ -> new SafeAttributeProvider())
                .build();
    }

    /**
     * Renders untrusted Markdown or plain text to CSP-safe HTML within strict input, table-cell, and output budgets;
     * returns {@code ""} for null or blank input and falls back to escaped plain text if any parser or output budget
     * is exceeded.
     */
    public String render(@Nullable String text) {
        return renderBelow(text, CARD_HEADING_LEVEL);
    }

    /**
     * {@link #render} for a text that sits under a heading of {@code headingLevel} (2 to 5): its own headings start one
     * level below that heading, so that a heading of the text never ranks above the heading of its section.
     */
    public String renderBelow(@Nullable String text, int headingLevel) {
        if (headingLevel < CARD_HEADING_LEVEL || headingLevel > DEEPEST_HEADING_LEVEL) {
            throw new IllegalArgumentException("headingLevel must be from " + CARD_HEADING_LEVEL + " to "
                    + DEEPEST_HEADING_LEVEL + ": " + headingLevel);
        }
        if (text == null || text.isBlank()) {
            return "";
        }
        return withoutDisallowed(html(withLineFeeds(text), headingLevel));
    }

    /**
     * {@code html} without the characters that no field of the ledger may hold: the parser has decoded the entities that spell
     * them.
     */
    private static String withoutDisallowed(String html) {
        StringBuilder kept = new StringBuilder(html.length());
        html.codePoints().filter(cp -> !VisibleText.isDisallowedMultiLine(cp)).forEach(kept::appendCodePoint);
        return kept.toString();
    }

    private static String html(String normalized, int headingLevel) {
        Node document = parse(normalized);
        if (document == null) {
            return renderPlainText(normalized);
        }
        try {
            BoundedAppendable out = new BoundedAppendable(outputBudgetFor(normalized.length()));
            RENDERERS.get(headingLevel - CARD_HEADING_LEVEL).render(document, out);
            return out.toString();
        } catch (OutputBudgetExceededException _) {
            LOG.debug("the rendered Markdown is over its output budget and is shown as plain text");
            return renderPlainText(normalized);
        }
    }

    /**
     * The text a reader sees of {@code text} once rendered, on one line ({@link MarkdownText}). A text that is not parsed (over
     * a budget of the parser) or shows nothing but formatting is given as it is written, on one line.
     */
    static String plainText(String text) {
        String normalized = withLineFeeds(text);
        Node document = parse(normalized);
        String shown = document == null ? "" : MarkdownText.of(document);
        return shown.isEmpty()
                ? VisibleText.collapseInvisibleRuns(normalized.substring(0, Math.min(normalized.length(), MAX_INPUT_CHARS)))
                : shown;
    }

    private static String withLineFeeds(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * The one way untrusted text gets to the Markdown parser: within the input budget, and without tables when their cells are
     * over the cell budget. Null when the text is over the input budget or the parser refuses it.
     */
    private static @Nullable Node parse(String normalized) {
        if (normalized.length() > MAX_INPUT_CHARS) {
            return null;
        }
        try {
            return (exceedsTableCellBudget(normalized) ? NO_TABLES_PARSER : PARSER).parse(normalized);
        } catch (IllegalArgumentException refused) {
            LOG.warn("the Markdown parser refused a text of {} characters, which is shown as plain text",
                    normalized.length(), refused);
            return null;
        }
    }

    static int outputBudgetFor(int inputLength) {
        long scaled = Math.max(MIN_OUTPUT_BUDGET, (long) inputLength * MAX_EXPANSION_FACTOR);
        return (int) Math.min(MAX_OUTPUT_CHARS, scaled);
    }

    /** The name of the box of a task whose item has no text of its own, in the language of the page. */
    static String unnamedTaskLabel(boolean checked) {
        ResourceBundle messages = ResourceBundle.getBundle("messages/admin", LocaleContextHolder.getLocale(),
                MESSAGES_WITHOUT_FALLBACK);
        return messages.getString(checked ? "markdown.task.done" : "markdown.task.open");
    }

    /**
     * Linear-time pre-check that estimates total GFM table cells (columns x rows) across candidate tables. Prevents
     * CommonMark's table row-padding from amplifying small inputs into megabytes of HTML or throwing {@code maxCells}
     * exceptions. Every line that reads as a delimiter row counts, with the header above it and every following line of
     * its block (up to the next line that {@link #endsBlock}), each padded to its columns: no line is skipped, so a
     * delimiter-like line cannot hide a larger table further down the same block. Blocks that overlap count more than once,
     * which only makes the estimate safer.
     */
    static boolean exceedsTableCellBudget(String normalized) {
        String[] lines = normalized.split("\n", -1);
        int[] blockEnd = new int[lines.length + 1];
        blockEnd[lines.length] = lines.length;
        for (int i = lines.length - 1; i >= 0; i--) {
            blockEnd[i] = endsBlock(lines[i]) ? i : blockEnd[i + 1];
        }
        long estimatedCells = 0L;
        for (int i = 0; i < lines.length; i++) {
            int cols = delimiterRowColumns(lines[i]);
            if (cols > 0) {
                estimatedCells += (long) cols * (blockEnd[i] - i + 1);
                if (estimatedCells > MAX_TABLE_CELLS) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int delimiterRowColumns(String line) {
        String s = stripQuotePrefix(line).strip();
        if (s.indexOf('|') < 0 || s.indexOf('-') < 0) {
            return 0;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '|' && ch != '-' && ch != ':' && ch != ' ' && ch != '\t') {
                return 0;
            }
        }
        int start = s.startsWith("|") ? 1 : 0;
        int end = s.endsWith("|") ? s.length() - 1 : s.length();
        if (start >= end) {
            return 0;
        }
        int cols = 0;
        int segStart = start;
        for (int i = start; i <= end; i++) {
            if (i == end || s.charAt(i) == '|') {
                if (!isDelimiterCell(s, segStart, i)) {
                    return 0;
                }
                cols++;
                segStart = i + 1;
            }
        }
        return cols;
    }

    private static boolean isDelimiterCell(String s, int from, int to) {
        int a = from;
        int b = to;
        while (a < b && (s.charAt(a) == ' ' || s.charAt(a) == '\t')) {
            a++;
        }
        while (b > a && (s.charAt(b - 1) == ' ' || s.charAt(b - 1) == '\t')) {
            b--;
        }
        if (a >= b) {
            return false;
        }
        if (s.charAt(a) == ':') {
            a++;
        }
        if (b > a && s.charAt(b - 1) == ':') {
            b--;
        }
        if (a >= b) {
            return false;
        }
        for (int i = a; i < b; i++) {
            if (s.charAt(i) != '-') {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether {@code line} is blank to the parser, which ends a table: only spaces, tabs and quote marks. Any other white space
     * is text, and so is a quote mark behind four spaces or a tab: such a line continues the table above it as a row.
     */
    private static boolean endsBlock(String line) {
        int spaces = 0;
        for (int i = 0; i < line.length(); i++) {
            switch (line.charAt(i)) {
                case ' ' -> spaces++;
                case '\t' -> spaces += CODE_INDENT;
                case '>' -> {
                    if (spaces >= CODE_INDENT) {
                        return false;
                    }
                    spaces = 0;
                }
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    private static String stripQuotePrefix(String line) {
        int i = 0;
        while (i < line.length()) {
            char ch = line.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '>') {
                i++;
            } else {
                break;
            }
        }
        return i == 0 ? line : line.substring(i);
    }

    /** Escaped plain text of {@code normalized}, cut with an ellipsis where the input or the output ceiling ends. */
    private static String renderPlainText(String normalized) {
        int limit = Math.min(normalized.length(), MAX_INPUT_CHARS);
        // room for the closing ellipsis and paragraph tag, so the whole answer stays within MAX_OUTPUT_CHARS
        int room = MAX_OUTPUT_CHARS - "…</p>\n".length();
        StringBuilder sb = new StringBuilder(Math.min(MAX_OUTPUT_CHARS, limit + 32));
        sb.append("<p>");
        boolean cut = normalized.length() > MAX_INPUT_CHARS;
        for (int i = 0; i < limit; i++) {
            String piece = escaped(normalized.charAt(i));
            if (sb.length() + piece.length() > room) {
                cut = true;
                break;
            }
            sb.append(piece);
        }
        if (cut) {
            if (!sb.isEmpty() && Character.isHighSurrogate(sb.charAt(sb.length() - 1))) {
                // never end on half of a character
                sb.setLength(sb.length() - 1);
            }
            sb.append("…");
        }
        sb.append("</p>\n");
        return sb.toString();
    }

    private static String escaped(char ch) {
        return switch (ch) {
            case '&' -> "&amp;";
            case '<' -> "&lt;";
            case '>' -> "&gt;";
            case '"' -> "&quot;";
            case '\'' -> "&#39;";
            case '\n' -> "<br />\n";
            default -> String.valueOf(ch);
        };
    }

    private static final class OutputBudgetExceededException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    private static final class BoundedAppendable implements Appendable {

        private final int maxChars;
        private final StringBuilder buffer = new StringBuilder();

        BoundedAppendable(int maxChars) {
            this.maxChars = maxChars;
        }

        @Override
        public Appendable append(@Nullable CharSequence csq) {
            CharSequence seq = csq == null ? "null" : csq;
            return append(seq, 0, seq.length());
        }

        @Override
        public Appendable append(@Nullable CharSequence csq, int start, int end) {
            CharSequence seq = csq == null ? "null" : csq;
            int added = end - start;
            if (added > 0 && buffer.length() + added > maxChars) {
                throw new OutputBudgetExceededException();
            }
            buffer.append(seq, start, end);
            return this;
        }

        @Override
        public Appendable append(char c) {
            if (buffer.length() + 1 > maxChars) {
                throw new OutputBudgetExceededException();
            }
            buffer.append(c);
            return this;
        }

        @Override
        public String toString() {
            return buffer.toString();
        }
    }

    /** True only for {@code http://}, {@code https://}, or safe single-slash relative paths ({@code /...}). */
    public static boolean isAllowedHref(@Nullable String destination) {
        if (destination == null || destination.isBlank()) {
            return false;
        }
        String trimmed = destination.strip();
        if (trimmed.indexOf('\\') >= 0 || VisibleText.firstDisallowed(trimmed, false) >= 0) {
            return false;
        }
        int schemeEnd = httpSchemeEnd(trimmed);
        if (schemeEnd > 0) {
            return trimmed.length() > schemeEnd;
        }
        return trimmed.startsWith("/") && !trimmed.startsWith("//");
    }

    private static boolean isExternalHttp(String destination) {
        return httpSchemeEnd(destination.strip()) > 0;
    }

    /** The length of the {@code http} or {@code https} scheme with its {@code ://} that starts {@code text} (any case); -1 for none. */
    private static int httpSchemeEnd(String text) {
        int separator = text.indexOf("://");
        String scheme = separator < 0 ? "" : text.substring(0, separator);
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme) ? separator + 3 : -1;
    }

    private static final class SafeAttributeProvider implements AttributeProvider {

        @Override
        public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
            attributes.remove("style");
            attributes.remove("align");
            if (node instanceof TableCell cell && cell.getAlignment() != null) {
                attributes.put("data-align", switch (cell.getAlignment()) {
                    case LEFT -> "left";
                    case CENTER -> "center";
                    case RIGHT -> "right";
                });
            }
        }
    }

    private static final class SafeNodeRenderer implements NodeRenderer {

        private static final Set<Class<? extends Node>> TYPES = Set.of(
                Heading.class, Link.class, Image.class, TableBlock.class, TaskListItemMarker.class);

        private final HtmlNodeRendererContext context;
        private final HtmlWriter html;
        private final int underLevel;

        SafeNodeRenderer(HtmlNodeRendererContext context, int underLevel) {
            this.context = context;
            this.html = context.getWriter();
            this.underLevel = underLevel;
        }

        @Override
        public Set<Class<? extends Node>> getNodeTypes() {
            return TYPES;
        }

        @Override
        public void render(Node node) {
            switch (node) {
                case Heading heading -> renderHeading(heading);
                case Link link -> renderLink(link);
                case Image image -> renderImage(image);
                case TableBlock table -> renderTable(table);
                case TaskListItemMarker marker -> renderTaskMarker(marker);
                default -> {
                    // only the types of getNodeTypes() reach this renderer
                }
            }
        }

        private void renderTaskMarker(TaskListItemMarker marker) {
            String label = MarkdownText.ofItem(marker);
            if (label.isEmpty()) {
                label = unnamedTaskLabel(marker.isChecked());
            }
            Map<String, String> attrs = new LinkedHashMap<>();
            attrs.put("type", "checkbox");
            attrs.put("disabled", "");
            if (marker.isChecked()) {
                attrs.put("checked", "");
            }
            attrs.put("aria-label", label);
            html.tag("input", context.extendAttributes(marker, "input", attrs), true);
            html.raw(" ");
        }

        private void renderHeading(Heading heading) {
            int level = Math.clamp(heading.getLevel() + underLevel, underLevel + 1, 6);
            String tag = "h" + level;
            html.line();
            html.tag(tag, context.extendAttributes(heading, tag, Collections.emptyMap()));
            renderChildren(heading);
            html.tag("/" + tag);
            html.line();
        }

        private void renderLink(Link link) {
            String destination = link.getDestination();
            if (!isAllowedHref(destination)) {
                renderChildren(link);
                return;
            }
            String clean = destination.strip();
            Map<String, String> attrs = new LinkedHashMap<>();
            attrs.put("href", context.encodeUrl(clean));
            if (link.getTitle() != null && !link.getTitle().isBlank()) {
                attrs.put("title", link.getTitle());
            }
            if (isExternalHttp(clean)) {
                attrs.put("rel", "noopener noreferrer");
            }
            html.tag("a", context.extendAttributes(link, "a", attrs));
            renderChildren(link);
            html.tag("/a");
        }

        private void renderImage(Image image) {
            // Never emit <img> or clickable remote image URLs (prevents remote tracking / CSP violations).
            String label = MarkdownText.of(image);
            if (!label.isEmpty()) {
                html.text(label);
            }
        }

        private void renderTable(TableBlock table) {
            html.line();
            html.tag("div", Map.of("class", "md-table-wrap"));
            html.tag("table", context.extendAttributes(table, "table", Collections.emptyMap()));
            renderChildren(table);
            html.tag("/table");
            html.tag("/div");
            html.line();
        }

        private void renderChildren(Node parent) {
            Node child = parent.getFirstChild();
            while (child != null) {
                Node next = child.getNext();
                context.render(child);
                child = next;
            }
        }
    }
}
