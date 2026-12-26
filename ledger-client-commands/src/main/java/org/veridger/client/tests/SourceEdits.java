// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.client.tests.MigrationSource.Edit;

/**
 * The edits of one file as places in its bytes, so that they are made without decoding the file: every byte outside them stays,
 * with the line breaks, the byte order mark and all other text of the file.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class SourceEdits {

    /** Puts {@code text} in the place of the bytes from {@code start} to before {@code end}. */
    record ByteEdit(int start, int end, String text) {
    }

    /** The first line break of {@code text}, which new lines take over; a line feed when it has none. */
    static String lineBreakOf(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                return "\n";
            }
            if (text.charAt(i) == '\r') {
                return text.startsWith("\r\n", i) ? "\r\n" : "\r";
            }
        }
        return "\n";
    }

    /** The edits of {@code text} in the order of their places; those of one place keep the order that they have here. */
    static List<ByteEdit> inBytes(String text, List<Edit> edits) {
        List<ByteEdit> found = new ArrayList<>(edits.size());
        int known = 0;
        int bytes = 0;
        for (Edit edit : edits.stream().map(edit -> withoutEmptyLine(text, edit)).sorted(Comparator.comparingInt(Edit::start)).toList()) {
            if (edit.start() < known) {
                throw new IllegalStateException("two edits overlap at " + edit.start());
            }
            bytes += length(text, known, edit.start());
            int end = bytes + length(text, edit.start(), edit.end());
            found.add(new ByteEdit(bytes, end, edit.text()));
            known = edit.end();
            bytes = end;
        }
        return found;
    }

    private static int length(String text, int start, int end) {
        return text.substring(start, end).getBytes(StandardCharsets.UTF_8).length;
    }

    /** A removal that leaves nothing in its line takes the line break and the indentation of the next line with it. */
    private static Edit withoutEmptyLine(String text, Edit edit) {
        int before = edit.start();
        while (before > 0 && isBlank(text.charAt(before - 1))) {
            before--;
        }
        int after = edit.end();
        while (after < text.length() && isBlank(text.charAt(after))) {
            after++;
        }
        if (!edit.text().isEmpty() || before > 0 && isInLine(text.charAt(before - 1)) || after == text.length()
                || isInLine(text.charAt(after))) {
            return edit;
        }
        after += text.startsWith("\r\n", after) ? 2 : 1;
        while (after < text.length() && isBlank(text.charAt(after))) {
            after++;
        }
        return new Edit(edit.start(), after, "");
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean isInLine(char c) {
        return c != '\n' && c != '\r';
    }

    /**
     * The content of a file with {@code edits} made.
     *
     * @throws IllegalArgumentException when an edit lies outside the file or before the end of the one before it
     */
    static byte[] apply(byte[] content, List<ByteEdit> edits) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length);
        int copied = 0;
        for (ByteEdit edit : edits) {
            if (edit.start() < copied || edit.end() < edit.start() || edit.end() > content.length) {
                throw new IllegalArgumentException("an edit lies outside the file");
            }
            out.write(content, copied, edit.start() - copied);
            out.writeBytes(edit.text().getBytes(StandardCharsets.UTF_8));
            copied = edit.end();
        }
        out.write(content, copied, content.length - copied);
        return out.toByteArray();
    }
}
