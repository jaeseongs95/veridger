// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;

/**
 * Pure-JDK, zero-execution static source scanner for Python test files (pytest, {@code unittest}, and
 * {@code @veridger_case}). Produces case keys identical to {@code adapters/pytest/veridger_pytest.py}
 * ({@code module.path.ClassName.test_method} or {@code module.path.test_function}) without importing or running
 * Python code.
 */
final class PythonSourceTestScanner {

    private static final Set<String> BUILTIN_MARKERS = Set.of(
            "parametrize", "skip", "skipif", "xfail", "usefixtures", "filterwarnings",
            "tryfirst", "trylast", "flaky", "rerun");

    private record ClassFrame(String name, int indent, boolean testContainer, boolean disabled, List<String> tags) {
    }

    private record DecoratorMeta(String key, String name, List<String> tags, boolean disabled) {
    }

    private PythonSourceTestScanner() {
    }

    static List<ScannedTestCase> scan(String source, String relativePath) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        String content = source.charAt(0) == '\uFEFF' ? source.substring(1) : source;
        List<String> lines = splitLogicalLines(content);
        boolean sawPytest = false;
        boolean sawUnittest = false;
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.startsWith("import pytest") || trimmed.startsWith("from pytest")
                    || trimmed.contains("@pytest.mark.")) {
                sawPytest = true;
            }
            if (trimmed.startsWith("import unittest") || trimmed.startsWith("from unittest")) {
                sawUnittest = true;
            }
        }
        String defaultFramework = sawUnittest && !sawPytest ? "unittest" : "pytest";
        String modulePrefix = modulePrefix(relativePath);

        List<ScannedTestCase> cases = new ArrayList<>();
        Deque<ClassFrame> classStack = new ArrayDeque<>();
        List<String> pendingDecorators = new ArrayList<>();
        int activeDefIndent = -1;

        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            int indent = leadingSpaces(line);
            String trimmed = line.strip();
            if (trimmed.startsWith("#")) {
                continue;
            }

            if (activeDefIndent >= 0) {
                if (indent > activeDefIndent) {
                    continue;
                }
                activeDefIndent = -1;
            }

            while (!classStack.isEmpty() && indent <= classStack.peek().indent) {
                classStack.pop();
            }

            if (trimmed.startsWith("@")) {
                pendingDecorators.add(trimmed);
                continue;
            }

            if (trimmed.startsWith("class ") && trimmed.endsWith(":")) {
                String header = trimmed.substring("class ".length(), trimmed.length() - 1).strip();
                int lparen = header.indexOf('(');
                String className = (lparen >= 0 ? header.substring(0, lparen) : header).strip();
                String bases = lparen >= 0 ? header.substring(lparen + 1) : "";
                boolean isTestClass = className.startsWith("Test")
                        || bases.contains("TestCase");
                DecoratorMeta meta = parseDecorators(pendingDecorators);
                boolean parentDisabled = !classStack.isEmpty() && classStack.peek().disabled;
                List<String> tags = new ArrayList<>();
                if (!classStack.isEmpty()) {
                    tags.addAll(classStack.peek().tags);
                }
                tags.addAll(meta.tags);
                classStack.push(new ClassFrame(className, indent, isTestClass, parentDisabled || meta.disabled, tags));
                pendingDecorators.clear();
                continue;
            }

            String funcHeader = null;
            if (trimmed.startsWith("def ")) {
                funcHeader = trimmed.substring("def ".length()).strip();
            } else if (trimmed.startsWith("async def ")) {
                funcHeader = trimmed.substring("async def ".length()).strip();
            }

            if (funcHeader != null) {
                activeDefIndent = indent;
                int lparen = funcHeader.indexOf('(');
                String funcName = (lparen >= 0 ? funcHeader.substring(0, lparen) : funcHeader).strip();
                DecoratorMeta meta = parseDecorators(pendingDecorators);
                pendingDecorators.clear();

                boolean insideTopLevel = classStack.isEmpty() && indent == 0;
                boolean insideTestClass = !classStack.isEmpty() && classStack.peek().testContainer
                        && indent > classStack.peek().indent;
                if (funcName.startsWith("test_") && (insideTopLevel || insideTestClass)) {
                    StringBuilder defaultKey = new StringBuilder();
                    if (!modulePrefix.isEmpty()) {
                        defaultKey.append(modulePrefix).append('.');
                    }
                    if (!classStack.isEmpty()) {
                        List<ClassFrame> hierarchy = new ArrayList<>(classStack);
                        for (int idx = hierarchy.size() - 1; idx >= 0; idx--) {
                            defaultKey.append(hierarchy.get(idx).name).append('.');
                        }
                    }
                    defaultKey.append(funcName);
                    String key = meta.key != null && !meta.key.isBlank() ? meta.key : defaultKey.toString();
                    String name = meta.name != null && !meta.name.isBlank() ? meta.name : funcName;
                    boolean disabled = meta.disabled || (!classStack.isEmpty() && classStack.peek().disabled);
                    List<String> tags = new ArrayList<>();
                    if (!classStack.isEmpty()) {
                        tags.addAll(classStack.peek().tags);
                    }
                    tags.addAll(meta.tags);
                    cases.add(new ScannedTestCase(SourceScanLanguage.PYTHON, key, defaultFramework, name,
                            relativePath, tags, disabled));
                }
                continue;
            }

            // Non-decorator, non-class, non-def statement clears stray pending decorators
            pendingDecorators.clear();
        }
        return cases;
    }

    private static String modulePrefix(String relativePath) {
        if (relativePath == null) {
            return "";
        }
        String p = relativePath.replace('\\', '/');
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if (p.endsWith(".py")) {
            return p.substring(0, p.length() - 3).replace('/', '.');
        }
        return p;
    }

    private static DecoratorMeta parseDecorators(List<String> decorators) {
        String key = null;
        String name = null;
        List<String> tags = new ArrayList<>();
        boolean disabled = false;

        for (String dec : decorators) {
            String expr = dec.startsWith("@") ? dec.substring(1).strip() : dec.strip();
            int lparen = expr.indexOf('(');
            String callee = (lparen >= 0 ? expr.substring(0, lparen) : expr).strip();
            String args = lparen >= 0 && expr.endsWith(")") ? expr.substring(lparen + 1, expr.length() - 1) : "";

            if ("veridger_case".equals(callee) || callee.endsWith(".veridger_case")) {
                String k = extractKeywordString(args, "key");
                if (k != null && !k.isBlank()) {
                    key = k;
                }
                String n = extractKeywordString(args, "name");
                if (n != null && !n.isBlank()) {
                    name = n;
                }
                tags.addAll(extractKeywordStringList(args, "tags"));
            } else if ("pytest.mark.skip".equals(callee) || "unittest.skip".equals(callee) || "skip".equals(callee)) {
                disabled = true;
            } else if ("pytest.mark.skipif".equals(callee) || "unittest.skipIf".equals(callee)) {
                String trimmedArgs = args.strip();
                if ("True".equals(trimmedArgs) || trimmedArgs.startsWith("True,") || trimmedArgs.startsWith("True ")) {
                    disabled = true;
                }
            } else if (callee.startsWith("pytest.mark.")) {
                String marker = callee.substring("pytest.mark.".length()).strip();
                if (!marker.isEmpty() && !BUILTIN_MARKERS.contains(marker) && marker.indexOf('.') < 0) {
                    tags.add(marker);
                }
            }
        }
        return new DecoratorMeta(key, name, tags, disabled);
    }

    private static String extractKeywordString(String args, String keyword) {
        int valStart = findKeywordArgValueStart(args, keyword);
        if (valStart < 0) {
            return null;
        }
        int valEnd = findArgEnd(args, valStart, args.length());
        return parsePyStringSlice(args, valStart, valEnd);
    }

    private static List<String> extractKeywordStringList(String args, String keyword) {
        int valStart = findKeywordArgValueStart(args, keyword);
        if (valStart < 0) {
            return List.of();
        }
        int valEnd = findArgEnd(args, valStart, args.length());
        int start = skipWhitespace(args, valStart, valEnd);
        int end = trimEndWhitespace(args, start, valEnd);
        if (start >= end) {
            return List.of();
        }
        char ch = args.charAt(start);
        if (ch == '[' || ch == '(' || ch == '{') {
            char close = ch == '[' ? ']' : (ch == '(' ? ')' : '}');
            int matching = findMatchingBracket(args, start, end, ch, close);
            if (matching < 0) {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            int itemStart = start + 1;
            while (itemStart < matching) {
                int itemEnd = findArgEnd(args, itemStart, matching);
                String parsed = parsePyStringSlice(args, itemStart, itemEnd);
                if (parsed != null && !parsed.isBlank()) {
                    out.add(parsed.strip());
                }
                itemStart = itemEnd + 1;
            }
            return out;
        }
        String single = parsePyStringSlice(args, start, end);
        return single == null || single.isBlank() ? List.of() : List.of(single.strip());
    }

    private static String parsePyStringSlice(String source, int start, int endExclusive) {
        int s = skipWhitespace(source, start, endExclusive);
        int e = trimEndWhitespace(source, s, endExclusive);
        if (s >= e) {
            return null;
        }
        while (s < e && source.charAt(s) == '(') {
            int close = findMatchingBracket(source, s, e, '(', ')');
            if (close == e - 1) {
                s = skipWhitespace(source, s + 1, close);
                e = trimEndWhitespace(source, s, close);
            } else {
                break;
            }
        }
        if (s >= e) {
            return null;
        }
        StringBuilder combined = new StringBuilder();
        int i = s;
        boolean sawAtom = false;
        while (i < e) {
            int next = readPyStringAtom(source, i, e, combined);
            if (next < 0) {
                return null;
            }
            sawAtom = true;
            i = skipWhitespace(source, next, e);
        }
        return sawAtom ? combined.toString() : null;
    }

    private static int readPyStringAtom(String source, int start, int endExclusive, StringBuilder out) {
        int i = start;
        boolean raw = false;
        char c = source.charAt(i);
        if ((c == 'r' || c == 'R' || c == 'u' || c == 'U') && i + 1 < endExclusive) {
            char next = source.charAt(i + 1);
            if (next == '\'' || next == '"') {
                raw = (c == 'r' || c == 'R');
                i++;
                c = next;
            }
        }
        if (c != '\'' && c != '"') {
            return -1;
        }
        char quote = c;
        boolean triple = i + 2 < endExclusive && source.charAt(i + 1) == quote && source.charAt(i + 2) == quote;
        if (triple) {
            i += 3;
            while (i < endExclusive) {
                char cur = source.charAt(i);
                if (cur == quote && i + 2 < endExclusive
                        && source.charAt(i + 1) == quote && source.charAt(i + 2) == quote) {
                    return i + 3;
                }
                if (cur == '\\' && i + 1 < endExclusive) {
                    if (raw) {
                        out.append('\\').append(source.charAt(i + 1));
                        i += 2;
                    } else {
                        i = appendPyEscape(source, i + 1, endExclusive, out);
                    }
                } else {
                    out.append(cur);
                    i++;
                }
            }
            return -1;
        }
        i++;
        while (i < endExclusive) {
            char cur = source.charAt(i++);
            if (cur == quote) {
                return i;
            }
            if (cur == '\\' && i < endExclusive) {
                if (raw) {
                    out.append('\\').append(source.charAt(i++));
                } else {
                    i = appendPyEscape(source, i, endExclusive, out);
                }
            } else {
                out.append(cur);
            }
        }
        return -1;
    }

    private static int appendPyEscape(String source, int index, int endExclusive, StringBuilder out) {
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

    private static int findArgEnd(String source, int start, int endExclusive) {
        int depth = 0;
        int i = start;
        while (i < endExclusive) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipAnyPyString(source, i, endExclusive);
                continue;
            }
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth = Math.max(0, depth - 1);
            } else if (c == ',' && depth == 0) {
                return i;
            }
            i++;
        }
        return endExclusive;
    }

    private static int findMatchingBracket(String source, int openIndex, int endExclusive, char open, char close) {
        int depth = 0;
        int i = openIndex;
        while (i < endExclusive) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipAnyPyString(source, i, endExclusive);
                continue;
            }
            if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static int skipAnyPyString(String source, int start, int endExclusive) {
        char quote = source.charAt(start);
        if (start + 2 < endExclusive && source.charAt(start + 1) == quote && source.charAt(start + 2) == quote) {
            return Math.min(endExclusive, skipTripleQuoted(source, start, quote));
        }
        return Math.min(endExclusive, skipPyString(source, start));
    }

    private static int skipWhitespace(String source, int start, int endExclusive) {
        int i = start;
        while (i < endExclusive && Character.isWhitespace(source.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int trimEndWhitespace(String source, int start, int endExclusive) {
        int e = endExclusive;
        while (e > start && Character.isWhitespace(source.charAt(e - 1))) {
            e--;
        }
        return e;
    }

    private static int findKeywordArgValueStart(String args, String keyword) {
        int len = args.length();
        int depth = 0;
        int i = 0;
        while (i < len) {
            char c = args.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipAnyPyString(args, i, len);
                continue;
            }
            if (c == '(' || c == '[' || c == '{') {
                depth++;
                i++;
                continue;
            }
            if (c == ')' || c == ']' || c == '}') {
                depth = Math.max(0, depth - 1);
                i++;
                continue;
            }
            if (depth == 0 && isPyIdentStart(c)) {
                int start = i++;
                while (i < len && isPyIdentPart(args.charAt(i))) {
                    i++;
                }
                String ident = args.substring(start, i);
                int j = i;
                while (j < len && Character.isWhitespace(args.charAt(j))) {
                    j++;
                }
                if (Objects.equals(ident, keyword) && j < len && args.charAt(j) == '='
                        && (j + 1 >= len || args.charAt(j + 1) != '=')) {
                    j++;
                    while (j < len && Character.isWhitespace(args.charAt(j))) {
                        j++;
                    }
                    return j < len ? j : -1;
                }
                continue;
            }
            i++;
        }
        return -1;
    }

    /**
     * Joins physical Python lines into logical statements while stripping comments and skipping multi-line triple-quoted
     * strings cleanly so decorators and class/def signatures spanning multiple lines parse reliably.
     */
    private static List<String> splitLogicalLines(String source) {
        List<String> logical = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int parenDepth = 0;
        int len = source.length();
        int i = 0;

        while (i < len) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"') {
                boolean triple = i + 2 < len && source.charAt(i + 1) == c && source.charAt(i + 2) == c;
                if (triple) {
                    int end = skipTripleQuoted(source, i, c);
                    // Preserve triple-quoted strings inside parenthesized expressions (e.g. decorators),
                    // replace standalone docstrings with a space to keep indentation clean
                    if (parenDepth > 0) {
                        current.append(source, i, end);
                    } else {
                        current.append(' ');
                    }
                    i = end;
                    continue;
                }
                int end = skipPyString(source, i);
                current.append(source, i, end);
                i = end;
                continue;
            }
            if (c == '#') {
                while (i < len && source.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '(' || c == '[' || c == '{') {
                parenDepth++;
                current.append(c);
                i++;
                continue;
            }
            if (c == ')' || c == ']' || c == '}') {
                parenDepth = Math.max(0, parenDepth - 1);
                current.append(c);
                i++;
                continue;
            }
            if (c == '\r') {
                i++;
                continue;
            }
            if (c == '\n') {
                if (parenDepth == 0) {
                    logical.add(current.toString());
                    current.setLength(0);
                } else {
                    current.append(' ');
                }
                i++;
                continue;
            }
            current.append(c);
            i++;
        }
        if (current.length() > 0) {
            logical.add(current.toString());
        }
        return logical;
    }

    private static int skipTripleQuoted(String source, int start, char quote) {
        int len = source.length();
        int i = start + 3;
        while (i < len) {
            if (source.charAt(i) == '\\') {
                i += 2;
                continue;
            }
            if (source.charAt(i) == quote && i + 2 < len && source.charAt(i + 1) == quote
                    && source.charAt(i + 2) == quote) {
                return i + 3;
            }
            i++;
        }
        return len;
    }

    private static int skipPyString(String source, int start) {
        char quote = source.charAt(start);
        int len = source.length();
        int i = start + 1;
        while (i < len) {
            char c = source.charAt(i++);
            if (c == '\\' && i < len) {
                i++;
                continue;
            }
            if (c == quote || c == '\n') {
                return i;
            }
        }
        return len;
    }

    private static int leadingSpaces(String line) {
        int count = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') {
                count++;
            } else if (c == '\t') {
                count += 4;
            } else {
                break;
            }
        }
        return count;
    }

    private static boolean isPyIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isPyIdentPart(char c) {
        return isPyIdentStart(c) || (c >= '0' && c <= '9');
    }
}
