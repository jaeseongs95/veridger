// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;
import java.util.HashSet;

/**
 * Pure-JDK, zero-compile static source scanner for Java test files (JUnit 5, JUnit 4, TestNG, and
 * {@code @VeridgerCase}). Produces case keys identical to {@code JUnitKeyBuilder} without compiling or executing any
 * project code.
 */
final class JavaSourceTestScanner {

    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate", "RetryingTest");
    private static final Set<String> DISABLED_ANNOTATIONS = Set.of("Disabled", "Ignore");
    private static final Set<String> TYPE_KEYWORDS = Set.of("class", "interface", "enum", "record");
    private static final Set<String> PARAM_MODIFIERS = Set.of("final");
    private static final Set<String> METHOD_SKIP_KEYWORDS = Set.of(
            "if", "for", "while", "switch", "catch", "synchronized", "return", "new", "throw", "assert", "super", "this");
    private static final Map<String, String> TAG_ATTR_BY_ANNOTATION = Map.of(
            "Tag", "value",
            "VeridgerCase", "tags",
            "Test", "groups");

    private enum TokKind { IDENT, STRING, PUNCT }

    private record Tok(TokKind kind, String text) {
        boolean isPunct(String value) {
            return kind == TokKind.PUNCT && Objects.equals(value, text);
        }

        boolean isIdent(String value) {
            return kind == TokKind.IDENT && Objects.equals(value, text);
        }
    }

    private static boolean isPunctAt(List<Tok> tokens, int index, String value) {
        return index < tokens.size() && tokens.get(index).isPunct(value);
    }

    private static boolean isIdentAt(List<Tok> tokens, int index) {
        return index < tokens.size() && tokens.get(index).kind == TokKind.IDENT;
    }

    /** The package of the TestNG test annotations: a test annotation from it, by import or by its qualified name, is TestNG. */
    private static final String TESTNG_ANNOTATIONS = "org.testng.annotations.";

    private record AnnotationInfo(String simpleName, String writtenName, Map<String, List<String>> stringValues,
            Map<String, Boolean> boolValues, List<AnnotationInfo> nested) {
    }

    private record TypeFrame(String binaryName, int bodyBraceDepth, boolean disabled, List<String> tags,
            @Nullable String kind, @Nullable String priority) {
    }

    private JavaSourceTestScanner() {
    }

    static List<ScannedTestCase> scan(@Nullable String source, String relativePath) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        String content = SourceScanLex.stripBom(source);
        Map<Integer, String> docsBeforeToken = new LinkedHashMap<>();
        List<Tok> tokens = tokenize(content, docsBeforeToken);
        Map<String, String> constants = stringConstants(tokens);
        List<ScannedTestCase> cases = new ArrayList<>();
        String packageName = "";
        boolean testNgTestImported = false;
        Deque<TypeFrame> typeStack = new ArrayDeque<>();
        List<AnnotationInfo> pendingAnnotations = new ArrayList<>();
        String pendingDoc = null;
        int braceDepth = 0;

        int i = 0;
        while (i < tokens.size()) {
            String docHere = docsBeforeToken.get(i);
            if (docHere != null) {
                pendingDoc = docHere;
            }
            Tok tok = tokens.get(i);

            if (tok.isPunct("{")) {
                braceDepth++;
                pendingAnnotations.clear();
                pendingDoc = null;
                i++;
                continue;
            }
            if (tok.isPunct("}")) {
                braceDepth = Math.max(0, braceDepth - 1);
                while (!typeStack.isEmpty() && braceDepth < typeStack.peek().bodyBraceDepth) {
                    typeStack.pop();
                }
                pendingAnnotations.clear();
                pendingDoc = null;
                i++;
                continue;
            }
            if (tok.isPunct(";")) {
                pendingAnnotations.clear();
                pendingDoc = null;
                i++;
                continue;
            }

            if (braceDepth == 0 && tok.isIdent("package")) {
                StringBuilder pkg = new StringBuilder();
                int j = i + 1;
                while (j < tokens.size() && !tokens.get(j).isPunct(";")) {
                    pkg.append(tokens.get(j).text);
                    j++;
                }
                packageName = pkg.toString().strip();
                pendingAnnotations.clear();
                pendingDoc = null;
                i = Math.min(tokens.size(), j + 1);
                continue;
            }

            if (braceDepth == 0 && tok.isIdent("import")) {
                StringBuilder imp = new StringBuilder();
                int j = i + 1;
                while (j < tokens.size() && !tokens.get(j).isPunct(";")) {
                    imp.append(tokens.get(j).text);
                    j++;
                }
                String imported = imp.toString();
                if (imported.equals(TESTNG_ANNOTATIONS + "Test") || imported.equals(TESTNG_ANNOTATIONS + "*")) {
                    testNgTestImported = true;
                }
                pendingAnnotations.clear();
                pendingDoc = null;
                i = Math.min(tokens.size(), j + 1);
                continue;
            }

            if (tok.isPunct("@")) {
                // Skip "@interface" annotation type declarations cleanly
                if (i + 1 < tokens.size() && tokens.get(i + 1).isIdent("interface")) {
                    pendingAnnotations.clear();
                    pendingDoc = null;
                    i += 2;
                    continue;
                }
                ParsedAnnotation parsed = parseAnnotation(tokens, i, constants);
                if (parsed != null) {
                    pendingAnnotations.add(parsed.info);
                    i = parsed.nextIndex;
                    continue;
                }
            }

            // Class / nested type declaration at current class body level
            if (tok.kind == TokKind.IDENT && TYPE_KEYWORDS.contains(tok.text)
                    && (typeStack.isEmpty() || braceDepth == typeStack.peek().bodyBraceDepth)
                    && isIdentAt(tokens, i + 1)) {
                int nameIdx = i + 1;
                String simpleName = tokens.get(nameIdx).text;
                int openBrace = findClassBodyOpenBrace(tokens, nameIdx + 1);
                if (openBrace >= 0) {
                    String binaryName = typeStack.isEmpty()
                            ? (packageName.isEmpty() ? simpleName : packageName + "." + simpleName)
                            : typeStack.peek().binaryName + "$" + simpleName;
                    boolean parentDisabled = !typeStack.isEmpty() && typeStack.peek().disabled;
                    String inheritedKind = typeStack.isEmpty() ? null : typeStack.peek().kind;
                    String inheritedPriority = typeStack.isEmpty() ? null : typeStack.peek().priority;
                    for (AnnotationInfo ann : pendingAnnotations) {
                        if ("VeridgerCase".equals(ann.simpleName)) {
                            inheritedKind = firstString(ann, "kind", inheritedKind);
                            inheritedPriority = firstString(ann, "priority", inheritedPriority);
                        }
                    }
                    List<String> tags = new ArrayList<>();
                    if (!typeStack.isEmpty()) {
                        tags.addAll(typeStack.peek().tags);
                    }
                    collectTags(pendingAnnotations, tags);
                    typeStack.push(new TypeFrame(
                            binaryName, braceDepth + 1, parentDisabled || hasDisabled(pendingAnnotations), tags,
                            inheritedKind, inheritedPriority));
                    pendingAnnotations.clear();
                    pendingDoc = null;
                    braceDepth++;
                    i = openBrace + 1;
                    continue;
                }
            }

            // Method declaration inside a type body when pending annotations contain a test annotation
            if (!typeStack.isEmpty() && braceDepth == typeStack.peek().bodyBraceDepth
                    && !pendingAnnotations.isEmpty() && hasTestAnnotation(pendingAnnotations)
                    && tok.kind == TokKind.IDENT && !METHOD_SKIP_KEYWORDS.contains(tok.text)
                    && isPunctAt(tokens, i + 1, "(")) {
                int closeParen = findMatching(tokens, i + 1, "(", ")");
                if (closeParen > i + 1) {
                    int afterParams = skipThrowsClause(tokens, closeParen + 1);
                    if (isPunctAt(tokens, afterParams, "{") || isPunctAt(tokens, afterParams, ";")) {
                        String methodName = tok.text;
                        String paramList = extractSimpleParameterTypes(tokens, i + 2, closeParen);
                        TypeFrame enclosing = typeStack.getFirst();
                        String framework = isTestNg(pendingAnnotations, testNgTestImported) ? "testng" : "junit";
                        ScannedTestCase found = buildCase(enclosing, methodName, paramList, pendingAnnotations,
                                pendingDoc, framework, relativePath);
                        cases.add(found);
                        pendingAnnotations.clear();
                        pendingDoc = null;
                        if (tokens.get(afterParams).isPunct("{")) {
                            int bodyEnd = findMatching(tokens, afterParams, "{", "}");
                            i = bodyEnd > afterParams ? bodyEnd + 1 : afterParams + 1;
                        } else {
                            i = afterParams + 1;
                        }
                        continue;
                    }
                }
            }

            i++;
        }
        return cases;
    }

    private static ScannedTestCase buildCase(TypeFrame enclosing, String methodName, String paramList,
            List<AnnotationInfo> annotations, @Nullable String javadoc, String framework, String relativePath) {
        String customKind = enclosing.kind;
        String customTestRef = null;
        String customTitle = null;
        String customPurpose = null;
        String preconditions = null;
        String steps = null;
        String expectedResult = null;
        String priority = enclosing.priority;
        String displayName = null;
        boolean disabled = enclosing.disabled || hasDisabled(annotations);
        List<String> tags = new ArrayList<>(enclosing.tags);
        collectTags(annotations, tags);

        for (AnnotationInfo ann : annotations) {
            if ("VeridgerCase".equals(ann.simpleName)) {
                customKind = firstString(ann, "kind", customKind);
                customTestRef = firstString(ann, "testRef", customTestRef);
                customTitle = firstString(ann, "title", customTitle);
                customPurpose = firstString(ann, "purpose", customPurpose);
                preconditions = firstString(ann, "preconditions", preconditions);
                steps = firstString(ann, "steps", steps);
                expectedResult = firstString(ann, "expectedResult", expectedResult);
                priority = firstString(ann, "priority", priority);
            } else if ("DisplayName".equals(ann.simpleName)) {
                displayName = firstString(ann, "value", displayName);
            } else if ("Test".equals(ann.simpleName) && Boolean.FALSE.equals(ann.boolValues.get("enabled"))) {
                disabled = true;
            }
        }
        String defaultRef = enclosing.binaryName + "." + methodName + "(" + paramList + ")";
        String testRef = customTestRef != null && !customTestRef.isBlank() ? customTestRef : defaultRef;
        String title = customTitle != null && !customTitle.isBlank() ? customTitle
                : (displayName != null && !displayName.isBlank() ? displayName : methodName + "(" + paramList + ")");
        String purpose = customPurpose != null && !customPurpose.isBlank() ? customPurpose
                : (javadoc != null && !javadoc.isBlank() ? javadoc
                        : (displayName != null && !displayName.isBlank() ? displayName : title));
        return new ScannedTestCase(SourceScanLanguage.JAVA, customKind, testRef, framework, title, purpose,
                preconditions, steps, expectedResult, priority, relativePath, tags, disabled);
    }

    private static @Nullable String firstString(AnnotationInfo ann, String attr, @Nullable String fallback) {
        List<String> vals = ann.stringValues.get(attr);
        if (vals != null && !vals.isEmpty() && !vals.getFirst().isBlank()) {
            return vals.getFirst();
        }
        return fallback;
    }

    private static boolean hasTestAnnotation(List<AnnotationInfo> annotations) {
        for (AnnotationInfo ann : annotations) {
            if (TEST_ANNOTATIONS.contains(ann.simpleName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the test annotation of a method is TestNG's: written with its qualified name in {@code org.testng.annotations},
     * or written as {@code @Test} in a file that imports {@code org.testng.annotations.Test} (or the whole package). Another
     * TestNG import, such as {@code org.testng.Assert} in a JUnit test, does not make the test a TestNG test.
     */
    private static boolean isTestNg(List<AnnotationInfo> annotations, boolean testNgTestImported) {
        for (AnnotationInfo ann : annotations) {
            if (TEST_ANNOTATIONS.contains(ann.simpleName)) {
                return ann.writtenName.contains(".")
                        ? ann.writtenName.startsWith(TESTNG_ANNOTATIONS)
                        : "Test".equals(ann.writtenName) && testNgTestImported;
            }
        }
        return false;
    }

    private static boolean hasDisabled(List<AnnotationInfo> annotations) {
        for (AnnotationInfo ann : annotations) {
            if (DISABLED_ANNOTATIONS.contains(ann.simpleName)) {
                return true;
            }
        }
        return false;
    }

    private static void collectTags(List<AnnotationInfo> annotations, List<String> out) {
        for (AnnotationInfo ann : annotations) {
            String attr = TAG_ATTR_BY_ANNOTATION.get(ann.simpleName);
            if (attr != null) {
                addNonBlank(ann.stringValues.get(attr), out);
            } else if ("Tags".equals(ann.simpleName)) {
                for (AnnotationInfo child : ann.nested) {
                    if ("Tag".equals(child.simpleName)) {
                        addNonBlank(child.stringValues.get("value"), out);
                    }
                }
            }
        }
    }

    private static void addNonBlank(@Nullable List<@Nullable String> values, List<String> out) {
        if (values == null) {
            return;
        }
        for (String val : values) {
            if (val != null && !val.isBlank()) {
                out.add(val.strip());
            }
        }
    }

    private static int findClassBodyOpenBrace(List<Tok> tokens, int start) {
        int parenDepth = 0;
        int angleDepth = 0;
        for (int k = start; k < tokens.size(); k++) {
            Tok t = tokens.get(k);
            if (t.kind == TokKind.PUNCT && t.text.length() == 1) {
                switch (t.text.charAt(0)) {
                    case '(' -> parenDepth++;
                    case ')' -> parenDepth = Math.max(0, parenDepth - 1);
                    case '<' -> angleDepth++;
                    case '>' -> angleDepth = Math.max(0, angleDepth - 1);
                    case '{' -> {
                        if (parenDepth == 0 && angleDepth == 0) {
                            return k;
                        }
                    }
                    case ';' -> {
                        if (parenDepth == 0 && angleDepth == 0) {
                            return -1;
                        }
                    }
                    default -> { }
                }
            }
        }
        return -1;
    }

    private static int skipThrowsClause(List<Tok> tokens, int start) {
        int k = start;
        if (k < tokens.size() && tokens.get(k).isIdent("throws")) {
            do {
                k++;
            } while (k < tokens.size() && !tokens.get(k).isPunct("{") && !tokens.get(k).isPunct(";"));
        }
        return k;
    }

    private static String extractSimpleParameterTypes(List<Tok> tokens, int start, int endExclusive) {
        if (start >= endExclusive) {
            return "";
        }
        List<String> types = new ArrayList<>();
        int segStart = start;
        int angleDepth = 0;
        int parenDepth = 0;
        for (int k = start; k <= endExclusive; k++) {
            boolean atComma = k < endExclusive && angleDepth == 0 && parenDepth == 0
                    && tokens.get(k).kind == TokKind.PUNCT && ",".equals(tokens.get(k).text);
            if (k == endExclusive || atComma) {
                String type = extractOneParamSimpleType(tokens, segStart, k);
                if (!type.isEmpty()) {
                    types.add(type);
                }
                segStart = k + 1;
                continue;
            }
            Tok t = tokens.get(k);
            if (t.kind == TokKind.PUNCT && t.text.length() == 1) {
                switch (t.text.charAt(0)) {
                    case '<' -> angleDepth++;
                    case '>' -> angleDepth = Math.max(0, angleDepth - 1);
                    case '(' -> parenDepth++;
                    case ')' -> parenDepth = Math.max(0, parenDepth - 1);
                    default -> { }
                }
            }
        }
        return String.join(", ", types);
    }

    private static String extractOneParamSimpleType(List<Tok> tokens, int start, int endExclusive) {
        List<Tok> filtered = new ArrayList<>();
        int k = start;
        while (k < endExclusive) {
            Tok t = tokens.get(k);
            if (t.kind == TokKind.PUNCT && "@".equals(t.text)) {
                ParsedAnnotation ann = parseAnnotation(tokens, k, Map.of());
                k = ann != null ? Math.min(endExclusive, ann.nextIndex) : k + 1;
                continue;
            }
            if (t.kind == TokKind.IDENT && PARAM_MODIFIERS.contains(t.text)) {
                k++;
                continue;
            }
            if (t.kind == TokKind.PUNCT && "<".equals(t.text)) {
                int close = findMatching(tokens, k, "<", ">");
                k = close > k ? Math.min(endExclusive, close + 1) : k + 1;
                continue;
            }
            filtered.add(t);
            k++;
        }
        if (filtered.size() < 2) {
            return "";
        }
        // Drop parameter name (last IDENT) and handle C-style array brackets after name
        int last = filtered.size() - 1;
        StringBuilder trailingArrays = new StringBuilder();
        while (last >= 1 && filtered.get(last).isPunct("]") && filtered.get(last - 1).isPunct("[")) {
            trailingArrays.append("[]");
            last -= 2;
        }
        if (last <= 0 || filtered.get(last).kind != TokKind.IDENT) {
            return "";
        }
        StringBuilder typeBuilder = new StringBuilder();
        for (int m = 0; m < last; m++) {
            Tok t = filtered.get(m);
            typeBuilder.append(t.isPunct("...") ? "[]" : t.text);
        }
        typeBuilder.append(trailingArrays);
        String rawType = typeBuilder.toString();
        int sep = Math.max(rawType.lastIndexOf('.'), rawType.lastIndexOf('$'));
        return sep >= 0 ? rawType.substring(sep + 1) : rawType;
    }

    private record ParsedAnnotation(AnnotationInfo info, int nextIndex) {
    }

    private static @Nullable ParsedAnnotation parseAnnotation(List<Tok> tokens, int atIndex, Map<String, String> constants) {
        int j = atIndex + 1;
        if (!isIdentAt(tokens, j)) {
            return null;
        }
        String simpleName = tokens.get(j).text;
        StringBuilder writtenName = new StringBuilder(simpleName);
        j++;
        while (isPunctAt(tokens, j, ".") && isIdentAt(tokens, j + 1)) {
            simpleName = tokens.get(j + 1).text;
            writtenName.append('.').append(simpleName);
            j += 2;
        }
        Map<String, List<String>> stringValues = new LinkedHashMap<>();
        Map<String, Boolean> boolValues = new LinkedHashMap<>();
        List<AnnotationInfo> nested = new ArrayList<>();
        AnnotationInfo info = new AnnotationInfo(simpleName, writtenName.toString(), stringValues, boolValues, nested);

        if (isPunctAt(tokens, j, "(")) {
            int close = findMatching(tokens, j, "(", ")");
            if (close < 0) {
                return new ParsedAnnotation(info, tokens.size());
            }
            parseAnnotationArgs(tokens, j + 1, close, stringValues, boolValues, nested, constants);
            j = close + 1;
        }
        return new ParsedAnnotation(info, j);
    }

    private static void parseAnnotationArgs(List<Tok> tokens, int start, int endExclusive,
            Map<String, List<String>> stringValues, Map<String, Boolean> boolValues, List<AnnotationInfo> nested,
            Map<String, String> constants) {
        if (start >= endExclusive) {
            return;
        }
        int k = start;
        // Single-value form: @Tag("fast") or @Tags({@Tag("a"), @Tag("b")})
        boolean hasEquals = false;
        int depth = 0;
        for (int probe = start; probe < endExclusive; probe++) {
            Tok t = tokens.get(probe);
            if (t.kind == TokKind.PUNCT) {
                if ("(".equals(t.text) || "{".equals(t.text)) {
                    depth++;
                } else if (")".equals(t.text) || "}".equals(t.text)) {
                    depth = Math.max(0, depth - 1);
                } else if ("=".equals(t.text) && depth == 0) {
                    hasEquals = true;
                    break;
                }
            }
        }
        if (!hasEquals) {
            parseAnnotationValue(tokens, start, endExclusive, "value", stringValues, boolValues, nested, constants);
            return;
        }

        while (k < endExclusive) {
            if (tokens.get(k).kind == TokKind.IDENT && k + 1 < endExclusive && tokens.get(k + 1).isPunct("=")) {
                String attr = tokens.get(k).text;
                int valStart = k + 2;
                int valEnd = findArgEnd(tokens, valStart, endExclusive);
                parseAnnotationValue(tokens, valStart, valEnd, attr, stringValues, boolValues, nested, constants);
                k = valEnd + 1;
                continue;
            }
            k++;
        }
    }

    private static int findArgEnd(List<Tok> tokens, int start, int endExclusive) {
        int depth = 0;
        for (int k = start; k < endExclusive; k++) {
            Tok t = tokens.get(k);
            if (t.kind == TokKind.PUNCT) {
                if ("(".equals(t.text) || "{".equals(t.text)) {
                    depth++;
                } else if (")".equals(t.text) || "}".equals(t.text)) {
                    depth = Math.max(0, depth - 1);
                } else if (",".equals(t.text) && depth == 0) {
                    return k;
                }
            }
        }
        return endExclusive;
    }

    private static void parseAnnotationValue(List<Tok> tokens, int start, int endExclusive, String attr,
            Map<String, List<String>> stringValues, Map<String, Boolean> boolValues, List<AnnotationInfo> nested,
            Map<String, String> constants) {
        if (start >= endExclusive) {
            return;
        }
        if (tokens.get(start).isPunct("{")) {
            int innerEnd = endExclusive - 1;
            if (innerEnd > start && tokens.get(innerEnd).isPunct("}")) {
                int itemStart = start + 1;
                while (itemStart < innerEnd) {
                    int itemEnd = findArgEnd(tokens, itemStart, innerEnd);
                    parseAnnotationValue(tokens, itemStart, itemEnd, attr, stringValues, boolValues, nested, constants);
                    itemStart = itemEnd + 1;
                }
            }
            return;
        }
        if (tokens.get(start).isPunct("@")) {
            ParsedAnnotation child = parseAnnotation(tokens, start, constants);
            if (child != null) {
                nested.add(child.info);
            }
            return;
        }
        if (endExclusive == start + 1 && tokens.get(start).kind == TokKind.IDENT) {
            if ("true".equals(tokens.get(start).text)) {
                boolValues.put(attr, Boolean.TRUE);
                return;
            }
            if ("false".equals(tokens.get(start).text)) {
                boolValues.put(attr, Boolean.FALSE);
                return;
            }
        }
        // Concatenate string literal pieces and the string constants of the file ("a" + "b", PREFIX + "b")
        String concat = concatenation(tokens, start, endExclusive, constants);
        if (concat != null) {
            stringValues.computeIfAbsent(attr, ignored -> new ArrayList<>()).add(concat);
        }
    }

    /**
     * The value of a concatenation of string literals and string constants of the file ({@code "a" + B + Outer.C}), or null when
     * a piece is anything else (a constant of another file, a method call, a number): the value is not known without compiling.
     */
    private static @Nullable String concatenation(List<Tok> tokens, int start, int endExclusive, Map<String, String> constants) {
        StringBuilder concat = new StringBuilder();
        boolean expectPiece = true;
        int k = start;
        while (k < endExclusive) {
            Tok t = tokens.get(k);
            if (expectPiece && t.kind == TokKind.STRING) {
                concat.append(t.text);
                k++;
            } else if (expectPiece && t.kind == TokKind.IDENT) {
                String name = t.text;
                k++;
                while (k + 1 < endExclusive && tokens.get(k).isPunct(".") && tokens.get(k + 1).kind == TokKind.IDENT) {
                    name = tokens.get(k + 1).text;
                    k += 2;
                }
                String value = constants.get(name);
                if (value == null) {
                    return null;
                }
                concat.append(value);
            } else if (!expectPiece && t.isPunct("+")) {
                k++;
            } else {
                return null;
            }
            expectPiece = !expectPiece;
        }
        return expectPiece ? null : concat.toString();
    }

    /**
     * The {@code static final String} constants of the file whose value is a concatenation of literals and other such constants,
     * by simple name. A name declared twice (in two nested types) is left out, as which one an annotation means is not known
     * without compiling.
     */
    private static Map<String, String> stringConstants(List<Tok> tokens) {
        Map<String, Integer> declarations = new LinkedHashMap<>();
        Map<String, Integer> ends = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (int k = 0; k + 2 < tokens.size(); k++) {
            if (!tokens.get(k).isIdent("String") || tokens.get(k + 1).kind != TokKind.IDENT || !tokens.get(k + 2).isPunct("=")) {
                continue;
            }
            boolean isStatic = false;
            boolean isFinal = false;
            for (int back = k - 1; back >= 0; back--) {
                Tok t = tokens.get(back);
                if (t.kind != TokKind.IDENT) {
                    break;
                }
                isStatic |= "static".equals(t.text);
                isFinal |= "final".equals(t.text);
            }
            int end = k + 3;
            while (end < tokens.size() && !tokens.get(end).isPunct(";")) {
                end++;
            }
            if (isStatic && isFinal) {
                String name = tokens.get(k + 1).text;
                if (declarations.containsKey(name)) {
                    ambiguous.add(name);
                }
                declarations.put(name, k + 3);
                ends.put(name, end);
            }
        }
        Map<String, String> values = new LinkedHashMap<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Map.Entry<String, Integer> declaration : declarations.entrySet()) {
                String name = declaration.getKey();
                if (values.containsKey(name) || ambiguous.contains(name)) {
                    continue;
                }
                String value = concatenation(tokens, declaration.getValue(), ends.get(name), values);
                if (value != null) {
                    values.put(name, value);
                    changed = true;
                }
            }
        }
        return values;
    }

    private static int findMatching(List<Tok> tokens, int openIndex, String open, String close) {
        int depth = 0;
        for (int k = openIndex; k < tokens.size(); k++) {
            Tok t = tokens.get(k);
            if (t.kind == TokKind.PUNCT) {
                if (Objects.equals(open, t.text)) {
                    depth++;
                } else if (Objects.equals(close, t.text)) {
                    depth--;
                    if (depth == 0) {
                        return k;
                    }
                }
            }
        }
        return -1;
    }

    private static List<Tok> tokenize(String source, Map<Integer, String> docsBeforeToken) {
        List<Tok> out = new ArrayList<>();
        int len = source.length();
        int i = 0;
        while (i < len) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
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
                        docsBeforeToken.put(out.size(), cleaned);
                    }
                }
                i = end;
                continue;
            }
            if (source.startsWith("\"\"\"", i)) {
                StringBuilder sb = new StringBuilder();
                i += 3;
                if (i < len && source.charAt(i) == '\r') {
                    i++;
                }
                if (i < len && source.charAt(i) == '\n') {
                    i++;
                }
                while (i < len) {
                    if (source.startsWith("\"\"\"", i)) {
                        i += 3;
                        break;
                    }
                    if (source.charAt(i) == '\\' && i + 1 < len) {
                        i = SourceScanLex.appendEscape(source, i + 1, len, sb);
                    } else {
                        sb.append(source.charAt(i++));
                    }
                }
                out.add(new Tok(TokKind.STRING, sb.toString()));
                continue;
            }
            if (c == '"') {
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < len && source.charAt(i) != '"' && source.charAt(i) != '\n') {
                    if (source.charAt(i) == '\\' && i + 1 < len) {
                        i = SourceScanLex.appendEscape(source, i + 1, len, sb);
                    } else {
                        sb.append(source.charAt(i++));
                    }
                }
                if (i < len && source.charAt(i) == '"') {
                    i++;
                }
                out.add(new Tok(TokKind.STRING, sb.toString()));
                continue;
            }
            if (c == '\'') {
                i++;
                while (i < len && source.charAt(i) != '\'' && source.charAt(i) != '\n') {
                    if (source.charAt(i) == '\\' && i + 1 < len) {
                        i += 2;
                    } else {
                        i++;
                    }
                }
                if (i < len && source.charAt(i) == '\'') {
                    i++;
                }
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int start = i++;
                while (i < len && Character.isJavaIdentifierPart(source.charAt(i))) {
                    i++;
                }
                out.add(new Tok(TokKind.IDENT, source.substring(start, i)));
                continue;
            }
            if (source.startsWith("...", i)) {
                out.add(new Tok(TokKind.PUNCT, "..."));
                i += 3;
                continue;
            }
            if ("@{}()[],.;=<>+*".indexOf(c) >= 0) {
                out.add(new Tok(TokKind.PUNCT, String.valueOf(c)));
            }
            i++;
        }
        return out;
    }
}
