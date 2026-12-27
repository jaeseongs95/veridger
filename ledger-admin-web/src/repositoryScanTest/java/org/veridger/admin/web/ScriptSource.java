// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The code of a script as the checks of the repository read it: a text of the same length in which every comment, and what
 * stands inside every string, template string and regular expression, is blank. A brace, a name or a call that is found in it
 * is a real one.
 */
public final class ScriptSource {

    private static final Pattern CATCH = Pattern.compile("(?<![\\w$])catch(?![\\w$])");
    private static final Pattern CAUGHT_NAME = Pattern.compile("\\(?\\s*([\\w$]+)\\s*\\)?\\s*(?:=>)?");
    private static final Pattern WORD_BEFORE_REGEX = Pattern.compile(
            "(?:^|[^\\w$.])(?:return|typeof|case|in|of|delete|void|throw|new|else|do|await|yield)$");
    private static final Pattern LOG = Pattern.compile("^(?:console\\s*\\.\\s*(?:error|warn)|window\\.reportError)\\s*\\(");
    private static final Pattern KEYWORD = Pattern.compile("^(if|else|return|throw)(?![\\w$])");

    private final String source;
    private final char[] code;
    private final char[] withStrings;

    public ScriptSource(String source) {
        this.source = source;
        this.code = source.toCharArray();
        this.withStrings = source.toCharArray();
        blankTexts();
    }

    /** The source without its comments; the strings are kept. */
    public String withoutComments() {
        return String.valueOf(withStrings);
    }

    /** The number of catch blocks and of handlers of a rejected promise. */
    int catches() {
        return (int) CATCH.matcher(String.valueOf(code)).results().count();
    }

    /**
     * The catch blocks (of a try, or of a promise) with a way through them that neither logs the caught failure itself nor
     * throws. A way may end in silence only under a condition that names one expected failure: its type, a request that this
     * script aborted, or one that a later request replaced.
     */
    List<String> silentCatches() {
        String text = String.valueOf(code);
        List<String> silent = new ArrayList<>();
        Matcher found = CATCH.matcher(text);
        while (found.find()) {
            int next = skipBlank(text, found.end());
            boolean promise = found.start() > 0 && text.charAt(found.start() - 1) == '.';
            int end = text.charAt(next) == '(' ? closing(text, next) + 1 : next;
            boolean told;
            if (promise) {
                told = handlerTells(text.substring(next + 1, end - 1));
            } else {
                String name = end == next ? null : caughtName(text.substring(next, end));
                int open = text.indexOf('{', end);
                end = closing(text, open) + 1;
                told = tells(text.substring(open + 1, end - 1), name);
            }
            if (!told) {
                silent.add(source.substring(found.start(), end).replaceAll("\\s+", " "));
            }
        }
        return silent;
    }

    private static boolean handlerTells(String handler) {
        int arrow = handler.indexOf("=>");
        if (arrow < 0) {
            return false;
        }
        String name = caughtName(handler.substring(0, arrow));
        String body = handler.substring(arrow + 2).strip();
        return tells(body.startsWith("{") ? body.substring(1, closing(body, 0)) : body, name);
    }

    private static @Nullable String caughtName(String parameter) {
        Matcher named = CAUGHT_NAME.matcher(parameter.strip());
        return named.matches() ? named.group(1) : null;
    }

    /** Whether every way through {@code block} logs {@code name} or throws. */
    private static boolean tells(String block, @Nullable String name) {
        return name != null && walk(block, name) == Way.TOLD;
    }

    /** What is known after a statement: the failure is told, a way ended without telling it, or the next statement decides. */
    private enum Way { TOLD, SILENT, OPEN }

    private static Way walk(String block, String name) {
        int at = 0;
        while (true) {
            while (at < block.length() && (Character.isWhitespace(block.charAt(at)) || block.charAt(at) == ';')) {
                at++;
            }
            if (at == block.length()) {
                return Way.OPEN;
            }
            int end = endOfStatement(block, at);
            Way way = statement(block.substring(at, end), name);
            if (way != Way.OPEN) {
                return way;
            }
            at = end;
        }
    }

    private static Way statement(String statement, String name) {
        if (statement.startsWith("{")) {
            return walk(statement.substring(1, statement.length() - 1), name);
        }
        Matcher keyword = KEYWORD.matcher(statement);
        if (keyword.find()) {
            if ("if".equals(keyword.group(1))) {
                return branch(statement, name);
            }
            return "throw".equals(keyword.group(1)) ? Way.TOLD : Way.SILENT;
        }
        return LOG.matcher(statement).find() && logs(statement, name) ? Way.TOLD : Way.OPEN;
    }

    private static Way branch(String statement, String name) {
        int open = statement.indexOf('(');
        int close = closing(statement, open);
        String condition = statement.substring(open + 1, close).strip();
        int then = skipBlank(statement, close + 1);
        int end = endOfStatement(statement, then);
        Way met = statement(statement.substring(then, end), name);
        int rest = skipBlank(statement, end);
        Way unmet = rest < statement.length()
                ? walk(statement.substring(rest + "else".length()), name) : Way.OPEN;
        boolean negated = condition.startsWith("!(") && closing(condition, 1) == condition.length() - 1;
        if (expected(condition, name)) {
            return unmet;
        }
        if (negated && expected(condition.substring(2, condition.length() - 1), name)
                || condition.startsWith("!") && expected(condition.substring(1), name)) {
            return met;
        }
        if (met == Way.SILENT || unmet == Way.SILENT) {
            return Way.SILENT;
        }
        return met == Way.TOLD && unmet == Way.TOLD ? Way.TOLD : Way.OPEN;
    }

    /** Whether every alternative of {@code condition} names one expected failure, by its type or by who ended the request. */
    private static boolean expected(String condition, String name) {
        Pattern kind = Pattern.compile("[\\w$.]+\\.aborted|" + Pattern.quote(name) + "\\s+instanceof\\s+(?!Error\\b)[\\w$]+"
                + "|\\w+Refused\\(" + Pattern.quote(name) + "\\)|stale\\(\\)|\\w+ !== request");
        return split(condition, "||").stream().allMatch(alternative -> split(alternative, "&&").stream()
                .anyMatch(part -> kind.matcher(part.strip()).matches()));
    }

    private static boolean logs(String statement, String name) {
        int open = statement.indexOf('(');
        return split(statement.substring(open + 1, closing(statement, open)), ",").stream()
                .anyMatch(argument -> argument.strip().equals(name));
    }

    /** The parts of {@code text} between the separators that stand in no bracket. */
    private static List<String> split(String text, String separator) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        int depth = 0;
        for (int at = 0; at < text.length(); at++) {
            depth += depthOf(text.charAt(at));
            if (depth == 0 && text.startsWith(separator, at)) {
                parts.add(text.substring(from, at));
                from = at + separator.length();
            }
        }
        parts.add(text.substring(from));
        return parts;
    }

    private static int endOfStatement(String text, int from) {
        if (text.charAt(from) == '{') {
            return closing(text, from) + 1;
        }
        Matcher keyword = KEYWORD.matcher(text.substring(from));
        if (keyword.find() && "if".equals(keyword.group(1))) {
            int end = endOfStatement(text, skipBlank(text, closing(text, text.indexOf('(', from)) + 1));
            int next = skipBlank(text, end);
            boolean otherwise = text.startsWith("else", next) && KEYWORD.matcher(text.substring(next)).find();
            return otherwise ? endOfStatement(text, skipBlank(text, next + "else".length())) : end;
        }
        int depth = 0;
        for (int at = from; at < text.length(); at++) {
            depth += depthOf(text.charAt(at));
            if (depth == 0 && text.charAt(at) == ';') {
                return at + 1;
            }
        }
        return text.length();
    }

    private static int depthOf(char c) {
        return switch (c) {
            case '(', '[', '{' -> 1;
            case ')', ']', '}' -> -1;
            default -> 0;
        };
    }

    private static int skipBlank(String text, int from) {
        int at = from;
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) {
            at++;
        }
        return at;
    }

    private static int closing(String text, int open) {
        int depth = 0;
        for (int at = open; at < text.length(); at++) {
            depth += depthOf(text.charAt(at));
            if (depth == 0) {
                return at;
            }
        }
        throw new IllegalArgumentException("a bracket is never closed: " + text.substring(open));
    }

    private void blankTexts() {
        // the depth of the braces inside each template expression that is open
        Deque<Integer> templates = new ArrayDeque<>();
        int at = 0;
        while (at < code.length) {
            char c = code[at];
            if (c == '/' && peek(at + 1) == '/') {
                at = comment(at, lineEnd(at));
            } else if (c == '/' && peek(at + 1) == '*') {
                int end = source.indexOf("*/", at + 2);
                at = comment(at, end < 0 ? code.length : end + 2);
            } else if (c == '"' || c == '\'') {
                at = blank(at + 1, textEnd(at + 1, c)) + 1;
            } else if (c == '/' && startsRegex(at)) {
                at = blank(at + 1, regexEnd(at + 1)) + 1;
            } else if (c == '`' || c == '}' && !templates.isEmpty() && templates.peek() == 0) {
                if (c == '}') {
                    templates.pop();
                }
                at = templatePart(at + 1, templates);
            } else {
                if (!templates.isEmpty() && (c == '{' || c == '}')) {
                    templates.push(templates.pop() + depthOf(c));
                }
                at++;
            }
        }
    }

    /** Blanks a template string from {@code from} up to its end or to its next expression; the place to go on from. */
    private int templatePart(int from, Deque<Integer> templates) {
        int at = from;
        while (at < code.length && code[at] != '`') {
            if (code[at] == '$' && peek(at + 1) == '{') {
                blank(from, at);
                templates.push(0);
                return at + 2;
            }
            at += code[at] == '\\' ? 2 : 1;
        }
        return blank(from, at) + 1;
    }

    private int comment(int from, int end) {
        blank(from, end);
        System.arraycopy(code, from, withStrings, from, end - from);
        return end;
    }

    private int blank(int from, int end) {
        int last = Math.min(end, code.length);
        for (int at = from; at < last; at++) {
            if (code[at] != '\n') {
                code[at] = ' ';
            }
        }
        return last;
    }

    private char peek(int at) {
        return at < code.length ? source.charAt(at) : '\0';
    }

    private int lineEnd(int from) {
        int end = source.indexOf('\n', from);
        return end < 0 ? source.length() : end;
    }

    private int textEnd(int from, char quote) {
        int at = from;
        while (at < code.length && code[at] != quote) {
            at += code[at] == '\\' ? 2 : 1;
        }
        return at;
    }

    private int regexEnd(int from) {
        boolean set = false;
        int at = from;
        while (at < code.length && (set || code[at] != '/')) {
            if (code[at] == '[') {
                set = true;
            } else if (code[at] == ']') {
                set = false;
            }
            at += code[at] == '\\' ? 2 : 1;
        }
        return at;
    }

    /** Whether the slash at {@code at} starts a regular expression: a value cannot stand before it. */
    private boolean startsRegex(int at) {
        String before = String.valueOf(code, 0, at).stripTrailing();
        return before.isEmpty() || "(,=:[!&|?{};+-*%<>~^".indexOf(before.charAt(before.length() - 1)) >= 0
                || WORD_BEFORE_REGEX.matcher(before).find();
    }
}
