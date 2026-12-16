// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TablesExtension;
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
import org.springframework.stereotype.Component;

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
 *       alignment is mapped to CSS classes ({@code md-align-left/center/right}).</li>
 *   <li>Headings are offset by +2 levels ({@code #} -&gt; {@code <h3>} .. {@code <h6>}) to preserve card {@code <h2>}
 *       accessibility hierarchy, and GFM tables are wrapped in {@code <div class="md-table-wrap">}.</li>
 *   <li>Single newlines render as {@code <br />\n} so existing plain-text records retain line breaks cleanly.</li>
 * </ol>
 */
@Component("markdown")
public class SafeMarkdown {

    private static final List<Extension> EXTENSIONS = List.of(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create());

    private static final Parser PARSER = Parser.builder()
            .extensions(EXTENSIONS)
            .build();

    private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
            .nodeRendererFactory(SafeNodeRenderer::new)
            .extensions(EXTENSIONS)
            .escapeHtml(true)
            .sanitizeUrls(true)
            .softbreak("<br />\n")
            .attributeProviderFactory(ctx -> new SafeAttributeProvider())
            .build();

    /** Renders untrusted Markdown or plain text to CSP-safe HTML; returns {@code ""} for null or blank input. */
    public String render(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        Node document = PARSER.parse(normalized);
        return RENDERER.render(document);
    }

    /** True only for {@code http://}, {@code https://}, or safe single-slash relative paths ({@code /...}). */
    public static boolean isAllowedHref(String destination) {
        if (destination == null || destination.isBlank()) {
            return false;
        }
        String trimmed = destination.strip();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x1F || ch == 0x7F || ch == '\\') {
                return false;
            }
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return trimmed.length() > (lower.startsWith("https://") ? 8 : 7);
        }
        return trimmed.startsWith("/") && !trimmed.startsWith("//");
    }

    private static boolean isExternalHttp(String destination) {
        String lower = destination.strip().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static final class SafeAttributeProvider implements AttributeProvider {

        @Override
        public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
            attributes.remove("style");
            attributes.remove("align");
            if (node instanceof TableCell cell && cell.getAlignment() != null) {
                String alignClass = switch (cell.getAlignment()) {
                    case LEFT -> "md-align-left";
                    case CENTER -> "md-align-center";
                    case RIGHT -> "md-align-right";
                };
                String existing = attributes.get("class");
                attributes.put("class", existing == null || existing.isBlank() ? alignClass : existing + " " + alignClass);
            }
        }
    }

    private static final class SafeNodeRenderer implements NodeRenderer {

        private static final Set<Class<? extends Node>> TYPES = Set.of(
                Heading.class, Link.class, Image.class, TableBlock.class);

        private final HtmlNodeRendererContext context;
        private final HtmlWriter html;

        SafeNodeRenderer(HtmlNodeRendererContext context) {
            this.context = context;
            this.html = context.getWriter();
        }

        @Override
        public Set<Class<? extends Node>> getNodeTypes() {
            return TYPES;
        }

        @Override
        public void render(Node node) {
            if (node instanceof Heading heading) {
                renderHeading(heading);
            } else if (node instanceof Link link) {
                renderLink(link);
            } else if (node instanceof Image image) {
                renderImage(image);
            } else if (node instanceof TableBlock table) {
                renderTable(table);
            }
        }

        private void renderHeading(Heading heading) {
            int level = Math.min(6, Math.max(3, heading.getLevel() + 2));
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
            String alt = collectPlainText(image);
            String label = !alt.isBlank() ? alt : (image.getTitle() != null && !image.getTitle().isBlank()
                    ? image.getTitle().strip() : "");
            if (!label.isBlank()) {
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

        private static String collectPlainText(Node parent) {
            StringBuilder sb = new StringBuilder();
            appendPlainText(parent, sb);
            return sb.toString().strip();
        }

        private static void appendPlainText(Node node, StringBuilder out) {
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
                if (child instanceof org.commonmark.node.Text t) {
                    out.append(t.getLiteral());
                } else if (child instanceof org.commonmark.node.Code c) {
                    out.append(c.getLiteral());
                } else if (Objects.nonNull(child.getFirstChild())) {
                    appendPlainText(child, out);
                }
            }
        }
    }
}
