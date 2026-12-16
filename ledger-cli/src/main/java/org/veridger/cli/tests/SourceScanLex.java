// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

/**
 * Shared lexical primitives used by the pure-JDK static source test scanners (Java, JS/TS, Python).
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
     * decoded character to {@code out} and returning the next unread index within {@code [index, endExclusive]}.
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
                if (index + 5 <= endExclusive) {
                    String hex = source.substring(index + 1, index + 5);
                    try {
                        out.append((char) Integer.parseInt(hex, 16));
                        return index + 5;
                    } catch (NumberFormatException ignored) {
                        out.append('u');
                    }
                } else {
                    out.append('u');
                }
            }
            default -> out.append(esc);
        }
        return index + 1;
    }

    static boolean isAsciiLetter(char c) {
        int lower = c | 0x20;
        return lower >= 'a' && lower <= 'z';
    }

    static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Extracts plain prose from a Javadoc/JSDoc block comment body (without opening {@code /**} and closing
     * {@code *\/}), stopping at block tags such as {@code @param}/{@code @return}.
     */
    static String cleanDocComment(String rawBody) {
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
