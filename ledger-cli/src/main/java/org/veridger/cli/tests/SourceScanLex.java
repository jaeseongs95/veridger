// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import org.jspecify.annotations.Nullable;

/**
 * Lexical primitives of the static Java source test scanner ({@link JavaSourceTestScanner}). JS/TS and Python sources are
 * read by the parsers of their own languages ({@link LanguageDiscovery}).
 */
final class SourceScanLex {

    private SourceScanLex() {
    }

    /** Strips a leading UTF-8 BOM if present. */
    static String stripBom(String source) {
        return !source.isEmpty() && source.charAt(0) == '\uFEFF' ? source.substring(1) : source;
    }

    /** Advances past a {@code // ...} single-line comment starting at {@code indexAfterSlashes}. */
    static int skipLineComment(String source, int indexAfterSlashes) {
        int len = source.length();
        int i = indexAfterSlashes;
        while (i < len && source.charAt(i) != '\n') {
            i++;
        }
        return i;
    }

    /** Advances past a {@code /* ... *\/} block comment starting at {@code indexAfterSlashStar}. */
    static int skipBlockComment(String source, int indexAfterSlashStar) {
        int len = source.length();
        int i = indexAfterSlashStar;
        while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
            i++;
        }
        return Math.min(len, i + 2);
    }

    /**
     * Decodes a single backslash escape sequence whose character after {@code '\'} is at {@code index}, appending the
     * decoded character to {@code out} and returning the next unread index within {@code [index, endExclusive]}. A Unicode
     * escape is one or more {@code u} followed by exactly four hexadecimal digits (JLS 3.3); anything else, a sign included,
     * is not decoded and leaves the {@code u} as it is.
     */
    static int appendEscape(String source, int index, int endExclusive, StringBuilder out) {
        char esc = source.charAt(index);
        switch (esc) {
            case 'n' -> out.append('\n');
            case 'r' -> out.append('\r');
            case 't' -> out.append('\t');
            case '\\' -> out.append('\\');
            case '\'' -> out.append('\'');
            case '"' -> out.append('"');
            case 'u' -> {
                int digits = index + 1;
                while (digits < endExclusive && source.charAt(digits) == 'u') {
                    digits++;
                }
                int value = hexValue(source, digits, endExclusive);
                if (value >= 0) {
                    out.append((char) value);
                    return digits + 4;
                }
                out.append('u');
            }
            default -> out.append(esc);
        }
        return index + 1;
    }

    /** The value of the four ASCII hexadecimal digits at {@code start}, or -1 when there are fewer than four or one is not one. */
    private static int hexValue(String source, int start, int endExclusive) {
        if (start + 4 > endExclusive) {
            return -1;
        }
        int value = 0;
        for (int i = start; i < start + 4; i++) {
            char c = source.charAt(i);
            boolean hex = c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
            if (!hex) {
                return -1;
            }
            value = value * 16 + Character.digit(c, 16);
        }
        return value;
    }

    /**
     * Extracts plain prose from a Javadoc block comment body (without opening {@code /**} and closing
     * {@code *\/}), stopping at block tags such as {@code @param}/{@code @return}.
     */
    static @Nullable String cleanDocComment(@Nullable String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (String line : rawBody.split("\r?\n")) {
            String s = line.strip();
            while (s.startsWith("*")) {
                s = s.substring(1).stripLeading();
            }
            if (s.startsWith("@")) {
                break;
            }
            if (s.isEmpty()) {
                if (!out.isEmpty() && out.charAt(out.length() - 1) != '\n') {
                    out.append('\n');
                }
                continue;
            }
            if (!out.isEmpty() && out.charAt(out.length() - 1) != '\n') {
                out.append(' ');
            }
            out.append(s);
        }
        String cleaned = out.toString().strip();
        return cleaned.isEmpty() ? null : cleaned;
    }
}
