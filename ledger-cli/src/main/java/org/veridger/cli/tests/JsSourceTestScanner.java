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
    private static final Set<String> CHAIN_CALL_MODIFIERS = Set.of("each", "for", "skipIf", "runIf");
    private static final Set<String> NON_REGEX_PUNCT = Set.of(".", ")", "]", "}");
    private static final Set<String> REGEX_PREFIX_KEYWORDS = Set.of(
            "return", "throw", "case", "in", "of", "typeof", "void", "delete", "await", "yield");
    private static final int MAX_TEMPLATE_DEPTH = 64;

    private enum TokType { IDENT, NUMBER, STRING, TEMPLATE, REGEX, PUNCT }

    private record Tok(TokType type, String value) {
        boolean isPunct(String v) {
            return type == TokType.PUNCT && Objects.equals(v, value);
        }

        boolean isIdent(String v) {
            return type == TokType.IDENT && Objects.equals(v, value);
        }
    }

    private static boolean isPunctAt(List<Tok> tokens, int index, int limit, String v) {
        return index < limit && tokens.get(index).isPunct(v);
    }

    private static boolean isIdentAt(List<Tok> tokens, int index, int limit) {
        return index < limit && tokens.get(index).type == TokType.IDENT;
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
            String kind,
            String testRef,
            String title,
            String purpose,
            String preconditions,
            String steps,
            String expectedResult,
            String priority,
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
        String content = SourceScanLex.stripBom(source);
        Map<Integer, String> docsBeforeToken = new LinkedHashMap<>();
        List<Tok> tokens = tokenize(content, docsBeforeToken);
        String framework = detectFramework(tokens);
        List<ScannedTestCase> cases = new ArrayList<>();
        List<SuiteFrame> suiteStack = new ArrayList<>();
        scanRange(tokens, docsBeforeToken, 0, tokens.size(), suiteStack, null, framework, relativePath, cases);
        return cases;
    }

    private static void scanRange(List<Tok> tokens, Map<Integer, String> docsBeforeToken, int startIdx, int endIdx,
            List<SuiteFrame> suiteStack, String subtestReceiver, String framework, String relativePath,
            List<ScannedTestCase> outCases) {
        int braceDepth = 0;
        int i = startIdx;
        int baseSuiteCount = suiteStack.size();

        while (i < endIdx) {
            Tok tok = tokens.get(i);
            if (tok.isPunct("{")) {
                braceDepth++;
                i++;
                continue;
            }
            if (tok.isPunct("}")) {
                braceDepth = Math.max(0, braceDepth - 1);
                while (suiteStack.size() > baseSuiteCount && braceDepth < suiteStack.getLast().bodyDepth) {
                    suiteStack.removeLast();
                }
                i++;
                continue;
            }
            if (tok.isPunct(";")) {
                i++;
                continue;
            }

            boolean matched = false;
            boolean isSuite = false;
            boolean disabled = false;

            if (subtestReceiver != null) {
                boolean hasReceiver = i >= startIdx + 2
                        && tokens.get(i - 2).isIdent(subtestReceiver)
                        && tokens.get(i - 1).isPunct(".")
                        && tok.isIdent("test");
                boolean receiverIsProperty = i >= startIdx + 3 && tokens.get(i - 3).isPunct(".");
                if (hasReceiver && !receiverIsProperty) {
                    matched = true;
                }
            } else {
                boolean isPropertyAccess = i > startIdx && tokens.get(i - 1).isPunct(".");
                if (!isPropertyAccess && tok.type == TokType.IDENT
                        && (SUITE_NAMES.contains(tok.value) || TEST_NAMES.contains(tok.value))) {
                    matched = true;
                    isSuite = SUITE_NAMES.contains(tok.value);
                    disabled = DISABLED_CALLEES.contains(tok.value);
                }
            }

            if (matched) {
                int j = i + 1;
                while (isPunctAt(tokens, j, endIdx, ".")
                        && isIdentAt(tokens, j + 1, endIdx)
                        && CHAIN_MODIFIERS.contains(tokens.get(j + 1).value)) {
                    String mod = tokens.get(j + 1).value;
                    if (DISABLED_MODIFIERS.contains(mod)) {
                        disabled = true;
                    }
                    j += 2;
                    if (CHAIN_CALL_MODIFIERS.contains(mod) && isPunctAt(tokens, j, endIdx, "(")) {
                        j = skipBalanced(tokens, j, "(", ")");
                    } else if ("each".equals(mod) && j < endIdx
                            && (tokens.get(j).type == TokType.STRING || tokens.get(j).type == TokType.TEMPLATE)) {
                        j++;
                    }
                }

                if (isPunctAt(tokens, j, endIdx, "(") && j + 1 < endIdx) {
                    Tok titleTok = tokens.get(j + 1);
                    if (titleTok.type == TokType.STRING && !titleTok.value.isBlank()) {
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
                                scanRange(tokens, docsBeforeToken, extras.callbackBodyOpenBrace + 1,
                                        extras.callbackBodyEnd - 1, suiteStack, extras.callbackParam, framework,
                                        relativePath, nestedCases);
                                suiteStack.removeLast();
                                if (!nestedCases.isEmpty()) {
                                    outCases.addAll(nestedCases);
                                    i = callEnd;
                                    continue;
                                }
                            }

                            String attachedDoc = immediateDocForCall(tokens, docsBeforeToken, startIdx, i,
                                    subtestReceiver != null);
                            StringBuilder full = new StringBuilder();
                            for (SuiteFrame s : suiteStack) {
                                full.append(s.title).append(' ');
                            }
                            full.append(title);
                            String testRef = nonBlankOr(extras.testRef, full.toString());
                            String caseTitle = nonBlankOr(extras.title, title);
                            String casePurpose = nonBlankOr(extras.purpose, nonBlankOr(attachedDoc, caseTitle));
                            outCases.add(new ScannedTestCase(SourceScanLanguage.JS, extras.kind, testRef, framework,
                                    caseTitle, casePurpose, extras.preconditions, extras.steps, extras.expectedResult,
                                    extras.priority, relativePath, List.copyOf(combinedTags), effectiveDisabled));
                            i = callEnd;
                            continue;
                        }
                    }
                }
            }
            i++;
        }
    }

    private static String immediateDocForCall(List<Tok> tokens, Map<Integer, String> docsBeforeToken,
            int startIdx, int callTokIdx, boolean isSubtest) {
        int anchor = isSubtest ? callTokIdx - 2 : callTokIdx;
        if (anchor >= startIdx) {
            String direct = docsBeforeToken.get(anchor);
            if (direct != null) {
                return direct;
            }
            if (anchor - 1 >= startIdx && tokens.get(anchor - 1).isIdent("await")) {
                return docsBeforeToken.get(anchor - 1);
            }
        }
        return null;
    }

    private static String nonBlankOr(String preferred, String fallback) {
        return preferred != null && !preferred.isBlank() ? preferred : fallback;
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
        if (prev.isIdent("from") || prev.isIdent("import")) {
            return true;
        }
        if (stringIndex >= 2 && prev.isPunct("(")) {
            Tok caller = tokens.get(stringIndex - 2);
            return caller.isIdent("require") || caller.isIdent("import");
        }
        return false;
    }

    private static List<ArgSlice> splitTopLevelArgs(List<Tok> tokens, int openParenIndex, int callEndIndex) {
        List<ArgSlice> args = new ArrayList<>();
        int start = openParenIndex + 1;
        int limit = Math.max(start, callEndIndex - 1);
        while (start < limit) {
            int comma = findNextTopLevelComma(tokens, start, limit);
            args.add(new ArgSlice(start, comma));
            start = comma + 1;
        }
        return args;
    }

    private static boolean hasDisabledOption(List<Tok> tokens, int openBrace, int argEnd) {
        int objEnd = skipBalanced(tokens, openBrace, "{", "}");
        if (objEnd > argEnd) {
            return false;
        }
        Map<String, Object> opts = parseSimpleObjectLiteral(tokens, openBrace, objEnd);
        return isTruthyOption(opts.get("skip")) || isTruthyOption(opts.get("todo"));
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
                optionsDisabled = hasDisabledOption(tokens, arg.start, arg.end);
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
        if (tokens.get(k).isIdent("async")) {
            k++;
            if (k >= end) {
                return null;
            }
        }
        if (tokens.get(k).isIdent("function")) {
            k++;
            if (isPunctAt(tokens, k, end, "*")) {
                k++;
            }
            if (isIdentAt(tokens, k, end)) {
                k++;
            }
            if (isPunctAt(tokens, k, end, "(")) {
                String param = isIdentAt(tokens, k + 1, end) ? tokens.get(k + 1).value : null;
                int afterParams = skipBalanced(tokens, k, "(", ")");
                for (int m = afterParams; m < end; m++) {
                    if (tokens.get(m).isPunct("{")) {
                        return new CallbackInfo(param, m, skipBalanced(tokens, m, "{", "}"));
                    }
                }
            }
            return null;
        }
        if (tokens.get(k).isPunct("(")) {
            String param = isIdentAt(tokens, k + 1, end) ? tokens.get(k + 1).value : null;
            int afterParams = skipBalanced(tokens, k, "(", ")");
            for (int m = afterParams; m + 1 < end; m++) {
                if (tokens.get(m).isPunct("=") && tokens.get(m + 1).isPunct(">")) {
                    return arrowCallback(tokens, param, m + 2, end);
                }
            }
            return null;
        }
        if (tokens.get(k).type == TokType.IDENT
                && isPunctAt(tokens, k + 1, end, "=")
                && isPunctAt(tokens, k + 2, end, ">")) {
            return arrowCallback(tokens, tokens.get(k).value, k + 3, end);
        }
        return null;
    }

    private static CallbackInfo arrowCallback(List<Tok> tokens, String param, int bodyIdx, int end) {
        if (isPunctAt(tokens, bodyIdx, end, "{")) {
            return new CallbackInfo(param, bodyIdx, skipBalanced(tokens, bodyIdx, "{", "}"));
        }
        return new CallbackInfo(param, -1, -1);
    }

    private static CallExtras parseTestCallExtras(List<Tok> tokens, int openParenIndex, int callEndIndex) {
        String kind = null;
        String testRef = null;
        String title = null;
        String purpose = null;
        String preconditions = null;
        String steps = null;
        String expectedResult = null;
        String priority = null;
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
                if (hasDisabledOption(tokens, arg.start, arg.end)) {
                    disabled = true;
                }
                continue;
            }
            int vcIdx = -1;
            if (first.isIdent("veridgerCase")) {
                vcIdx = arg.start;
            } else if (first.type == TokType.IDENT
                    && isPunctAt(tokens, arg.start + 1, arg.end, ".")
                    && arg.start + 2 < arg.end
                    && tokens.get(arg.start + 2).isIdent("veridgerCase")) {
                vcIdx = arg.start + 2;
            }
            if (vcIdx >= 0 && isPunctAt(tokens, vcIdx + 1, arg.end, "(")) {
                int vcEnd = skipBalanced(tokens, vcIdx + 1, "(", ")");
                List<ArgSlice> vcArgs = splitTopLevelArgs(tokens, vcIdx + 1, vcEnd);
                if (!vcArgs.isEmpty() && isPunctAt(tokens, vcArgs.getFirst().start, vcArgs.getFirst().end, "{")) {
                    int objEnd = skipBalanced(tokens, vcArgs.getFirst().start, "{", "}");
                    Map<String, Object> meta = parseSimpleObjectLiteral(tokens, vcArgs.getFirst().start, objEnd);
                    kind = stringProp(meta, "kind", kind);
                    testRef = stringProp(meta, "testRef", testRef);
                    title = stringProp(meta, "title", title);
                    purpose = stringProp(meta, "purpose", purpose);
                    preconditions = stringProp(meta, "preconditions", preconditions);
                    steps = stringProp(meta, "steps", steps);
                    expectedResult = stringProp(meta, "expectedResult", expectedResult);
                    priority = stringProp(meta, "priority", priority);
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
        return new CallExtras(kind, testRef, title, purpose, preconditions, steps, expectedResult, priority, tags,
                disabled, callbackParam, callbackBodyOpenBrace, callbackBodyEnd);
    }

    private static String stringProp(Map<String, Object> meta, String key, String fallback) {
        return meta.get(key) instanceof String s && !s.isBlank() ? s.strip() : fallback;
    }

    private static boolean isTruthyOption(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof String s && !s.isEmpty());
    }

    private static int findNextTopLevelComma(List<Tok> tokens, int start, int limit) {
        int parenDepth = 0;
        int braceDepth = 0;
        int bracketDepth = 0;
        for (int k = start; k < limit; k++) {
            Tok tok = tokens.get(k);
            if (tok.type == TokType.PUNCT) {
                switch (tok.value.charAt(0)) {
                    case '(' -> parenDepth++;
                    case ')' -> parenDepth = Math.max(0, parenDepth - 1);
                    case '{' -> braceDepth++;
                    case '}' -> braceDepth = Math.max(0, braceDepth - 1);
                    case '[' -> bracketDepth++;
                    case ']' -> bracketDepth = Math.max(0, bracketDepth - 1);
                    case ',' -> {
                        if (parenDepth == 0 && braceDepth == 0 && bracketDepth == 0) {
                            return k;
                        }
                    }
                    default -> {
                        // Other punctuation does not change nesting depth
                    }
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
                    && isPunctAt(tokens, k + 1, limit - 1, ":")) {
                String prop = keyTok.value;
                int valStart = k + 2;
                int valEnd = findNextTopLevelComma(tokens, valStart, limit);
                Tok valTok = tokens.get(valStart);
                if (valEnd == valStart + 1 && valTok.type == TokType.STRING) {
                    out.put(prop, valTok.value);
                } else if (valEnd == valStart + 1 && (valTok.isIdent("true") || valTok.isIdent("false"))) {
                    out.put(prop, "true".equals(valTok.value));
                } else if (valTok.isPunct("[")) {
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
            k = findNextTopLevelComma(tokens, k, limit) + 1;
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

    private static List<Tok> tokenize(String source, Map<Integer, String> docsBeforeToken) {
        List<Tok> tokens = new ArrayList<>();
        int len = source.length();
        int i = 0;
        while (i < len) {
            char ch = source.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (source.startsWith("//", i)) {
                i = SourceScanLex.skipLineComment(source, i + 2);
                continue;
            }
            if (source.startsWith("/*", i)) {
                int end = SourceScanLex.skipBlockComment(source, i + 2);
                if (source.startsWith("/**", i) && !source.startsWith("/**/", i) && end >= i + 5) {
                    String cleaned = SourceScanLex.cleanDocComment(source.substring(i + 3, end - 2));
                    if (cleaned != null) {
                        docsBeforeToken.put(tokens.size(), cleaned);
                    }
                }
                i = end;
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
        return SourceScanLex.isAsciiLetter(ch) || ch == '_' || ch == '$';
    }

    private static boolean isIdentPart(char ch) {
        return isIdentStart(ch) || SourceScanLex.isAsciiDigit(ch);
    }

    private static boolean mayStartRegex(List<Tok> tokens) {
        if (tokens.isEmpty()) {
            return true;
        }
        Tok prev = tokens.getLast();
        if (prev.type == TokType.PUNCT) {
            return !NON_REGEX_PUNCT.contains(prev.value);
        }
        return prev.type == TokType.IDENT && REGEX_PREFIX_KEYWORDS.contains(prev.value);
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
                i = SourceScanLex.appendEscape(source, i, len, out);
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
                    if (source.startsWith("//", i)) {
                        i = SourceScanLex.skipLineComment(source, i + 2);
                        continue;
                    }
                    if (source.startsWith("/*", i)) {
                        i = SourceScanLex.skipBlockComment(source, i + 2);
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
