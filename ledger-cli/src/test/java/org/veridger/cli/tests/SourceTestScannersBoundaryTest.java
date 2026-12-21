// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.TestKindMap;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;
import org.veridger.domain.error.ValidationException;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.support.StaticMessageSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure unit boundary tests for {@link JavaSourceTestScanner}, {@link ScannedTestCase}, {@link SourceScanLex}, and {@link TestsScanCommand}
 * helpers, covering lexical edge cases, nested scopes, inheritance, malformed inputs, and option/path validation.
 */
class SourceTestScannersBoundaryTest {

    @Test
    @DisplayName("JavaSourceTestScanner handles BOM, nested disabled/tags, annotation forms, parameter variants, and malformed tokens")
    void javaScannerBoundaries() {
        assertThat(JavaSourceTestScanner.scan(null, "Empty.java")).isEmpty();
        assertThat(JavaSourceTestScanner.scan("", "Empty.java")).isEmpty();

        String source = "\uFEFF"
                + "import org.testng.annotations.Test;\n"
                + "@interface CustomMark {}\n"
                + "class ForwardDeclOnly;\n"
                + "@Disabled\n"
                + "@Tags({@Tag(\"outer\"), @Tag(\"   \")})\n"
                + "class OuterDefaultPkg {\n"
                + "    @Test(enabled = true, timeout = 100)\n"
                + "    @VeridgerCase(testRef = \"\", title = \"   \", tags = {\"t1\", \"\"})\n"
                + "    @DisplayName(\"   \")\n"
                + "    void enabledButOuterDisabled(final String args[], String... more) throws Exception {\n"
                + "        char a = 'x'; char b = '\\'';\n"
                + "        String tb = \"\"\"\r\nhello\\n\\r\\t\\\\\\\"\\'\\u0041\\uZZZZ\\q\"\"\";\n"
                + "        if (a == b) { return; }\n"
                + "    }\n"
                + "    @Test(enabled = false)\n"
                + "    @DisplayName(\"explicit display\")\n"
                + "    void disabledExplicit(int) {}\n"
                + "    @Test\n"
                + "    @VeridgerCase(title = \"custom\" + \" name\")\n"
                + "    void textBlockAndConcat(java.util.List<String> items) {\n"
                + "        String s = \"line\\u0042\\u12\";\n"
                + "    }\n"
                + "    @Nested\n"
                + "    class Inner {\n"
                + "        @Test\n"
                + "        void inheritedFromOuter() {}\n"
                + "    }\n"
                + "}\n"
                + "class Unclosed {\n"
                + "    @Test\n"
                + "    void neverClosed(String s) {\n";

        List<ScannedTestCase> cases = JavaSourceTestScanner.scan(source, "OuterDefaultPkg.java");
        assertThat(cases).extracting(ScannedTestCase::rawTestRef).containsExactly(
                "OuterDefaultPkg.enabledButOuterDisabled(String[], String[])",
                "OuterDefaultPkg.disabledExplicit()",
                "OuterDefaultPkg.textBlockAndConcat(List)",
                "OuterDefaultPkg$Inner.inheritedFromOuter()",
                "Unclosed.neverClosed(String)");
        assertThat(cases).allSatisfy(c -> assertThat(c.framework()).isEqualTo("testng"));
        assertThat(cases.getFirst().disabled()).isTrue();
        assertThat(cases.getFirst().tags()).containsExactly("outer", "t1");
        assertThat(cases.getFirst().title()).isEqualTo("enabledButOuterDisabled(String[], String[])");
        assertThat(cases.get(1).disabled()).isTrue();
        assertThat(cases.get(1).title()).isEqualTo("explicit display");
        assertThat(cases.get(1).purpose()).isEqualTo("explicit display");
        assertThat(cases.get(2).title()).isEqualTo("custom name");
        assertThat(cases.get(3).disabled()).isTrue();
        assertThat(cases.get(3).tags()).containsExactly("outer");

        // Malformed annotations, stray '@', unclosed literals/comments, non-method calls with annotations
        String malformed = """
                package p;
                class Bad {
                    @
                    @Tag(
                """;
        assertThat(JavaSourceTestScanner.scan(malformed, "Bad.java")).isEmpty();
        assertThat(JavaSourceTestScanner.scan("package p;\nclass C { @Test void m(@Ann(x=1) String a) {} /* unclosed", "C.java"))
                .hasSize(1);
        assertThat(JavaSourceTestScanner.scan("class C { @Test @ValueSource(ints = {1, 2}) void v(int[] a[]) {} }", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("C.v(int[][])");
        assertThat(JavaSourceTestScanner.scan("class C { @Test void s() { String x = \"\"\"\nunclosed\\n; String y = \"open; char c = 'a; } }", "C.java"))
                .hasSize(1);
        assertThat(JavaSourceTestScanner.scan("class C { @Tag(\"only\") void notATest() {} @Test void x(final) {} }", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("C.x()");
        assertThat(JavaSourceTestScanner.scan("class C { @Test int field = 1; @Test void trailing() throws IOException", "C.java"))
                .isEmpty();
        assertThat(JavaSourceTestScanner.scan("class UnterminatedHeader extends Base", "U.java")).isEmpty();
        assertThat(JavaSourceTestScanner.scan("class C { @Test void m(123 x) {} }", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("C.m()");
        assertThat(JavaSourceTestScanner.scan("class C { @Ann(a = 1, stray) @Test @VeridgerCase(testRef = \"a\" + CONST) void m() {} }", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("C.m()");
        assertThat(JavaSourceTestScanner.scan("class C { @Test @VeridgerCase(testRef = \"k.explicit\") void m() {} }", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("k.explicit");
        // Record headers, EOF-terminated strings/chars/text-blocks, malformed array annotations, and parameter arrays
        assertThat(JavaSourceTestScanner.scan("record R(int a) implements Comparable<R> { @Test void r() {} }", "R.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("R.r()");
        assertThat(JavaSourceTestScanner.scan("class C { @Test @Tag({unclosed) @Ann(a = 1, b) void m(String[] a, []) {} }", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("C.m(String[])");
        assertThat(JavaSourceTestScanner.scan("class C { String s = \"eof", "C.java")).isEmpty();
        assertThat(JavaSourceTestScanner.scan("class C { String s = \"nl\n\"; char c = 'a\n'; String tb = \"\"\"inline\"\"\"; String tbEof = \"\"\"", "C.java"))
                .isEmpty();
        assertThat(JavaSourceTestScanner.scan("class C { char c = 'e", "C.java")).isEmpty();
        // Nested annotation equals, stray nested @, trailing dot, unbalanced headers, LF-only text block, EOF escapes
        assertThat(JavaSourceTestScanner.scan(
                "class C { @Outer(inner = @Inner(v = \"1\")) @Tags({@}) @com. @Test void m() { String t = \"\"\"\nlf\"\"\"; } }",
                "C.java")).extracting(ScannedTestCase::rawTestRef).containsExactly("C.m()");
        assertThat(JavaSourceTestScanner.scan("class Bad(int a; { }", "B.java")).isEmpty();
        assertThat(JavaSourceTestScanner.scan("class Bad<T { }", "B.java")).isEmpty();
        assertThat(JavaSourceTestScanner.scan("class C { @Test @Tag({\"a\") void m() {} String s = \"trail\\", "C.java"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("C.m()");
        // Javadoc extraction ignores empty /**/ and stops before @param
        List<ScannedTestCase> docCases = JavaSourceTestScanner.scan(
                "class C { /**/ @Test void emptyDoc() {} /** First line.\n * Second line.\n *\n * Second para.\n * @param x ignored\n */ @Test void withDoc() {} }",
                "C.java");
        assertThat(docCases.getFirst().purpose()).isEqualTo("emptyDoc()");
        assertThat(docCases.get(1).purpose()).isEqualTo("First line. Second line.\nSecond para.");
    }

    @Test
    @DisplayName("JavaSourceTestScanner gives the class @VeridgerCase kind and priority to its methods and nested classes unless they declare their own")
    void javaClassMetadataIsInherited() {
        List<ScannedTestCase> javaInherited = JavaSourceTestScanner.scan("""
                package demo;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                @VeridgerCase(kind = "SEC", priority = "P1")
                class AuthSuite {
                    @Test void inheritsClassMeta() {}
                    @Test @VeridgerCase(kind = "E2E", priority = "P2") void overridesClassMeta() {}
                    @Nested class Inner {
                        @Test void inheritsFromOuter() {}
                    }
                }
                """, "src/test/java/demo/AuthSuite.java");
        assertThat(javaInherited).hasSize(3);
        assertThat(javaInherited.getFirst().explicitKind()).isEqualTo("SEC");
        assertThat(javaInherited.getFirst().priority()).isEqualTo("P1");
        assertThat(javaInherited.get(1).explicitKind()).isEqualTo("E2E");
        assertThat(javaInherited.get(1).priority()).isEqualTo("P2");
        assertThat(javaInherited.get(2).explicitKind()).isEqualTo("SEC");
        assertThat(javaInherited.get(2).priority()).isEqualTo("P1");
    }

    @Test
    @DisplayName("a JUnit test that imports only an assertion class of TestNG stays junit; a TestNG test annotation by import or by qualified name is testng")
    void theFrameworkComesFromTheTestAnnotation() {
        String junitWithTestNgAssert = """
                import org.junit.jupiter.api.Test;
                import org.testng.Assert;
                class MixedTest { @Test void usesTestNgAssert() { Assert.assertTrue(true); } }
                """;
        assertThat(JavaSourceTestScanner.scan(junitWithTestNgAssert, "MixedTest.java")).extracting(ScannedTestCase::framework)
                .containsExactly("junit");
        assertThat(JavaSourceTestScanner.scan("""
                import static org.testng.Assert.assertEquals;
                import org.junit.Test;
                class J4 { @Test void x() {} }\
                """, "J4.java")).extracting(ScannedTestCase::framework).containsExactly("junit");
        assertThat(JavaSourceTestScanner.scan("import org.testng.annotations.*;\nclass N { @Test void x() {} }", "N.java"))
                .extracting(ScannedTestCase::framework).containsExactly("testng");
        assertThat(JavaSourceTestScanner.scan("import org.testng.annotations.Test;\nclass T { @Test void x() {} }", "T.java"))
                .extracting(ScannedTestCase::framework).containsExactly("testng");
        assertThat(JavaSourceTestScanner.scan("""
                import static org.testng.Assert.*;
                import org.junit.jupiter.api.Test;
                class J5 { @Test void x() {} }\
                """, "J5.java")).extracting(ScannedTestCase::framework).containsExactly("junit");
        assertThat(JavaSourceTestScanner.scan("import org.testng.Assert;\nclass Q { @org.testng.annotations.Test void x() {} "
                + "@org.junit.jupiter.api.Test void y() {} }", "Q.java"))
                .extracting(ScannedTestCase::framework).containsExactly("testng", "junit");
    }

    @Test
    @DisplayName("a Unicode escape decodes one or more u and exactly four hexadecimal digits; a sign, a short escape or a non-ASCII digit stays as written")
    void unicodeEscapesTakeFourHexadecimalDigitsOnly() {
        assertThat(decodeEscape("u0041")).isEqualTo("A");
        assertThat(decodeEscape("uuu0041z")).isEqualTo("Az");
        assertThat(decodeEscape("u+041")).isEqualTo("u+041");
        assertThat(decodeEscape("u-041")).isEqualTo("u-041");
        assertThat(decodeEscape("u004")).isEqualTo("u004");
        assertThat(decodeEscape("u\uFF10\uFF10\uFF14\uFF11")).isEqualTo("u\uFF10\uFF10\uFF14\uFF11");
        assertThat(JavaSourceTestScanner.scan("class C { @Test @DisplayName(\"a\\u+041b\") void m() {} }", "C.java"))
                .extracting(ScannedTestCase::title).containsExactly("au+041b");
    }

    /** The text of an escape body (what follows the backslash) after the escape at its start is decoded. */
    private static String decodeEscape(String body) {
        StringBuilder out = new StringBuilder();
        int next = SourceScanLex.appendEscape(body, 0, body.length(), out);
        return out.append(body, next, body.length()).toString();
    }

    @Test
    @DisplayName("ScannedTestCase and TestsScanCommand helpers enforce language aliases, sanitization, path guards, and CLI options")
    void scannedTestCaseAndCommandBoundaries(@TempDir Path tmp) throws Exception {
        // Language aliases
        assertThat(SourceScanLanguage.parse("java")).isEqualTo(SourceScanLanguage.JAVA);
        for (String js : List.of("js", "ts", "javascript", "typescript", "node")) {
            assertThat(SourceScanLanguage.parse(js)).isEqualTo(SourceScanLanguage.JS);
        }
        for (String py : List.of("py", "python")) {
            assertThat(SourceScanLanguage.parse(py)).isEqualTo(SourceScanLanguage.PYTHON);
        }
        assertThat(SourceScanLanguage.parse(null)).isNull();
        assertThat(SourceScanLanguage.parse("   ")).isNull();
        assertThat(SourceScanLanguage.parse("rust")).isNull();

        // Prose, doc comment, and path sanitization boundaries
        assertThat(ScannedTestCase.sanitizeSingleLineProse(null, 10)).isNull();
        assertThat(ScannedTestCase.sanitizeSingleLineProse("   ", 10)).isNull();
        assertThat(ScannedTestCase.sanitizeSingleLineProse("\u0000\u0007\u200B", 10)).isNull();
        assertThat(ScannedTestCase.sanitizeSingleLineProse("abcdef", 4)).isEqualTo("abcd");
        assertThat(ScannedTestCase.sanitizeMultiLineProse(null, 10)).isNull();
        assertThat(ScannedTestCase.sanitizeMultiLineProse("   \r\n  ", 10)).isNull();
        assertThat(ScannedTestCase.sanitizeMultiLineProse("\u0000\u200B", 10)).isNull();
        assertThat(ScannedTestCase.sanitizeMultiLineProse("a\r\nb\tc\u200B", 20)).isEqualTo("a\nb\tc");
        assertThat(SourceScanLex.cleanDocComment(null)).isNull();
        assertThat(SourceScanLex.cleanDocComment("   \n *  ")).isNull();
        assertThat(SourceScanLex.cleanDocComment(" * @param x only tag")).isNull();
        assertThat(SourceScanLex.cleanDocComment(" ** Summary\n * more\n *\n * Next\n * @return ok"))
                .isEqualTo("Summary more\nNext");
        assertThat(ScannedTestCase.sanitizePath(null)).isNull();
        assertThat(ScannedTestCase.sanitizePath("././a\\b.java")).isEqualTo("a/b.java");
        assertThat(ScannedTestCase.sanitizePath("x".repeat(ScannedTestCase.MAX_PATH_CHARS + 1))).isNull();
        assertThat(ScannedTestCase.sanitizePath("\u0000")).isNull();

        // Control-only display title/purpose falls back to test_ref; the kind is the declared one, else the kind map's
        TestKindMap noRules = TestKindMap.parse("");
        TestKindMap e2e = TestKindMap.parse("*.java = E2E\n");
        ScannedTestCase ctrlName = new ScannedTestCase(SourceScanLanguage.JAVA, null, "pkg.T.m()", "junit",
                "\u0001\u0002", "\u0007", null, null, null, null, "a.java", List.of("tag1"), false);
        CaseLine line = ctrlName.toCaseLine(null, noRules, 2L);
        assertThat(line.caseKind()).isEqualTo("UNIT");
        assertThat(line.title()).isEqualTo("pkg.T.m()");
        assertThat(line.purpose()).isEqualTo("pkg.T.m()");
        assertThat(line.tags()).containsExactly("tag1");
        assertThat(ctrlName.toCaseLine(null, e2e, 2L).caseKind()).isEqualTo("E2E");
        ScannedTestCase explicitKindCase = new ScannedTestCase(SourceScanLanguage.JAVA, "SEC", "pkg.T.m()", "junit",
                "Title", "Purpose", null, null, null, "P1", "a.java", List.of(), false);
        assertThat(explicitKindCase.toCaseLine(null, e2e, 2L).caseKind()).isEqualTo("SEC");

        // normalizeTags boundaries
        assertThat(ScannedTestCase.normalizeTags(null)).isEmpty();
        assertThat(ScannedTestCase.normalizeTags(List.of())).isEmpty();
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(Arrays.asList("smoke", null)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("   ")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("\u00A0")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(List.of("a,b")))
                .isInstanceOf(IllegalArgumentException.class);
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= ScannedTestCase.MAX_TAG_COUNT; i++) {
            tooMany.add("t" + i);
        }
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(tooMany))
                .isInstanceOf(IllegalArgumentException.class);
        List<String> tooLong = List.of("a".repeat(550), "b".repeat(550));
        assertThatThrownBy(() -> ScannedTestCase.normalizeTags(tooLong))
                .isInstanceOf(IllegalArgumentException.class);

        // Walked file naming patterns (_test.py, _test.ts, -test.js, test_.mjs, test-.cjs) and duplicate key no-op/upgrade
        Path tree = tmp.resolve("tree");
        Files.createDirectories(tree);
        Files.writeString(tree.resolve(TestKindMap.FILE_NAME), "** = UNIT\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("sample_test.py"), "def test_py_suffix():\n    pass\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("unit_test.ts"), "test('ts_underscore', () => {});\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("unit-test.js"), "test('js_dash', () => {});\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("test_pre.mjs"), "test('mjs_pre', () => {});\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("test-pre.cjs"), "test('cjs_pre', () => {});\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("helper.ts"), "test('not_walked', () => {});\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("notes.txt"), "ignored\n", StandardCharsets.UTF_8);
        Files.writeString(tree.resolve("DupTest.java"), """
                class DupTest {
                    @org.junit.jupiter.api.Test @VeridgerCase(testRef = "same.key", tags = {"a"}) void first() {}
                    @org.junit.jupiter.api.Test @VeridgerCase(testRef = "same.key", tags = {"a"}) void noopDup() {}
                    @org.junit.jupiter.api.Disabled
                    @org.junit.jupiter.api.Test @VeridgerCase(testRef = "same.key", tags = {"a"}) void disableDup() {}
                }
                """, StandardCharsets.UTF_8);

        CliOutput out = _ -> {};
        TestsScanCommand cmd = new TestsScanCommand(
                null, JsonMapper.builder().build(), out, new CliMessages(new StaticMessageSource()));
        Path manifest = tmp.resolve("walked-all.ndjson");
        cmd.run(List.of(tree.toString()), new DefaultApplicationArguments(
                "--root=" + tree, "--out=" + manifest));
        String ndjson = Files.readString(manifest, StandardCharsets.UTF_8);
        assertThat(ndjson)
                .contains("sample_test.test_py_suffix")
                .contains("ts_underscore")
                .contains("js_dash")
                .contains("mjs_pre")
                .contains("cjs_pre")
                .contains("same.key")
                .doesNotContain("not_walked");

        // Explicit file filtered out by --lang triggers TESTS_NO_FILES; blank --exclude triggers INVALID_OPTION_VALUE
        assertThatThrownBy(() -> cmd.run(List.of(tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments("--root=" + tree, "--lang=java")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
        assertThatThrownBy(() -> cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--exclude=   ")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
        assertThatThrownBy(() -> cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--lang=,,,")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
        assertThatThrownBy(() -> cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--ci", "--project=P", "--milestone=1.0", "--milestone-id=id")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
        assertThatThrownBy(() -> cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--ci", "--project=P", "--oidc-token-file=" + tmp.resolve("t.jwt"))))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        // Enforce maxFiles and maxCases caps cleanly
        StaticMessageSource msgSrc = new StaticMessageSource();
        msgSrc.addMessage("tests.problem.TOO_MANY_CASES", java.util.Locale.getDefault(), "too many cases");
        TestsScanCommand tinyFiles = new TestsScanCommand(
                null, JsonMapper.builder().build(), out, new CliMessages(msgSrc), 1, 100);
        assertThatThrownBy(() -> tinyFiles.run(List.of(tree.toString()), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);
        Path nestedSub = tree.resolve("sub");
        Files.createDirectories(nestedSub);
        Files.writeString(nestedSub.resolve("sub_test.py"), "def test_sub():\n    pass\n", StandardCharsets.UTF_8);
        Files.writeString(nestedSub.resolve("sub2_test.py"), "def test_sub2():\n    pass\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> tinyFiles.run(List.of(nestedSub.toString(), tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);
        assertThatThrownBy(() -> tinyFiles.run(List.of(tree.toString()), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);

        TestsScanCommand tinyCases = new TestsScanCommand(
                null, JsonMapper.builder().build(), out, new CliMessages(msgSrc), 100, 1);
        assertThatThrownBy(() -> tinyCases.run(List.of(tree.toString()), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(org.veridger.cli.FailureException.class)
                .extracting(e -> ((org.veridger.cli.FailureException) e).code()).isEqualTo(ErrorCode.TESTS_FILE_INVALID);

        // --lang filters both walked and explicit files; --exclude filters directories and outside-root explicit files
        Path pyOnlyOut = tmp.resolve("py-only.ndjson");
        cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--root=" + tree, "--lang=python", "--exclude=sub", "--out=" + pyOnlyOut));
        assertThat(Files.readString(pyOnlyOut, StandardCharsets.UTF_8))
                .contains("sample_test.test_py_suffix")
                .doesNotContain("test_sub")
                .doesNotContain("ts_underscore");

        Path jsOnlyOut = tmp.resolve("js-only.ndjson");
        cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--root=" + tree, "--lang=js", "--out=" + jsOnlyOut));
        assertThat(Files.readString(jsOnlyOut, StandardCharsets.UTF_8))
                .contains("ts_underscore")
                .doesNotContain("sample_test.test_py_suffix");

        Path javaOnlyOut = tmp.resolve("java-only.ndjson");
        cmd.run(List.of(tree.toString()),
                new DefaultApplicationArguments("--root=" + tree, "--lang=java", "--out=" + javaOnlyOut));
        assertThat(Files.readString(javaOnlyOut, StandardCharsets.UTF_8))
                .contains("same.key")
                .doesNotContain("ts_underscore");

        assertThatThrownBy(() -> cmd.run(List.of(tree.resolve("DupTest.java").toString()),
                new DefaultApplicationArguments("--root=" + tree, "--lang=js")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
        assertThatThrownBy(() -> cmd.run(List.of(tree.resolve("unit_test.ts").toString()),
                new DefaultApplicationArguments("--root=" + tree, "--lang=python")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
        Path separateRoot = tmp.resolve("sep-root");
        Files.createDirectories(separateRoot);
        Files.writeString(separateRoot.resolve(TestKindMap.FILE_NAME), "** = UNIT\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> cmd.run(List.of(tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments("--root=" + separateRoot, "--exclude=sample_test.py")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_NO_FILES);

        // Non-test Python file skipped when walking; alphabetical first subdir hits recursive maxFiles early exit
        Files.writeString(tree.resolve("helper.py"), "def test_ignored_name():\n    pass\n", StandardCharsets.UTF_8);
        Path aaaSub = tree.resolve("aaa_sub");
        Files.createDirectories(aaaSub);
        Files.writeString(aaaSub.resolve("test_a1.py"), "def test_a1():\n    pass\n", StandardCharsets.UTF_8);
        Files.writeString(aaaSub.resolve("test_a2.py"), "def test_a2():\n    pass\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> tinyFiles.run(List.of(tree.toString()), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);

        // Leading-whitespace UNC / drive-relative / blank path guards, deleteQuietly on non-empty dir, writeManifest on existing target
        assertThatThrownBy(() -> cmd.run(List.of("   //server/share/a.py"), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class);
        assertThatThrownBy(() -> cmd.run(List.of("   C:rel.py"), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class);
        assertThatThrownBy(() -> cmd.run(List.of("   "), new DefaultApplicationArguments("--root=" + tree)))
                .isInstanceOf(UsageException.class);
        assertThatThrownBy(() -> TestsScanCommand.writeManifest(manifest, List.of()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_OUT_INVALID);
        TestsScanCommand.deleteQuietly(null);
        TestsScanCommand.deleteQuietly(aaaSub);
        assertThat(aaaSub).isDirectory();

        // --ci with --oidc --oidc-token-file (both existing regular file and not-yet-existing path in valid dir)
        Path tokenFile = tmp.resolve("oidc.jwt");
        Files.writeString(tokenFile, "header.payload.sig", StandardCharsets.UTF_8);
        org.veridger.cli.attachment.CiUploadClient mockCi = org.mockito.Mockito.mock(
                org.veridger.cli.attachment.CiUploadClient.class);
        org.mockito.Mockito.when(mockCi.upload(org.mockito.ArgumentMatchers.any())).thenReturn("{\"ok\":true}");
        TestsScanCommand ciCmd = new TestsScanCommand(mockCi, JsonMapper.builder().build(), out, new CliMessages(msgSrc));
        ciCmd.run(List.of(tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments("--root=" + tree, "--ci", "--project=P", "--oidc",
                        "--oidc-token-file=" + tokenFile, "--url=https://example.test", "--operation-key=scan-1"));
        ciCmd.run(List.of(tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments("--root=" + tree, "--ci", "--project=P", "--oidc",
                        "--oidc-token-file=" + tmp.resolve("future.jwt"), "--url=https://example.test",
                        "--operation-key=scan-2"));
        org.mockito.ArgumentCaptor<org.veridger.cli.attachment.CiUploadClient.Request> captor =
                org.mockito.ArgumentCaptor.forClass(org.veridger.cli.attachment.CiUploadClient.Request.class);
        org.mockito.Mockito.verify(mockCi, org.mockito.Mockito.times(2)).upload(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(req -> {
            assertThat(req.format()).isEqualTo("MANIFEST_NDJSON");
            assertThat(req.sync()).isTrue();
        });
        assertThat(captor.getAllValues()).extracting(org.veridger.cli.attachment.CiUploadClient.Request::operationKey)
                .containsExactly("scan-1", "scan-2");
    }

    @Test
    @DisplayName("the testRef of @VeridgerCase may join string constants of the file (also chained and qualified) to literals; a constant of another file, a name declared twice or a non-string piece leaves the default key")
    void veridgerCaseTestRefJoinsTheStringConstantsOfTheFile() {
        String source = """
                package p;
                class C {
                    private static final String PKG = "org.old.";
                    static final String REF = PKG + "OldTest.";
                    public final static String OTHER = "x.";
                    @Test @VeridgerCase(testRef = REF + "kept(Path)") void renamed() {}
                    @Test @VeridgerCase(testRef = C.REF + "qualified()") void second() {}
                    @Test @VeridgerCase(testRef = "lit." + OTHER + "mid") void third() {}
                    @Test @VeridgerCase(testRef = ELSEWHERE + "x()") void unknown() {}
                    @Test @VeridgerCase(testRef = REF + 1) void number() {}
                    @Test @VeridgerCase(testRef = REF +) void dangling() {}
                    String NOT_STATIC = "n.";
                    @Test @VeridgerCase(testRef = NOT_STATIC + "y()") void notAConstant() {}
                    static class A { static final String TWICE = "a."; }
                    static class B { static final String TWICE = "b."; }
                    @Test @VeridgerCase(testRef = TWICE + "z()") void ambiguous() {}
                }
                """;

        assertThat(JavaSourceTestScanner.scan(source, "C.java")).extracting(ScannedTestCase::rawTestRef).containsExactly(
                "org.old.OldTest.kept(Path)", "org.old.OldTest.qualified()", "lit.x.mid", "p.C.unknown()", "p.C.number()",
                "p.C.dangling()", "p.C.notAConstant()", "p.C.ambiguous()");
    }
}
