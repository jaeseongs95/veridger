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
    private static final int MAX_TEMPLATE_DEPTH = 64;

    private enum TokType { IDENT, NUMBER, STRING, TEMPLATE, REGEX, PUNCT }

    private record Tok(TokType type, String value) {
    }

    private record ArgSlice(int start, int end) {
    }

    private record SuiteFrame(String title, boolean disabled, List<String> tags, int bodyDepth) {
    }

    private record SuiteCallInfo(int bodyOpenBrace, boolean optionsDisabled) {
    }

    private record CallbackInfo(String param, int bodyOpenBrace, int bodyEnd) {
    }

    private record CallExtras(
            String key,
            String name,
            List<String> tags,
            boolean disabled,
            String callbackParam,
            int callbackBodyOpenBrace,
            int callbackBodyEnd) {
    }

    private JsSourceTestScanner() {
    }

    static List<ScannedTestCase> scan(String source, String relativePath) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        String content = source.charAt(0) == '\uFEFF' ? source.substring(1) : source;
        List<Tok> tokens = tokenize(content);
        String framework = detectFramework(tokens);
        List<ScannedTestCase> cases = new ArrayList<>();
        List<SuiteFrame> suiteStack = new ArrayList<>();
        scanRange(tokens, 0, tokens.size(), suiteStack, null, framework, relativePath, cases);
        return cases;
    }

    private static void scanRange(List<Tok> tokens, int startIdx, int endIdx, List<SuiteFrame> suiteStack,
            String subtestReceiver, String framework, String relativePath, List<ScannedTestCase> outCases) {
        int braceDepth = 0;
        int i = startIdx;
        int baseSuiteCount = suiteStack.size();

        while (i < endIdx) {
            Tok tok = tokens.get(i);
            if (tok.type == TokType.PUNCT && "{".equals(tok.value)) {
                braceDepth++;
                i++;
                continue;
            }
            if (tok.type == TokType.PUNCT && "}".equals(tok.value)) {
                braceDepth = Math.max(0, braceDepth - 1);
                while (suiteStack.size() > baseSuiteCount && braceDepth < suiteStack.getLast().bodyDepth) {
                    suiteStack.removeLast();
                }
                i++;
                continue;
            }

            boolean matched = false;
            boolean isSuite = false;
            boolean disabled = false;

            if (subtestReceiver != null) {
                boolean hasReceiver = i >= startIdx + 2
                        && tokens.get(i - 2).type == TokType.IDENT
                        && Objects.equals(subtestReceiver, tokens.get(i - 2).value)
                        && tokens.get(i - 1).type == TokType.PUNCT && ".".equals(tokens.get(i - 1).value)
                        && tok.type == TokType.IDENT && "test".equals(tok.value);
                boolean receiverIsProperty = i >= startIdx + 3
                        && tokens.get(i - 3).type == TokType.PUNCT && ".".equals(tokens.get(i - 3).value);
                if (hasReceiver && !receiverIsProperty) {
                    matched = true;
                }
            } else {
                Tok prev = i > startIdx ? tokens.get(i - 1) : null;
                boolean isPropertyAccess = prev != null && prev.type == TokType.PUNCT && ".".equals(prev.value);
                if (!isPropertyAccess && tok.type == TokType.IDENT
                        && (SUITE_NAMES.contains(tok.value) || TEST_NAMES.contains(tok.value))) {
                    matched = true;
                    isSuite = SUITE_NAMES.contains(tok.value);
                    disabled = DISABLED_CALLEES.contains(tok.value);
                }
            }

            if (matched) {
                int j = i + 1;
                while (j + 1 < endIdx
                        && tokens.get(j).type == TokType.PUNCT && ".".equals(tokens.get(j).value)
                        && tokens.get(j + 1).type == TokType.IDENT && CHAIN_MODIFIERS.contains(tokens.get(j + 1).value)) {
                    String mod = tokens.get(j + 1).value;
                    if (DISABLED_MODIFIERS.contains(mod)) {
                        disabled = true;
                    }
                    j += 2;
                    if (("each".equals(mod) || "for".equals(mod) || "skipIf".equals(mod) || "runIf".equals(mod))
                            && j < endIdx && tokens.get(j).type == TokType.PUNCT && "(".equals(tokens.get(j).value)) {
                        j = skipBalanced(tokens, j, "(", ")");
                    } else if ("each".equals(mod) && j < endIdx
                            && (tokens.get(j).type == TokType.STRING || tokens.get(j).type == TokType.TEMPLATE)) {
                        j++;
                    }
                }

                if (j < endIdx && tokens.get(j).type == TokType.PUNCT && "(".equals(tokens.get(j).value)) {
                    Tok titleTok = j + 1 < endIdx ? tokens.get(j + 1) : null;
                    if (titleTok != null && titleTok.type == TokType.STRING && !titleTok.value.isBlank()) {
                        String title = titleTok.value.strip();
                        boolean inheritedDisabled = disabled || suiteStack.stream().anyMatch(s -> s.disabled);
                        if (isSuite) {
                            SuiteCallInfo suiteInfo = parseSuiteCall(tokens, j);
                            if (suiteInfo.bodyOpenBrace >= 0 && suiteInfo.bodyOpenBrace < endIdx) {
                                suiteStack.add(new SuiteFrame(
                                        title,
                                        inheritedDisabled || suiteInfo.optionsDisabled,
                                        List.of(),
                                        braceDepth + 1));
                                i = suiteInfo.bodyOpenBrace;
                                continue;
                            }
                        } else {
                            int callEnd = skipBalanced(tokens, j, "(", ")");
                            CallExtras extras = parseTestCallExtras(tokens, j, callEnd);
                            List<String> combinedTags = new ArrayList<>();
                            for (SuiteFrame frame : suiteStack) {
                                combinedTags.addAll(frame.tags);
                            }
                            combinedTags.addAll(extras.tags);
                            boolean effectiveDisabled = inheritedDisabled || extras.disabled;

                            if (extras.callbackParam != null && extras.callbackBodyOpenBrace >= 0
                                    && extras.callbackBodyEnd <= callEnd) {
                                List<ScannedTestCase> nestedCases = new ArrayList<>();
                                suiteStack.add(new SuiteFrame(title, effectiveDisabled, extras.tags, -1));
                                scanRange(tokens, extras.callbackBodyOpenBrace + 1, extras.callbackBodyEnd - 1,
                                        suiteStack, extras.callbackParam, framework, relativePath, nestedCases);
                                suiteStack.removeLast();
                                if (!nestedCases.isEmpty()) {
                                    outCases.addAll(nestedCases);
                                    i = callEnd;
                                    continue;
                                }
                            }

                            StringBuilder full = new StringBuilder();
                            for (SuiteFrame s : suiteStack) {
                                full.append(s.title).append(' ');
                            }
                            full.append(title);
                            String key = extras.key != null && !extras.key.isBlank() ? extras.key : full.toString();
                            String name = extras.name != null && !extras.name.isBlank() ? extras.name : title;
                            outCases.add(new ScannedTestCase(SourceScanLanguage.JS, key, framework, name, relativePath,
                                    List.copyOf(combinedTags), effectiveDisabled));
                            i = callEnd;
                            continue;
                        }
                    }
                }
            }
            i++;
        }
    }

    private static String detectFramework(List<Tok> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            Tok tok = tokens.get(i);
            if (tok.type == TokType.STRING && isModuleImportTarget(tokens, i)) {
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

    private static boolean isModuleImportTarget(List<Tok> tokens, int stringIndex) {
        if (stringIndex <= 0) {
            return false;
        }
        Tok prev = tokens.get(stringIndex - 1);
        if (prev.type == TokType.IDENT && ("from".equals(prev.value) || "import".equals(prev.value))) {
            return true;
        }
        if (stringIndex >= 2 && prev.type == TokType.PUNCT && "(".equals(prev.value)) {
            Tok caller = tokens.get(stringIndex - 2);
            return caller.type == TokType.IDENT && ("require".equals(caller.value) || "import".equals(caller.value));
        }
        return false;
    }

    private static List<ArgSlice> splitTopLevelArgs(List<Tok> tokens, int openParenIndex, int callEndIndex) {
        List<ArgSlice> args = new ArrayList<>();
        int parenDepth = 0;
        int braceDepth = 0;
        int bracketDepth = 0;
        int start = openParenIndex + 1;
        int limit = Math.max(start, callEndIndex - 1);
        for (int k = start; k < limit; k++) {
            Tok tok = tokens.get(k);
            if (tok.type == TokType.PUNCT) {
                if ("(".equals(tok.value)) {
                    parenDepth++;
                } else if (")".equals(tok.value)) {
                    parenDepth = Math.max(0, parenDepth - 1);
                } else if ("{".equals(tok.value)) {
                    braceDepth++;
                } else if ("}".equals(tok.value)) {
                    braceDepth = Math.max(0, braceDepth - 1);
                } else if ("[".equals(tok.value)) {
                    bracketDepth++;
                } else if ("]".equals(tok.value)) {
                    bracketDepth = Math.max(0, bracketDepth - 1);
                } else if (",".equals(tok.value) && parenDepth == 0 && braceDepth == 0 && bracketDepth == 0) {
                    args.add(new ArgSlice(start, k));
                    start = k + 1;
                }
            }
        }
        if (start < limit) {
            args.add(new ArgSlice(start, limit));
        }
        return args;
    }

    private static SuiteCallInfo parseSuiteCall(List<Tok> tokens, int openParenIndex) {
        int callEnd = skipBalanced(tokens, openParenIndex, "(", ")");
        List<ArgSlice> args = splitTopLevelArgs(tokens, openParenIndex, callEnd);
        boolean optionsDisabled = false;
        for (int idx = 1; idx < args.size(); idx++) {
            ArgSlice arg = args.get(idx);
            if (arg.start >= arg.end) {
                continue;
            }
            Tok first = tokens.get(arg.start);
            if (idx == 1 && first.type == TokType.PUNCT && "{".equals(first.value)) {
                int objEnd = skipBalanced(tokens, arg.start, "{", "}");
                if (objEnd <= arg.end) {
                    Map<String, Object> opts = parseSimpleObjectLiteral(tokens, arg.start, objEnd);
                    if (isTruthyOption(opts.get("skip")) || isTruthyOption(opts.get("todo"))) {
                        optionsDisabled = true;
                    }
                }
                continue;
            }
            CallbackInfo cb = extractCallbackInfo(tokens, arg.start, arg.end);
            if (cb != null && cb.bodyOpenBrace >= 0) {
                return new SuiteCallInfo(cb.bodyOpenBrace, optionsDisabled);
            }
        }
        return new SuiteCallInfo(-1, optionsDisabled);
    }

    private static CallbackInfo extractCallbackInfo(List<Tok> tokens, int start, int end) {
        if (start >= end) {
            return null;
        }
        int k = start;
        if (tokens.get(k).type == TokType.IDENT && "async".equals(tokens.get(k).value)) {
            k++;
            if (k >= end) {
                return null;
            }
        }
        if (tokens.get(k).type == TokType.IDENT && "function".equals(tokens.get(k).value)) {
            k++;
            if (k < end && tokens.get(k).type == TokType.PUNCT && "*".equals(tokens.get(k).value)) {
                k++;
            }
            if (k < end && tokens.get(k).type == TokType.IDENT) {
                k++;
            }
            if (k < end && tokens.get(k).type == TokType.PUNCT && "(".equals(tokens.get(k).value)) {
                String param = (k + 1 < end && tokens.get(k + 1).type == TokType.IDENT) ? tokens.get(k + 1).value : null;
                int afterParams = skipBalanced(tokens, k, "(", ")");
                for (int m = afterParams; m < end; m++) {
                    if (tokens.get(m).type == TokType.PUNCT && "{".equals(tokens.get(m).value)) {
                        return new CallbackInfo(param, m, skipBalanced(tokens, m, "{", "}"));
                    }
                }
            }
            return null;
        }
        if (tokens.get(k).type == TokType.PUNCT && "(".equals(tokens.get(k).value)) {
            String param = (k + 1 < end && tokens.get(k + 1).type == TokType.IDENT) ? tokens.get(k + 1).value : null;
            int afterParams = skipBalanced(tokens, k, "(", ")");
            for (int m = afterParams; m + 1 < end; m++) {
                if (tokens.get(m).type == TokType.PUNCT && "=".equals(tokens.get(m).value)
                        && tokens.get(m + 1).type == TokType.PUNCT && ">".equals(tokens.get(m + 1).value)) {
                    int bodyIdx = m + 2;
                    if (bodyIdx < end && tokens.get(bodyIdx).type == TokType.PUNCT && "{".equals(tokens.get(bodyIdx).value)) {
                        return new CallbackInfo(param, bodyIdx, skipBalanced(tokens, bodyIdx, "{", "}"));
                    }
                    return new CallbackInfo(param, -1, -1);
                }
            }
            return null;
        }
        if (tokens.get(k).type == TokType.IDENT && k + 2 < end
                && tokens.get(k + 1).type == TokType.PUNCT && "=".equals(tokens.get(k + 1).value)
                && tokens.get(k + 2).type == TokType.PUNCT && ">".equals(tokens.get(k + 2).value)) {
            String param = tokens.get(k).value;
            int bodyIdx = k + 3;
            if (bodyIdx < end && tokens.get(bodyIdx).type == TokType.PUNCT && "{".equals(tokens.get(bodyIdx).value)) {
                return new CallbackInfo(param, bodyIdx, skipBalanced(tokens, bodyIdx, "{", "}"));
            }
            return new CallbackInfo(param, -1, -1);
        }
        return null;
    }

    private static CallExtras parseTestCallExtras(List<Tok> tokens, int openParenIndex, int callEndIndex) {
        String key = null;
        String name = null;
        List<String> tags = List.of();
        boolean disabled = false;
        String callbackParam = null;
        int callbackBodyOpenBrace = -1;
        int callbackBodyEnd = -1;
        List<ArgSlice> args = splitTopLevelArgs(tokens, openParenIndex, callEndIndex);

        for (int idx = 1; idx < args.size(); idx++) {
            ArgSlice arg = args.get(idx);
            if (arg.start >= arg.end) {
                continue;
            }
            Tok first = tokens.get(arg.start);
            if (idx == 1 && first.type == TokType.PUNCT && "{".equals(first.value)) {
                int objEnd = skipBalanced(tokens, arg.start, "{", "}");
                if (objEnd <= arg.end) {
                    Map<String, Object> opts = parseSimpleObjectLiteral(tokens, arg.start, objEnd);
                    if (isTruthyOption(opts.get("skip")) || isTruthyOption(opts.get("todo"))) {
                        disabled = true;
                    }
                }
                continue;
            }
            int vcIdx = -1;
            if (first.type == TokType.IDENT && "veridgerCase".equals(first.value)) {
                vcIdx = arg.start;
            } else if (arg.start + 2 < arg.end
                    && first.type == TokType.IDENT
                    && tokens.get(arg.start + 1).type == TokType.PUNCT && ".".equals(tokens.get(arg.start + 1).value)
                    && tokens.get(arg.start + 2).type == TokType.IDENT && "veridgerCase".equals(tokens.get(arg.start + 2).value)) {
                vcIdx = arg.start + 2;
            }
            if (vcIdx >= 0 && vcIdx + 1 < arg.end
                    && tokens.get(vcIdx + 1).type == TokType.PUNCT && "(".equals(tokens.get(vcIdx + 1).value)) {
                int vcEnd = skipBalanced(tokens, vcIdx + 1, "(", ")");
                List<ArgSlice> vcArgs = splitTopLevelArgs(tokens, vcIdx + 1, vcEnd);
                if (!vcArgs.isEmpty() && vcArgs.getFirst().start < vcArgs.getFirst().end
                        && tokens.get(vcArgs.getFirst().start).type == TokType.PUNCT
                        && "{".equals(tokens.get(vcArgs.getFirst().start).value)) {
                    int objEnd = skipBalanced(tokens, vcArgs.getFirst().start, "{", "}");
                    Map<String, Object> meta = parseSimpleObjectLiteral(tokens, vcArgs.getFirst().start, objEnd);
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
                if (vcArgs.size() >= 2) {
                    CallbackInfo cb = extractCallbackInfo(tokens, vcArgs.get(1).start, vcArgs.get(1).end);
                    if (cb != null && cb.bodyOpenBrace >= 0) {
                        callbackParam = cb.param;
                        callbackBodyOpenBrace = cb.bodyOpenBrace;
                        callbackBodyEnd = cb.bodyEnd;
                    }
                }
                continue;
            }
            CallbackInfo cb = extractCallbackInfo(tokens, arg.start, arg.end);
            if (cb != null && cb.bodyOpenBrace >= 0 && callbackBodyOpenBrace < 0) {
                callbackParam = cb.param;
                callbackBodyOpenBrace = cb.bodyOpenBrace;
                callbackBodyEnd = cb.bodyEnd;
            }
        }
        return new CallExtras(key, name, tags, disabled, callbackParam, callbackBodyOpenBrace, callbackBodyEnd);
    }

    private static boolean isTruthyOption(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof String s && !s.isEmpty());
    }

    private static int findNextPropertyComma(List<Tok> tokens, int start, int limit) {
        int parenDepth = 0;
        int braceDepth = 0;
        int bracketDepth = 0;
        for (int k = start; k < limit; k++) {
            Tok tok = tokens.get(k);
            if (tok.type == TokType.PUNCT) {
                if ("(".equals(tok.value)) {
                    parenDepth++;
                } else if (")".equals(tok.value)) {
                    parenDepth = Math.max(0, parenDepth - 1);
                } else if ("{".equals(tok.value)) {
                    braceDepth++;
                } else if ("}".equals(tok.value)) {
                    braceDepth = Math.max(0, braceDepth - 1);
                } else if ("[".equals(tok.value)) {
                    bracketDepth++;
                } else if ("]".equals(tok.value)) {
                    bracketDepth = Math.max(0, bracketDepth - 1);
                } else if (",".equals(tok.value) && parenDepth == 0 && braceDepth == 0 && bracketDepth == 0) {
                    return k;
                }
            }
        }
        return limit;
    }

    private static String matchingClose(String open) {
        if ("(".equals(open)) {
            return ")";
        }
        if ("[".equals(open)) {
            return "]";
        }
        return "}";
    }

    private static Map<String, Object> parseSimpleObjectLiteral(List<Tok> tokens, int openBraceIndex, int endIndex) {
        Map<String, Object> out = new LinkedHashMap<>();
        int k = openBraceIndex + 1;
        int limit = endIndex - 1;
        while (k < limit) {
            Tok keyTok = tokens.get(k);
            if ((keyTok.type == TokType.IDENT || keyTok.type == TokType.STRING)
                    && k + 2 < limit
                    && tokens.get(k + 1).type == TokType.PUNCT && ":".equals(tokens.get(k + 1).value)) {
                String prop = keyTok.value;
                int valStart = k + 2;
                int valEnd = findNextPropertyComma(tokens, valStart, limit);
                Tok valTok = tokens.get(valStart);
                if (valEnd == valStart + 1 && valTok.type == TokType.STRING) {
                    out.put(prop, valTok.value);
                } else if (valEnd == valStart + 1 && valTok.type == TokType.IDENT
                        && ("true".equals(valTok.value) || "false".equals(valTok.value))) {
                    out.put(prop, "true".equals(valTok.value));
                } else if (valTok.type == TokType.PUNCT && "[".equals(valTok.value)) {
                    int arrEnd = skipBalanced(tokens, valStart, "[", "]");
                    if (arrEnd <= valEnd) {
                        List<String> items = new ArrayList<>();
                        int m = valStart + 1;
                        while (m < arrEnd - 1) {
                            Tok elem = tokens.get(m);
                            if (elem.type == TokType.PUNCT
                                    && ("{".equals(elem.value) || "[".equals(elem.value) || "(".equals(elem.value))) {
                                m = skipBalanced(tokens, m, elem.value, matchingClose(elem.value));
                                continue;
                            }
                            if (elem.type == TokType.STRING && !elem.value.isBlank()) {
                                items.add(elem.value.strip());
                            }
                            m++;
                        }
                        out.put(prop, items);
                    }
                }
                k = valEnd + 1;
                continue;
            }
            k = findNextPropertyComma(tokens, k, limit) + 1;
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
                i = readTemplateLiteral(source, i, sb, dynamic, 0);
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

    private static int readTemplateLiteral(String source, int start, StringBuilder out, boolean[] dynamic,
            int recursionDepth) {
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
                    char inner = source.charAt(i);
                    if (inner == '\'' || inner == '"') {
                        i = readQuotedString(source, i, inner, new StringBuilder());
                        continue;
                    }
                    if (inner == '`') {
                        if (recursionDepth < MAX_TEMPLATE_DEPTH) {
                            i = readTemplateLiteral(source, i, new StringBuilder(), new boolean[] {false},
                                    recursionDepth + 1);
                        } else {
                            i++;
                        }
                        continue;
                    }
                    if (inner == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                        i += 2;
                        while (i < len && source.charAt(i) != '\n') {
                            i++;
                        }
                        continue;
                    }
                    if (inner == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                        i += 2;
                        while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                            i++;
                        }
                        i = Math.min(len, i + 2);
                        continue;
                    }
                    if (inner == '{') {
                        depth++;
                    } else if (inner == '}') {
                        depth--;
                    }
                    i++;
                }
                continue;
            }
            out.append(c);
        }
        return i;
    }
}
