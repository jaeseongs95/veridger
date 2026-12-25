// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tokens of a Java source, each with its place in the text; comments and white space are left out. It judges no syntax: a
 * source that does not compile gives the tokens it has.
 */
final class JavaTokens {

    enum Kind {
        /** A name or a keyword. */
        NAME,
        /** A string literal or a text block; the text of the token is its value. */
        TEXT,
        /** Anything else: one character, {@code ...}, a number or a character literal. */
        OTHER
    }

    /** One token from {@code start} to before {@code end} in the source. */
    record Token(Kind kind, String text, int start, int end) {
    }

    /** One or more {@code u} and four hexadecimal digits after a backslash that is not escaped itself. */
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("(?<!\\\\)((?:\\\\\\\\)*)\\\\u+([0-9a-fA-F]{4})");
    private static final String TEXT_BLOCK = "\"\"\"";

    private final String source;
    private final List<Token> tokens = new ArrayList<>();
    private final int[] closers;

    JavaTokens(String source) {
        this.source = source;
        int next = 0;
        while (next < source.length()) {
            next = read(next);
        }
        this.closers = closers(tokens);
    }

    int size() {
        return tokens.size();
    }

    Token get(int index) {
        return tokens.get(index);
    }

    /** Whether the token at {@code index} is there and is the sign {@code sign}. */
    boolean isSign(int index, String sign) {
        return index < tokens.size() && tokens.get(index).kind() == Kind.OTHER && Objects.equals(tokens.get(index).text(), sign);
    }

    /** Whether the token at {@code index} is there and is a name or a keyword. */
    boolean isName(int index) {
        return index >= 0 && index < tokens.size() && tokens.get(index).kind() == Kind.NAME;
    }

    /** Whether the token at {@code index} is there and is the name or the keyword {@code name}. */
    boolean isName(int index, String name) {
        return isName(index) && Objects.equals(tokens.get(index).text(), name);
    }

    /**
     * The index of the bracket that closes the {@code (}, <code>{</code> or {@code [} at {@code index}; the size when none does.
     */
    int closerOf(int index) {
        return closers[index];
    }

    /** Reads what stands at {@code at} and answers where the next token may start. */
    private int read(int at) {
        char c = source.charAt(at);
        if (Character.isWhitespace(c) || c == '\uFEFF') {
            return at + 1;
        }
        if (source.startsWith("//", at)) {
            int end = source.indexOf('\n', at);
            return end < 0 ? source.length() : end;
        }
        if (source.startsWith("/*", at)) {
            int end = source.indexOf("*/", at + 2);
            return end < 0 ? source.length() : end + 2;
        }
        if (source.startsWith(TEXT_BLOCK, at)) {
            return textBlock(at);
        }
        if (c == '"' || c == '\'') {
            return literal(at, c);
        }
        int end = at + 1;
        if (Character.isJavaIdentifierPart(c)) {
            while (end < source.length() && Character.isJavaIdentifierPart(source.charAt(end))) {
                end++;
            }
        } else if (source.startsWith("...", at)) {
            end = at + 3;
        }
        return add(Character.isJavaIdentifierStart(c) ? Kind.NAME : Kind.OTHER, source.substring(at, end), at, end);
    }

    private int add(Kind kind, String text, int start, int end) {
        tokens.add(new Token(kind, text, start, end));
        return end;
    }

    /** A literal of one line; without its closing quote it ends with the line. */
    private int literal(int start, char quote) {
        int end = start + 1;
        while (end < source.length() && source.charAt(end) != quote && source.charAt(end) != '\n') {
            end += source.charAt(end) == '\\' ? 2 : 1;
        }
        int contentEnd = Math.min(end, source.length());
        int next = Math.min(contentEnd + 1, source.length());
        if (quote == '\'') {
            return add(Kind.OTHER, source.substring(start, next), start, next);
        }
        return addText(source.substring(start + 1, contentEnd), start, next);
    }

    private int textBlock(int start) {
        int end = start + TEXT_BLOCK.length();
        while (end < source.length() && !source.startsWith(TEXT_BLOCK, end)) {
            end += source.charAt(end) == '\\' ? 2 : 1;
        }
        int contentEnd = Math.min(end, source.length());
        int lineEnd = source.indexOf('\n', start);
        int contentStart = lineEnd < 0 || lineEnd >= contentEnd ? contentEnd : lineEnd + 1;
        return addText(source.substring(contentStart, contentEnd).stripIndent(), start,
                Math.min(contentEnd + TEXT_BLOCK.length(), source.length()));
    }

    /** Adds the text that {@code written} stands for; one with an escape that Java does not have is no text to go by. */
    private int addText(String written, int start, int end) {
        String decoded = UNICODE_ESCAPE.matcher(written).replaceAll(escape -> {
            char value = (char) Integer.parseInt(escape.group(2), 16);
            return Matcher.quoteReplacement(escape.group(1) + value);
        });
        try {
            return add(Kind.TEXT, decoded.translateEscapes(), start, end);
        } catch (IllegalArgumentException noSuchEscape) {
            return add(Kind.OTHER, source.substring(start, end), start, end);
        }
    }

    /** For each opening bracket the index of the one that closes it; a bracket left open ends with the one around it. */
    private static int[] closers(List<Token> tokens) {
        int[] closers = new int[tokens.size()];
        Deque<Integer> open = new ArrayDeque<>();
        int[] openOfKind = new int[3];
        for (int i = 0; i < closers.length; i++) {
            closers[i] = closers.length;
            Token token = tokens.get(i);
            if (token.kind() != Kind.OTHER || token.text().length() != 1) {
                continue;
            }
            int opens = "({[".indexOf(token.text());
            int closes = ")}]".indexOf(token.text());
            if (opens >= 0) {
                open.push(i);
                openOfKind[opens]++;
            } else if (closes >= 0 && openOfKind[closes] > 0) {
                int kind;
                do {
                    int opener = open.pop();
                    kind = "({[".indexOf(tokens.get(opener).text());
                    openOfKind[kind]--;
                    closers[opener] = i;
                } while (kind != closes);
            }
        }
        return closers;
    }
}
