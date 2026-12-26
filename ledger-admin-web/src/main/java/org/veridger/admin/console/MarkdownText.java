// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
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
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.veridger.domain.value.VisibleText;

/**
 * The text a reader sees of parsed Markdown as {@link SafeMarkdown} renders it, on one line: raw HTML and code as they are
 * written, an image as its alternative text or else its title, and every run of invisible characters as one space. Empty when
 * there is nothing to see.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class MarkdownText extends AbstractVisitor {

    private final StringBuilder out = new StringBuilder();
    private final boolean withLists;

    /** The visible text of {@code node} and everything in it. */
    static String of(Node node) {
        MarkdownText text = new MarkdownText(true);
        node.accept(text);
        return text.visible();
    }

    /**
     * The visible text of the item of {@code marker}, which names its box, without the lists nested in the item: each of their
     * tasks has a box of its own.
     */
    static String ofItem(TaskListItemMarker marker) {
        MarkdownText text = new MarkdownText(false);
        for (Node sibling = marker.getNext(); sibling != null; sibling = sibling.getNext()) {
            sibling.accept(text);
        }
        return text.visible();
    }

    private String visible() {
        return seen(out.toString());
    }

    /**
     * What a reader sees of {@code text}, on one line. A character that no field of the ledger may hold is dropped, as it shows
     * nothing: the parser decodes the entities that spell one, and a text that was not entered here can hold one as it is.
     */
    static String seen(String text) {
        String shown = VisibleText.clipped(VisibleText.collapseInvisibleRuns(text), false, Integer.MAX_VALUE);
        return shown == null ? "" : VisibleText.collapseInvisibleRuns(shown);
    }

    private void block(Node node) {
        visitChildren(node);
        out.append(' ');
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
    public void visit(FencedCodeBlock code) {
        out.append(code.getLiteral()).append(' ');
    }

    @Override
    public void visit(IndentedCodeBlock code) {
        out.append(code.getLiteral()).append(' ');
    }

    @Override
    public void visit(HtmlInline html) {
        out.append(html.getLiteral());
    }

    @Override
    public void visit(HtmlBlock html) {
        out.append(html.getLiteral()).append(' ');
    }

    @Override
    public void visit(SoftLineBreak lineBreak) {
        out.append(' ');
    }

    @Override
    public void visit(HardLineBreak lineBreak) {
        out.append(' ');
    }

    @Override
    public void visit(ThematicBreak rule) {
        out.append(' ');
    }

    @Override
    public void visit(Image image) {
        int before = out.length();
        visitChildren(image);
        if (seen(out.substring(before)).isEmpty() && image.getTitle() != null) {
            out.append(image.getTitle());
        }
    }

    @Override
    public void visit(BulletList list) {
        if (withLists) {
            visitChildren(list);
        }
    }

    @Override
    public void visit(OrderedList list) {
        if (withLists) {
            visitChildren(list);
        }
    }

    @Override
    public void visit(Heading heading) {
        block(heading);
    }

    @Override
    public void visit(Paragraph paragraph) {
        block(paragraph);
    }

    @Override
    public void visit(BlockQuote quote) {
        block(quote);
    }

    @Override
    public void visit(ListItem item) {
        block(item);
    }

    @Override
    public void visit(CustomNode node) {
        if (node instanceof TableRow || node instanceof TableCell) {
            block(node);
        } else {
            visitChildren(node);
        }
    }
}
