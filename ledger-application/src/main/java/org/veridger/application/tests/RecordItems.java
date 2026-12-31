// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.commonmark.node.ListBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;
import org.commonmark.parser.Parser;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.VisibleText;

/**
 * The items of a record that test cases check: each entry of a top-level list (numbered or with bullets) in the acceptance criteria
 * of a specification or the success condition of a task, read as CommonMark, the way the admin web shows the text. A nested list is
 * part of the entry it is in; when the text has several top-level lists, their entries are numbered on from one list to the next.
 * Text outside a list is no item.
 *
 * <p>An item is known by the digest of its text: the source of the entry without its list mark, with each run of white space made
 * one space and the edges trimmed. A change of the text of an entry gives another digest, so a link to the old one shows that its
 * case is to be checked again; a change of the white space or of the order of the entries keeps the digest.
 */
@Component
@RequiredArgsConstructor
public final class RecordItems {

    /** One item: its number among the items of the record (from 1, as shown), the digest of its text, and the text. */
    public record Item(int no, String key, String text) {
    }

    private static final Pattern LINES = Pattern.compile("\r\n|\r|\n");
    /** The mark of a list entry at the start of its source: a bullet, or a number of up to nine digits and its delimiter. */
    private static final Pattern MARK = Pattern.compile("^[ \\t]*(?:[-+*]|[0-9]{1,9}[.)])(?:[ \\t]+|$)");
    private static final Pattern BLANKS = Pattern.compile("\\s+");

    /** The parser with the source spans of the blocks ({@code LedgerApplicationConfiguration#recordItemParser}). */
    private final Parser parser;

    /** The items of the text in their order; none for an empty text or one without a top-level list. */
    public List<Item> of(@Nullable String text) {
        if (!VisibleText.hasVisibleGlyph(text)) {
            return List.of();
        }
        String[] lines = LINES.split(text, -1);
        List<Item> items = new ArrayList<>();
        for (Node block = parser.parse(text).getFirstChild(); block != null; block = block.getNext()) {
            if (block instanceof ListBlock list) {
                for (Node entry = list.getFirstChild(); entry != null; entry = entry.getNext()) {
                    if (entry instanceof ListItem item) {
                        String normalized = normalize(source(item, lines));
                        items.add(new Item(items.size() + 1, key(normalized), normalized));
                    }
                }
            }
        }
        return List.copyOf(items);
    }

    /** The text of the first item that has the same text as an earlier one, which a record may not hold. */
    public static Optional<String> repeated(List<Item> items) {
        Set<String> seen = new HashSet<>();
        return items.stream().filter(item -> !seen.add(item.key())).map(Item::text).findFirst();
    }

    /** The item of this number, or none. */
    public static Optional<Item> numbered(List<Item> items, int no) {
        return no < 1 || no > items.size() ? Optional.empty() : Optional.of(items.get(no - 1));
    }

    /** The item with this digest, or none. */
    public static Optional<Item> keyed(List<Item> items, String key) {
        return items.stream().filter(item -> Objects.equals(item.key(), key)).findFirst();
    }

    /** The source of a list entry, line by line, without its mark. */
    private static String source(ListItem item, String[] lines) {
        StringBuilder out = new StringBuilder();
        for (SourceSpan span : item.getSourceSpans()) {
            String line = span.getLineIndex() < lines.length ? lines[span.getLineIndex()] : "";
            int from = Math.min(span.getColumnIndex(), line.length());
            int to = Math.min(from + span.getLength(), line.length());
            if (!out.isEmpty()) {
                out.append('\n');
            }
            out.append(line, from, to);
        }
        return MARK.matcher(out).replaceFirst("");
    }

    private static String normalize(String source) {
        return VisibleText.stripEdges(BLANKS.matcher(source).replaceAll(" "));
    }

    private static String key(String normalized) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
