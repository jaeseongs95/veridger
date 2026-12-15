// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;

/**
 * Pure-JDK, zero-execution static source scanner for JavaScript/TypeScript tests (Jest, Vitest, {@code node:test},
 * and {@code veridgerCase(...)}). Mirrors {@code adapters/js/veridger-js-discover.js} lexing and key generation rules
 * identically so static scans and runtime adapters emit the same keys.
 */
final class JsSourceTestScanner {

    private static final Set<String> SUITE_NAMES = Set.of("describe", "fdescribe", "xdescribe", "suite", "context");
    private static final Set<String> TEST_NAMES = Set.of("it", "test", "fit", "xit", "xtest");
    private static final Set<String> DISABLED_CALLEES = Set.of("xdescribe", "xit", "xtest");
    private static final Set<String> DISABLED_MODIFIERS = Set.of("skip", "todo");
    private static final Set<String> CHAIN_MODIFIERS = Set.of(
            "skip", "only", "todo", "each", "for", "concurrent", "sequential",
            "shuffle", "fails", "skipIf", "runIf", "extend", "scoped");

    private enum TokType { IDENT, NUMBER, STRING, TEMPLATE, REGEX, PUNCT }

    private record Tok(TokType type, String value) {
    }

    private record SuiteFrame(String title, boolean disabled, int bodyDepth) {
    }

    private record CallExtras(String key, String name, List<String> tags, boolean disabled) {
    }

    private JsSourceTestScanner() {
    }

    static List<ScannedTestCase> scan(String source, String relativePath) {
        List<Tok> tokens = tokenize(source);
        String framework = detectFramework(tokens);
        List<ScannedTestCase> cases = new ArrayList<>();
        List<SuiteFrame> suiteStack = new ArrayList<>();
        int braceDepth = 0;
        int i = 0;

        while (i < tokens.size()) {
            Tok tok = tokens.get(i);
            if (tok.type == TokType.PUNCT && "{".equals(tok.value)) {
                braceDepth++;
                i++;
                continue;
            }
            if (tok.type == TokType.PUNCT && "}".equals(tok.value)) {
                braceDepth = Math.max(0, braceDepth - 1);
                while (!suiteStack.isEmpty() && braceDepth < suiteStack.getLast().bodyDepth) {
                    suiteStack.removeLast();
                }
                i++;
                continue;
            }

            Tok prev = i > 0 ? tokens.get(i - 1) : null;
            boolean isPropertyAccess = prev != null && prev.type == TokType.PUNCT && ".".equals(prev.value);
            if (!isPropertyAccess && tok.type == TokType.IDENT
                    && (SUITE_NAMES.contains(tok.value) || TEST_NAMES.contains(tok.value))) {
                boolean isSuite = SUITE_NAMES.contains(tok.value);
                boolean disabled = DISABLED_CALLEES.contains(tok.value);
                int j = i + 1;

                while (j + 1 < tokens.size()
                        && tokens.get(j).type == TokType.PUNCT && ".".equals(tokens.get(j).value)
                        && tokens.get(j + 1).type == TokType.IDENT && CHAIN_MODIFIERS.contains(tokens.get(j + 1).value)) {
                    String mod = tokens.get(j + 1).value;
                    if (DISABLED_MODIFIERS.contains(mod)) {
                        disabled = true;
                    }
                    j += 2;
                    if (("each".equals(mod) || "for".equals(mod) || "skipIf".equals(mod) || "runIf".equals(mod))
                            && j < tokens.size() && tokens.get(j).type == TokType.PUNCT && "(".equals(tokens.get(j).value)) {
                        j = skipBalanced(tokens, j, "(", ")");
                    } else if ("each".equals(mod) && j < tokens.size()
                            && (tokens.get(j).type == TokType.STRING || tokens.get(j).type == TokType.TEMPLATE)) {
                        j++;
                    }
                }

                if (j < tokens.size() && tokens.get(j).type == TokType.PUNCT && "(".equals(tokens.get(j).value)) {
                    Tok titleTok = j + 1 < tokens.size() ? tokens.get(j + 1) : null;
                    if (titleTok != null && titleTok.type == TokType.STRING && !titleTok.value.isBlank()) {
                        String title = titleTok.value.strip();
                        boolean inheritedDisabled = disabled || suiteStack.stream().anyMatch(s -> s.disabled);
                        if (isSuite) {
                            int openBrace = findSuiteBodyOpenBrace(tokens, j);
                            if (openBrace >= 0) {
                                suiteStack.add(new SuiteFrame(title, inheritedDisabled, braceDepth + 1));
                                i = openBrace;
                                continue;
                            }
                        } else {
                            int callEnd = skipBalanced(tokens, j, "(", ")");
                            CallExtras extras = parseTestCallExtras(tokens, j, callEnd);
                            StringBuilder full = new StringBuilder();
                            for (SuiteFrame s : suiteStack) {
                                full.append(s.title).append(' ');
                            }
                            full.append(title);
                            String key = extras.key != null && !extras.key.isBlank() ? extras.key : full.toString();
                            String name = extras.name != null && !extras.name.isBlank() ? extras.name : title;
                            cases.add(new ScannedTestCase(SourceScanLanguage.JS, key, framework, name, relativePath,
                                    extras.tags, inheritedDisabled || extras.disabled));
                            i = callEnd;
                            continue;
                        }
                    }
                }
            }
            i++;
        }
        return cases;
    }

    private static String detectFramework(List<Tok> tokens) {
        for (Tok tok : tokens) {
            if (tok.type == TokType.STRING) {
                if ("vitest".equals(tok.value) || tok.value.startsWith("vitest/")) {
                    return "vitest";
                }
                if ("node:test".equals(tok.value)) {
                    return "node-test";
                }
            }
        }
        return "jest";
    }

    private static int findSuiteBodyOpenBrace(List<Tok> tokens, int openParenIndex) {
        int parenDepth = 0;
        for (int k = openParenIndex; k < tokens.size(); k++) {
            Tok tok = tokens.get(k);
            if (tok.type == TokType.PUNCT) {
                if ("(".equals(tok.value)) {
                    parenDepth++;
                } else if (")".equals(tok.value)) {
                    parenDepth--;
                    if (parenDepth == 0) {
                        return -1;
                    }
                } else if ("{".equals(tok.value) && parenDepth == 1) {
                    return k;
                }
            }
        }
        return -1;
    }

    private static CallExtras parseTestCallExtras(List<Tok> tokens, int openParenIndex, int callEndIndex) {
        String key = null;
        String name = null;
        List<String> tags = List.of();
        boolean disabled = false;
        int parenDepth = 0;
        int braceDepth = 0;
        int argIndex = 0;

        for (int k = openParenIndex + 1; k < callEndIndex - 1; k++) {
            Tok tok = tokens.get(k);
            if (tok.type == TokType.PUNCT) {
                if ("(".equals(tok.value)) {
                    parenDepth++;
                } else if (")".equals(tok.value)) {
                    parenDepth = Math.max(0, parenDepth - 1);
                } else if ("{".equals(tok.value)) {
                    if (parenDepth == 0 && braceDepth == 0 && argIndex == 1) {
                        int objEnd = skipBalanced(tokens, k, "{", "}");
                        Map<String, Object> opts = parseSimpleObjectLiteral(tokens, k, objEnd);
                        if (isTruthyOption(opts.get("skip")) || isTruthyOption(opts.get("todo"))) {
                            disabled = true;
                        }
                        k = objEnd - 1;
                        continue;
                    }
                    braceDepth++;
                } else if ("}".equals(tok.value)) {
                    braceDepth = Math.max(0, braceDepth - 1);
                } else if (",".equals(tok.value) && parenDepth == 0 && braceDepth == 0) {
                    argIndex++;
                }
                continue;
            }
            if (parenDepth == 0 && braceDepth == 0 && tok.type == TokType.IDENT && "veridgerCase".equals(tok.value)
                    && k + 2 < callEndIndex
                    && tokens.get(k + 1).type == TokType.PUNCT && "(".equals(tokens.get(k + 1).value)
                    && tokens.get(k + 2).type == TokType.PUNCT && "{".equals(tokens.get(k + 2).value)) {
                int objEnd = skipBalanced(tokens, k + 2, "{", "}");
                Map<String, Object> meta = parseSimpleObjectLiteral(tokens, k + 2, objEnd);
                if (meta.get("key") instanceof String s && !s.isBlank()) {
                    key = s.strip();
                }
                if (meta.get("name") instanceof String s && !s.isBlank()) {
                    name = s.strip();
                }
                if (meta.get("tags") instanceof List<?> list) {
                    List<String> extracted = new ArrayList<>();
                    for (Object item : list) {
                        if (item instanceof String s && !s.isBlank()) {
                            extracted.add(s.strip());
                        }
                    }
                    tags = extracted;
                }
            }
        }
        return new CallExtras(key, name, tags, disabled);
    }

    private static boolean isTruthyOption(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof String s && !s.isEmpty());
    }

    private static Map<String, Object> parseSimpleObjectLiteral(List<Tok> tokens, int openBraceIndex, int endIndex) {
        Map<String, Object> out = new LinkedHashMap<>();
        int k = openBraceIndex + 1;
        while (k < endIndex - 1) {
            Tok keyTok = tokens.get(k);
            if ((keyTok.type == TokType.IDENT || keyTok.type == TokType.STRING)
                    && k + 2 < endIndex - 1
                    && tokens.get(k + 1).type == TokType.PUNCT && ":".equals(tokens.get(k + 1).value)) {
                String prop = keyTok.value;
                Tok valTok = tokens.get(k + 2);
                if (valTok.type == TokType.STRING) {
                    out.put(prop, valTok.value);
                    k += 3;
                } else if (valTok.type == TokType.IDENT && ("true".equals(valTok.value) || "false".equals(valTok.value))) {
                    out.put(prop, "true".equals(valTok.value));
                    k += 3;
                } else if (valTok.type == TokType.PUNCT && "[".equals(valTok.value)) {
                    int arrEnd = skipBalanced(tokens, k + 2, "[", "]");
                    List<String> items = new ArrayList<>();
                    for (int m = k + 3; m < arrEnd - 1; m++) {
                        if (tokens.get(m).type == TokType.STRING && !tokens.get(m).value.isBlank()) {
                            items.add(tokens.get(m).value.strip());
                        }
                    }
                    out.put(prop, items);
                    k = arrEnd;
                } else {
                    k += 3;
                }
                continue;
            }
            k++;
        }
        return out;
    }

    private static int skipBalanced(List<Tok> tokens, int index, String openChar, String closeChar) {
        int depth = 0;
        int i = index;
        while (i < tokens.size()) {
            Tok tok = tokens.get(i);
            if (tok.type == TokType.PUNCT && Objects.equals(openChar, tok.value)) {
                depth++;
            } else if (tok.type == TokType.PUNCT && Objects.equals(closeChar, tok.value)) {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
            i++;
        }
        return i;
    }

    private static List<Tok> tokenize(String source) {
        List<Tok> tokens = new ArrayList<>();
        int len = source.length();
        int i = 0;
        while (i < len) {
            char ch = source.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                i++;
                continue;
            }
            if (ch == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < len && source.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (ch == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(len, i + 2);
                continue;
            }
            if (ch == '\'' || ch == '"') {
                StringBuilder sb = new StringBuilder();
                i = readQuotedString(source, i, ch, sb);
                tokens.add(new Tok(TokType.STRING, sb.toString()));
                continue;
            }
            if (ch == '`') {
                StringBuilder sb = new StringBuilder();
                boolean[] dynamic = {false};
                i = readTemplateLiteral(source, i, sb, dynamic);
                tokens.add(new Tok(dynamic[0] ? TokType.TEMPLATE : TokType.STRING, sb.toString()));
                continue;
            }
            if (isIdentStart(ch)) {
                int start = i++;
                while (i < len && isIdentPart(source.charAt(i))) {
                    i++;
                }
                tokens.add(new Tok(TokType.IDENT, source.substring(start, i)));
                continue;
            }
            if (ch >= '0' && ch <= '9') {
                int start = i++;
                while (i < len && (isIdentPart(source.charAt(i)) || source.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Tok(TokType.NUMBER, source.substring(start, i)));
                continue;
            }
            if (ch == '/' && mayStartRegex(tokens)) {
                i = skipRegexLiteral(source, i);
                tokens.add(new Tok(TokType.REGEX, ""));
                continue;
            }
            if ("{}().,;[]:=!&|^~+-*%<>?".indexOf(ch) >= 0) {
                tokens.add(new Tok(TokType.PUNCT, String.valueOf(ch)));
            }
            i++;
        }
        return tokens;
    }

    private static boolean isIdentStart(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || ch == '_' || ch == '$';
    }

    private static boolean isIdentPart(char ch) {
        return isIdentStart(ch) || (ch >= '0' && ch <= '9');
    }

    private static boolean mayStartRegex(List<Tok> tokens) {
        if (tokens.isEmpty()) {
            return true;
        }
        Tok prev = tokens.getLast();
        if (prev.type == TokType.PUNCT) {
            return !".".equals(prev.value) && !")".equals(prev.value) && !"]".equals(prev.value)
                    && !"}".equals(prev.value);
        }
        if (prev.type == TokType.IDENT) {
            return "return".equals(prev.value) || "throw".equals(prev.value) || "case".equals(prev.value)
                    || "in".equals(prev.value) || "of".equals(prev.value) || "typeof".equals(prev.value)
                    || "void".equals(prev.value) || "delete".equals(prev.value)
                    || "await".equals(prev.value) || "yield".equals(prev.value);
        }
        return false;
    }

    private static int skipRegexLiteral(String source, int start) {
        int len = source.length();
        int i = start + 1;
        boolean inClass = false;
        while (i < len) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '\n' || c == '\r') {
                return i;
            }
            if (c == '[') {
                inClass = true;
            } else if (c == ']') {
                inClass = false;
            } else if (c == '/' && !inClass) {
                i++;
                while (i < len && isIdentPart(source.charAt(i))) {
                    i++;
                }
                return i;
            }
            i++;
        }
        return i;
    }

    private static int readQuotedString(String source, int start, char quote, StringBuilder out) {
        int len = source.length();
        int i = start + 1;
        while (i < len) {
            char c = source.charAt(i++);
            if (c == quote) {
                return i;
            }
            if (c == '\\' && i < len) {
                char esc = source.charAt(i++);
                switch (esc) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case '\\' -> out.append('\\');
                    case '\'' -> out.append('\'');
                    case '"' -> out.append('"');
                    case 'u' -> {
                        if (i + 4 <= len) {
                            String hex = source.substring(i, i + 4);
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {
                                out.append('u');
                            }
                        } else {
                            out.append('u');
                        }
                    }
                    default -> out.append(esc);
                }
            } else {
                out.append(c);
            }
        }
        return i;
    }

    private static int readTemplateLiteral(String source, int start, StringBuilder out, boolean[] dynamic) {
        int len = source.length();
        int i = start + 1;
        while (i < len) {
            char c = source.charAt(i++);
            if (c == '`') {
                return i;
            }
            if (c == '\\' && i < len) {
                out.append(source.charAt(i++));
                continue;
            }
            if (c == '$' && i < len && source.charAt(i) == '{') {
                dynamic[0] = true;
                i++;
                int depth = 1;
                while (i < len && depth > 0) {
                    char inner = source.charAt(i++);
                    if (inner == '{') {
                        depth++;
                    } else if (inner == '}') {
                        depth--;
                    }
                }
                continue;
            }
            out.append(c);
        }
        return i;
    }
}
