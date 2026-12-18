// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.tests.ScannedTestCase.SourceScanLanguage;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.support.StaticMessageSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure unit boundary tests for {@link JavaSourceTestScanner}, {@link JsSourceTestScanner},
 * {@link PythonSourceTestScanner}, {@link ScannedTestCase}, {@link SourceScanLex}, and {@link TestsScanCommand}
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
        assertThat(cases.get(0).disabled()).isTrue();
        assertThat(cases.get(0).tags()).containsExactly("outer", "t1");
        assertThat(cases.get(0).title()).isEqualTo("enabledButOuterDisabled(String[], String[])");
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
        assertThat(docCases.get(0).purpose()).isEqualTo("emptyDoc()");
        assertThat(docCases.get(1).purpose()).isEqualTo("First line. Second line.\nSecond para.");
    }

    @Test
    @DisplayName("JsSourceTestScanner handles BOM, tagged each, modifiers, callbacks, regexes, deep templates, and malformed syntax")
    void jsScannerBoundaries() {
        assertThat(JsSourceTestScanner.scan(null, "a.test.js")).isEmpty();
        assertThat(JsSourceTestScanner.scan("", "a.test.js")).isEmpty();

        String vitestSrc = "\uFEFF"
                + "import 'vitest/config';\n"
                + "describe('Suite', { todo: 'later' }, async () => {\n"
                + "  it.each`a | b`('tagged row', () => {});\n"
                + "  it.for([1, 2])('for row', () => {});\n"
                + "  it.skipIf(cond)('cond skip', () => {});\n"
                + "  it.runIf(cond)('cond run', () => {});\n"
                + "  it('ns vc', ns.veridgerCase({ 'testRef': 'ns.k', title: 'ns.n', tags: ['a', ' ', 'b'], other: 1, shorthand }, async (t) => {\n"
                + "    await t.test('nested sub', () => {});\n"
                + "    obj.t.test('ignored prop chain', () => {});\n"
                + "  }));\n"
                + "});\n"
                + "describe('ExprSuite', () => 1);\n"
                + "describe('NoCbSuite', { skip: false });\n"
                + "test('fn no param', function() {});\n"
                + "test('gen no body', function* gen(x));\n"
                + "test('broken arrow', (x) );\n"
                + "test('expr arrow', (x) => 42);\n"
                + "test('ident cb', someHelper);\n"
                + "test('async only', async);\n"
                + "test('empty arg', , () => {});\n"
                + "function r(v) { switch (v) { case /a[b/c]d\\//gim: return 1; } }\n"
                + "const badRegex = return /broken\r\n"
                + "const esc = 'a\\n\\r\\t\\\\\\'\\\"\\u0041\\uZZZZ\\u1\\x';\n"
                + "const tplEsc = `hello\\`world`;\n";

        List<ScannedTestCase> cases = JsSourceTestScanner.scan(vitestSrc, "a.test.ts");
        assertThat(cases).allSatisfy(c -> assertThat(c.framework()).isEqualTo("vitest"));
        assertThat(cases).extracting(ScannedTestCase::rawTestRef).contains(
                "Suite tagged row",
                "Suite for row",
                "Suite cond skip",
                "Suite cond run",
                "Suite ns vc nested sub",
                "fn no param",
                "gen no body",
                "broken arrow",
                "expr arrow",
                "ident cb",
                "async only",
                "empty arg")
                .doesNotContain("ignored prop chain");
        assertThat(cases.stream().filter(c -> "Suite tagged row".equals(c.rawTestRef())).findFirst().orElseThrow()
                .disabled()).isTrue();
        assertThat(cases.stream().filter(c -> "Suite ns vc nested sub".equals(c.rawTestRef())).findFirst().orElseThrow()
                .tags()).containsExactly("a", "b");

        // Dynamic import('node:test') detection and deep nested template cap (> 64)
        StringBuilder deepTpl = new StringBuilder("import('node:test');\nconst d = ");
        for (int i = 0; i < 70; i++) {
            deepTpl.append("`${");
        }
        deepTpl.append("'leaf'");
        for (int i = 0; i < 70; i++) {
            deepTpl.append("}`");
        }
        deepTpl.append(";\ntest('after deep', () => {});\n");
        List<ScannedTestCase> deepCases = JsSourceTestScanner.scan(deepTpl.toString(), "deep.test.mjs");
        assertThat(deepCases).extracting(ScannedTestCase::framework).containsExactly("node-test");
        assertThat(deepCases).extracting(ScannedTestCase::rawTestRef).containsExactly("after deep");

        // Unclosed calls and trailing escapes at EOF never hang or throw
        assertThat(JsSourceTestScanner.scan("test('unclosed", "u.test.js"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("unclosed");
        assertThat(JsSourceTestScanner.scan("describe('u', { skip: true", "u.test.js")).isEmpty();
        assertThat(JsSourceTestScanner.scan("it('x', veridgerCase({ testRef: 'k' ", "u.test.js")).hasSize(1);
        assertThat(JsSourceTestScanner.scan("const s = 'trail\\", "u.test.js")).isEmpty();
        assertThat(JsSourceTestScanner.scan("const t = `trail\\", "u.test.js")).isEmpty();

        // Additional real syntax forms: exact vitest import, string each, non-subtest callback, division vs regex
        String extraJs = "import 'vitest';\n"
                + "const $el = 3.14; const _priv = 2;\n"
                + "const ratio = (10 / 2) + count / 3;\n"
                + "const tplDollar = `cost $5`;\n"
                + "it('', () => {});\n"
                + "it.each('row')('str each', () => {});\n"
                + "it.each`${x}`('tpl each', () => {});\n"
                + "it.each 1 ('num each', () => {});\n"
                + "describe('S', , () => { it('inside', (t) => { return t; }); });\n"
                + "test('vc single', veridgerCase({ testRef: 123, title: '', tags: 'bad' }));\n"
                + "test('vc expr', veridgerCase({ testRef: 'vce' }, (t) => 1));\n"
                + "test('vc nocb', veridgerCase({ testRef: 'vcnc' }, someVar));\n"
                + "test('vc empty', veridgerCase());\n"
                + "test('vc var', veridgerCase(metaObj, () => {}));\n"
                + "test('no param', () => { return 1; });\n"
                + "test('expr cb', (t) => 1);\n"
                + "test('anon fn', async function(t) { return 1; });\n"
                + "const notArrow = (x) = 1;\n"
                + "const eofNum = 42";
        List<ScannedTestCase> extraCases = JsSourceTestScanner.scan(extraJs, "extra.test.js");
        assertThat(extraCases).allSatisfy(c -> assertThat(c.framework()).isEqualTo("vitest"));
        assertThat(extraCases).extracting(ScannedTestCase::rawTestRef)
                .containsExactly("str each", "tpl each", "S inside", "vc single", "vce", "vcnc",
                        "vc empty", "vc var", "no param", "expr cb", "anon fn");
        assertThat(JsSourceTestScanner.scan("const t = `end$", "d.test.js")).isEmpty();
        assertThat(JsSourceTestScanner.scan("const t = `${unclosed", "d.test.js")).isEmpty();
        assertThat(JsSourceTestScanner.scan("const r = /abc/g", "d.test.js")).isEmpty();
        String extraJs2 = "test('ns other', ns.otherHelper(() => {}));\n"
                + "test('bad fn', function f x);\n"
                + "test('ident eq', x = 1);\n"
                + "test('arr unclosed', veridgerCase({ tags: ['a' }));\n"
                + "test('mixed tags', veridgerCase({ tags: ['valid', '   ', 123] }, () => {}));\n";
        List<ScannedTestCase> extraCases2 = JsSourceTestScanner.scan(extraJs2, "extra2.test.js");
        assertThat(extraCases2).extracting(ScannedTestCase::rawTestRef)
                .containsExactly("ns other", "bad fn", "ident eq", "arr unclosed", "mixed tags");
        assertThat(extraCases2.getLast().tags()).containsExactly("valid");
        // JSDoc comment extracted as purpose, cleared across semicolons AND never leaked across ASI statements
        List<ScannedTestCase> jsDocCases = JsSourceTestScanner.scan(
                "/** Stale doc */ const x = 1;\n/** Real JSDoc purpose\n * @returns void\n */\ntest('with jsdoc', () => {});\n"
                        + "/** Stale ASI doc */\nconst y = 2\ntest('no asi leak', () => {});\n",
                "jsdoc.test.js");
        assertThat(jsDocCases).hasSize(2);
        assertThat(jsDocCases.get(0).purpose()).isEqualTo("Real JSDoc purpose");
        assertThat(jsDocCases.get(1).purpose()).isEqualTo("no asi leak");

        // Class-level @VeridgerCase(kind, priority) inheritance and nested/method overrides in JavaSourceTestScanner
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
        assertThat(javaInherited.get(0).explicitKind()).isEqualTo("SEC");
        assertThat(javaInherited.get(0).priority()).isEqualTo("P1");
        assertThat(javaInherited.get(1).explicitKind()).isEqualTo("E2E");
        assertThat(javaInherited.get(1).priority()).isEqualTo("P2");
        assertThat(javaInherited.get(2).explicitKind()).isEqualTo("SEC");
        assertThat(javaInherited.get(2).priority()).isEqualTo("P1");
    }

    @Test
    @DisplayName("PythonSourceTestScanner handles BOM, nested classes, decorators, string forms, CRLF, tabs, and malformed slices")
    void pythonScannerBoundaries() {
        assertThat(PythonSourceTestScanner.scan(null, "test_a.py")).isEmpty();
        assertThat(PythonSourceTestScanner.scan("", "test_a.py")).isEmpty();

        String unittestSrc = "\uFEFF"
                + "from unittest import TestCase\r\n"
                + "# standalone comment\r\n"
                + "@unittest.skip('outer')\r\n"
                + "class TestOuter(TestCase):\r\n"
                + "\t@veridger_case(tags={'outer-tag'})\r\n"
                + "\tclass TestInner:\r\n"
                + "\t\t@unittest.skipIf(False, 'runs')\r\n"
                + "\t\t@veridger_case(flag == 'x', test_ref=u'uni.\\u0041', title=R'''raw\\nname''', tags=('t1', '  ', 't2'))\r\n"
                + "\t\tasync def test_nested_async(self):\r\n"
                + "\t\t\tdef test_inner_ignored():\r\n"
                + "\t\t\t\tpass\r\n"
                + "\t\t\treturn 1\r\n"
                + "\t@unittest.skipIf(True, 'skip')\r\n"
                + "\tdef test_skipped_if(self):\r\n"
                + "\t\tpass\r\n"
                + "class HelperNotTest:\r\n"
                + "\tdef test_ignored_method(self):\r\n"
                + "\t\tpass\r\n"
                + "@veridger_case(test_ref=(), title='', tags=())\r\n"
                + "def test_blank_overrides():\r\n"
                + "    pass\r\n"
                + "@veridger_case(test_ref=123, tags=[123])\r\n"
                + "def test_non_string_args():\r\n"
                + "    pass";

        List<ScannedTestCase> cases = PythonSourceTestScanner.scan(unittestSrc, "./pkg/test_suite.py");
        assertThat(cases).allSatisfy(c -> assertThat(c.framework()).isEqualTo("unittest"));
        assertThat(cases).extracting(ScannedTestCase::rawTestRef).containsExactly(
                "uni.A",
                "pkg.test_suite.TestOuter.test_skipped_if",
                "pkg.test_suite.test_blank_overrides",
                "pkg.test_suite.test_non_string_args");
        assertThat(cases.get(0).disabled()).isTrue();
        assertThat(cases.get(0).tags()).containsExactly("outer-tag", "t1", "t2");
        assertThat(cases.get(0).title()).isEqualTo("raw\\nname");
        assertThat(cases.get(1).disabled()).isTrue();
        assertThat(cases.get(2).disabled()).isFalse();

        // Module prefix edge cases (null path, non-.py path) and pytest skipif / markers / unclosed slices
        String pytestSrc = "from pytest import mark\n"
                + "@pytest.mark.skipif(True)\n"
                + "@pytest.mark.a.b\n"
                + "@pytest.mark.custom\n"
                + "@veridger_case(tags=[unclosed))\n"
                + "def test_edge():\n"
                + "    \"\"\"doc\\n\"\"\"\n"
                + "    pass\n"
                + "@veridger_case(test_ref='unclosed\n)\n"
                + "def test_unclosed_str():\n"
                + "    pass\n";
        List<ScannedTestCase> noPath = PythonSourceTestScanner.scan(pytestSrc, null);
        assertThat(noPath).hasSize(2);
        assertThat(noPath.getFirst().rawTestRef()).isEqualTo("test_edge");
        assertThat(noPath.getFirst().framework()).isEqualTo("pytest");
        assertThat(noPath.getFirst().disabled()).isTrue();
        assertThat(noPath.getFirst().purpose()).isEqualTo("doc");
        assertThat(noPath.getFirst().tags()).containsExactly("custom");
        assertThat(noPath.get(1).rawTestRef()).isEqualTo("test_unclosed_str");
        assertThat(PythonSourceTestScanner.scan("@veridger_case(test_ref=\"\"\"unclosed_triple\ndef test_u():\n    pass\n", null))
                .isEmpty();

        List<ScannedTestCase> nonPyPath = PythonSourceTestScanner.scan("def test_plain():\n    pass\n", "scripts/check");
        assertThat(nonPyPath).extracting(ScannedTestCase::rawTestRef).containsExactly("scripts/check.test_plain");

        // Unclosed triple-quoted docstring at EOF and paren mismatch inside decorator
        assertThat(PythonSourceTestScanner.scan("'''unclosed doc", "test_x.py")).isEmpty();
        assertThat(PythonSourceTestScanner.scan("@veridger_case(test_ref=(('a') + 'b'), tags=)\ndef test_p():\n    pass\n", "test_p.py"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("test_p.test_p");
        String extraPy = "@pytest.mark.skipif(True and cond)\n"
                + "@veridger_case(test_ref = 'spaced.k' , title = '''tri\\nname''', tags = '  ')\n"
                + "def test_spaced():\n"
                + "    pass\n"
                + "@skip\n"
                + "@veridger_case(test_ref =   , tags =   )\n"
                + "def test_empty_vals():\n"
                + "    pass\n"
                + "@pytest.mark.skipif(condition = True, reason='kw')\n"
                + "def test_kw_skipif():\n"
                + "    pass\n"
                + "class TestActiveOuter:\n"
                + "    class TestActiveInner:\n"
                + "        def test_active(self):\n"
                + "            pass\n";
        List<ScannedTestCase> extraPyCases = PythonSourceTestScanner.scan(extraPy, "test_extra.py");

        // Class-level @veridger_case(kind, priority) inheritance, indented docstring cleandoc, and raw docstrings
        String pyInheritAndDocs = "@veridger_case(kind='INT', priority='P2')\n"
                + "class TestApi:\n"
                + "    def test_inherits_and_cleandoc(self):\n"
                + "        \"\"\"First line.\n"
                + "\n"
                + "        Second line indented.\n"
                + "            Third line nested.\n"
                + "        \"\"\"\n"
                + "        pass\n"
                + "    @veridger_case(kind='SEC', priority='P1')\n"
                + "    def test_raw_docstring(self):\n"
                + "        r\"\"\"Raw regex \\d+ doc.\n"
                + "        Second raw line.\n"
                + "        \"\"\"\n"
                + "        pass\n";
        List<ScannedTestCase> pyInheritCases = PythonSourceTestScanner.scan(pyInheritAndDocs, "pkg/test_api.py");
        assertThat(pyInheritCases).hasSize(2);
        assertThat(pyInheritCases.get(0).explicitKind()).isEqualTo("INT");
        assertThat(pyInheritCases.get(0).priority()).isEqualTo("P2");
        assertThat(pyInheritCases.get(0).purpose())
                .isEqualTo("First line.\n\nSecond line indented.\n    Third line nested.");
        assertThat(pyInheritCases.get(1).explicitKind()).isEqualTo("SEC");
        assertThat(pyInheritCases.get(1).priority()).isEqualTo("P1");
        assertThat(pyInheritCases.get(1).purpose()).isEqualTo("Raw regex \\d+ doc.\nSecond raw line.");
        assertThat(extraPyCases).extracting(ScannedTestCase::rawTestRef)
                .containsExactly("spaced.k", "test_extra.test_empty_vals", "test_extra.test_kw_skipif",
                        "test_extra.TestActiveOuter.TestActiveInner.test_active");
        assertThat(extraPyCases.get(0).disabled()).isTrue();
        assertThat(extraPyCases.get(1).disabled()).isTrue();
        assertThat(extraPyCases.get(2).disabled()).isTrue();
        assertThat(extraPyCases.get(3).disabled()).isFalse();
        // Python raw/double-quote prefixes, keyword without '=', triple-quoted arg skip, EOF escapes and trailing spaces
        String extraPy2 = "@veridger_case(other='''skip''', test_ref=r\"raw.dq\", title=raw_ident)\n"
                + "def test_dq():\n"
                + "    pass\n"
                + "@veridger_case(test_ref)\n"
                + "def test_no_eq():\n"
                + "    pass\n"
                + "@veridger_case(test_ref   )\n"
                + "def test_spaced_no_eq():\n"
                + "    pass\n"
                + "   \n";
        List<ScannedTestCase> extraPy2Cases = PythonSourceTestScanner.scan(extraPy2, "test_p2.py");
        assertThat(extraPy2Cases).extracting(ScannedTestCase::rawTestRef)
                .containsExactly("raw.dq", "test_p2.test_no_eq", "test_p2.test_spaced_no_eq");
        assertThat(PythonSourceTestScanner.scan("@veridger_case(test_ref='trail\\\n\n)\ndef test_e():\n    pass\n", "test_e.py"))
                .extracting(ScannedTestCase::rawTestRef).containsExactly("test_e.test_e");
        assertThat(PythonSourceTestScanner.scan("@veridger_case(test_ref='''trail\\\n)\ndef test_t():\n    pass\n", "test_t.py"))
                .isEmpty();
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

        // Control-only display title/purpose falls back to test_ref, and kind resolution follows explicit -> default -> infer
        ScannedTestCase ctrlName = new ScannedTestCase(SourceScanLanguage.JAVA, null, "pkg.T.m()", "junit",
                "\u0001\u0002", "\u0007", null, null, null, null, "a.java", List.of("", "  ", "tag1"), false);
        CaseLine line = ctrlName.toCaseLine(null, null, 2L);
        assertThat(line.caseKind()).isEqualTo("UNIT");
        assertThat(line.title()).isEqualTo("pkg.T.m()");
        assertThat(line.purpose()).isEqualTo("pkg.T.m()");
        assertThat(line.tags()).containsExactly("tag1");
        assertThat(ctrlName.toCaseLine(null, "E2E", 2L).caseKind()).isEqualTo("E2E");
        ScannedTestCase explicitKindCase = new ScannedTestCase(SourceScanLanguage.JAVA, "SEC", "pkg.T.m()", "junit",
                "Title", "Purpose", null, null, null, "P1", "a.java", List.of(), false);
        assertThat(explicitKindCase.toCaseLine(null, "E2E", 2L).caseKind()).isEqualTo("SEC");

        // normalizeTags boundaries
        assertThat(ScannedTestCase.normalizeTags(null)).isEmpty();
        assertThat(ScannedTestCase.normalizeTags(List.of())).isEmpty();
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

        // Drive-relative and reserved Windows name helpers
        assertThat(TestsScanCommand.isDriveRelativePath("C:")).isTrue();
        assertThat(TestsScanCommand.isDriveRelativePath("c:foo")).isTrue();
        assertThat(TestsScanCommand.isDriveRelativePath("C:\\abs")).isFalse();
        assertThat(TestsScanCommand.isDriveRelativePath("C:/abs")).isFalse();
        assertThat(TestsScanCommand.isDriveRelativePath("1:foo")).isFalse();
        assertThat(TestsScanCommand.isDriveRelativePath("a")).isFalse();
        assertThat(TestsScanCommand.isReservedWindowsName("CON")).isTrue();
        assertThat(TestsScanCommand.isReservedWindowsName("con .txt")).isTrue();
        assertThat(TestsScanCommand.isReservedWindowsName("LPT9   ")).isTrue();
        assertThat(TestsScanCommand.isReservedWindowsName("COM0")).isFalse();
        assertThat(TestsScanCommand.isReservedWindowsName("CONSOLE.java")).isFalse();

        // Walked file naming patterns (_test.py, _test.ts, -test.js, test_.mjs, test-.cjs) and duplicate key no-op/upgrade
        Path tree = tmp.resolve("tree");
        Files.createDirectories(tree);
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

        List<String> lines = new ArrayList<>();
        CliOutput out = lines::add;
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
                new DefaultApplicationArguments("--lang=java")))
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
        assertThatThrownBy(() -> tinyFiles.run(List.of(tree.toString()), new DefaultApplicationArguments()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);
        Path nestedSub = tree.resolve("sub");
        Files.createDirectories(nestedSub);
        Files.writeString(nestedSub.resolve("sub_test.py"), "def test_sub():\n    pass\n", StandardCharsets.UTF_8);
        Files.writeString(nestedSub.resolve("sub2_test.py"), "def test_sub2():\n    pass\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> tinyFiles.run(List.of(nestedSub.toString(), tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);
        assertThatThrownBy(() -> tinyFiles.run(List.of(tree.toString()), new DefaultApplicationArguments()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);

        TestsScanCommand tinyCases = new TestsScanCommand(
                null, JsonMapper.builder().build(), out, new CliMessages(msgSrc), 100, 1);
        assertThatThrownBy(() -> tinyCases.run(List.of(tree.toString()), new DefaultApplicationArguments()))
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
                new DefaultApplicationArguments("--lang=js")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
        assertThatThrownBy(() -> cmd.run(List.of(tree.resolve("unit_test.ts").toString()),
                new DefaultApplicationArguments("--lang=python")))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_NO_FILES);
        Path separateRoot = tmp.resolve("sep-root");
        Files.createDirectories(separateRoot);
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
        assertThatThrownBy(() -> tinyFiles.run(List.of(tree.toString()), new DefaultApplicationArguments()))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.TESTS_TOO_MANY_FILES);

        // Leading-whitespace UNC / drive-relative / blank path guards, deleteQuietly on non-empty dir, writeManifest on existing target
        assertThatThrownBy(() -> cmd.run(List.of("   //server/share/a.py"), new DefaultApplicationArguments()))
                .isInstanceOf(UsageException.class);
        assertThatThrownBy(() -> cmd.run(List.of("   C:rel.py"), new DefaultApplicationArguments()))
                .isInstanceOf(UsageException.class);
        assertThatThrownBy(() -> cmd.run(List.of("   "), new DefaultApplicationArguments()))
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
                        "--oidc-token-file=" + tokenFile, "--url=https://example.test"));
        ciCmd.run(List.of(tree.resolve("sample_test.py").toString()),
                new DefaultApplicationArguments("--root=" + tree, "--ci", "--project=P", "--oidc",
                        "--oidc-token-file=" + tmp.resolve("future.jwt"), "--url=https://example.test"));
        org.mockito.ArgumentCaptor<org.veridger.cli.attachment.CiUploadClient.Request> captor =
                org.mockito.ArgumentCaptor.forClass(org.veridger.cli.attachment.CiUploadClient.Request.class);
        org.mockito.Mockito.verify(mockCi, org.mockito.Mockito.times(2)).upload(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(req -> {
            assertThat(req.format()).isEqualTo("MANIFEST_NDJSON");
            assertThat(req.sync()).isTrue();
        });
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
