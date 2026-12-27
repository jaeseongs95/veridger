// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testformat.JUnitXmlReader.XmlCase;
import org.veridger.testformat.TestRecord.ResultLine;
import org.veridger.testformat.TestRecord.TestLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;

@VeridgerKind("UNIT")
class TestFileReadersTest {

    /** A text that stands for what a file holds: no refusal and no record may carry it. */
    private static final String SECRET = "s3cr3t-content-marker";

    static final String SUREFIRE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="org.example.CartTest" tests="4" failures="1" errors="0" skipped="1">
              <properties><property name="java.version" value="25"/></properties>
              <testcase name="addsItem" classname="org.example.CartTest" time="0.012">
                <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0001"/></properties>
              </testcase>
              <testcase name="removesItem" classname="org.example.CartTest" time="1,234.5">
                <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0002, SHOP-TC-UNIT-0003"/></properties>
                <flakyFailure message="expected 1 but was 2" type="org.opentest4j.AssertionFailedError">
                  <stackTrace>at org.example.CartTest.removesItem(CartTest.java:42)</stackTrace>
                  <system-out>%s</system-out>
                </flakyFailure>
              </testcase>
              <testcase name="totals" classname="org.example.CartTest" time="0.5">
                <properties><property name="tier" value="slow"/><property name="veridger.case_id" value="SHOP-TC-UNIT-0004"/></properties>
                <failure message="total was 0" type="java.lang.AssertionError">java.lang.AssertionError: total was 0
                    at org.example.CartTest.totals(CartTest.java:50)</failure>
                <rerunFailure message="total was 0" type="java.lang.AssertionError"/>
                <rerunFailure message="total was 0" type="java.lang.AssertionError"/>
                <system-out>%s</system-out>
                <system-err>%s</system-err>
              </testcase>
              <testcase name="slow" classname="org.example.CartTest">
                <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0005"/></properties>
                <skipped message="disabled on CI"/>
              </testcase>
              <testcase name="isListed" classname="org.example.CartTest"/>
            </testsuite>
            """.formatted(SECRET, SECRET, SECRET);

    static final String GRADLE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="org.example.CartTest" tests="3" skipped="0" failures="1" errors="0" hostname="h" time="0.6">
              <properties/>
              <testcase name="removesItem()" classname="org.example.CartTest" time="0.1">
                <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0002"/></properties>
                <failure message="org.opentest4j.AssertionFailedError: expected 1 but was 2" type="AssertionFailedError">trace</failure>
              </testcase>
              <testcase name="removesItem()" classname="org.example.CartTest" time="0.2"/>
              <testcase name="totals()[1]" classname="org.example.CartTest" time="0.3">
                <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0004"/></properties>
                <failure message="total was 0" type="AssertionError">trace</failure>
              </testcase>
              <testcase name="totals()[2]" classname="org.example.CartTest" time="0.4">
                <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0004"/></properties>
              </testcase>
              <system-out><![CDATA[%s]]></system-out>
            </testsuite>
            """.formatted(SECRET);

    static final String JEST = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuites name="jest tests" tests="3" failures="1" errors="0" time="1.2">
              <testsuite name="Cart" errors="0" failures="1" skipped="1" timestamp="2026-12-12T00:00:00" time="1.2" tests="3">
                <testcase classname="Cart totals" name="Cart totals" time="0.01" file="src/cart.test.ts">
                  <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0004"/></properties>
                  <failure>Error: expect(received).toBe(expected)
            Expected: 3</failure>
                </testcase>
              </testsuite>
            </testsuites>
            """;

    static final String PYTEST = """
            <?xml version="1.0" encoding="utf-8"?><testsuites><testsuite name="pytest" errors="1" failures="0" skipped="0" tests="3" time="0.1">
            <testcase classname="tests.test_cart" name="test_total" time="0.002">
              <properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0004"/></properties>
              <rerun message="flaky">assert 0 == 3</rerun>
            </testcase>
            <testcase classname="tests.test_cart" name="test_db" time="0.003"><properties><property name="veridger.case_id" value="SHOP-TC-INT-0001"/></properties><error message="failed on setup with &quot;KeyError&quot;">KeyError: db</error></testcase>
            </testsuite></testsuites>
            """;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0575")
    @Test
    @DisplayName("TCM-ING-01 Surefire XML: each case number has the result of its test, a test of two cases gives two, one without a number gives none; a flaky failure passes on a retry, rerun failures add attempts, and only the message is kept, never the trace or the output")
    void surefire() {
        XmlCaseMerger merger = new XmlCaseMerger();
        assertThat(JUnitXmlReader.read(utf8(SUREFIRE), merger::add)).isEqualTo(5);
        assertThat(merger.tests()).isEqualTo(5);
        assertThat(merger.unnumbered()).isEqualTo(1);
        assertThat(merger.size()).isEqualTo(5);

        List<ResultLine> results = merger.results();
        assertThat(results).extracting(ResultLine::caseId).containsExactly("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002",
                "SHOP-TC-UNIT-0003", "SHOP-TC-UNIT-0004", "SHOP-TC-UNIT-0005");
        TestCaseResult flaky = TestCaseResult.single(null, TestOutcome.PASS, true, 2, 1_234_500L, "expected 1 but was 2");
        assertThat(results).extracting(ResultLine::result).containsExactly(
                TestCaseResult.single(null, TestOutcome.PASS, false, 1, 12L, null), flaky, flaky,
                TestCaseResult.single(null, TestOutcome.FAIL, false, 3, 500L, "total was 0"),
                TestCaseResult.single(null, TestOutcome.SKIP, false, 1, null, "disabled on CI"));
        assertThat(results.toString()).doesNotContain(SECRET, "CartTest.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0578")
    @Test
    @DisplayName("TCM-ING-02 Gradle, jest-junit and pytest XML: a test written twice is one retry and keeps the number of either, two rows of one case are its parts and the one that passes hides no failure, a pytest rerun counts")
    void otherReporters() throws IOException {
        List<ResultLine> gradle = merged(GRADLE);
        assertThat(gradle).extracting(ResultLine::caseId).containsExactly("SHOP-TC-UNIT-0002", "SHOP-TC-UNIT-0004");
        assertThat(gradle.getFirst().result()).isEqualTo(TestCaseResult.single(null, TestOutcome.PASS, true, 2, 300L,
                "org.opentest4j.AssertionFailedError: expected 1 but was 2"));
        assertThat(gradle.getLast().result()).isEqualTo(new TestCaseResult(TestOutcome.FAIL, false, 2, 700L, "total was 0", 2,
                List.of(new TestResultPart(null, "org.example.CartTest.totals()[1]", TestOutcome.FAIL, false, 300L, "total was 0"),
                        new TestResultPart(null, "org.example.CartTest.totals()[2]", TestOutcome.PASS, false, 400L, null))));

        List<ResultLine> jest = merged(JEST);
        assertThat(jest).singleElement().extracting(ResultLine::result).isEqualTo(TestCaseResult.single(null, TestOutcome.FAIL,
                false, 1, 10L, "Error: expect(received).toBe(expected)"));

        List<ResultLine> pytest = merged(PYTEST);
        assertThat(pytest).extracting(ResultLine::caseId).containsExactly("SHOP-TC-UNIT-0004", "SHOP-TC-INT-0001");
        assertThat(pytest).extracting(ResultLine::result).containsExactly(
                TestCaseResult.single(null, TestOutcome.PASS, true, 2, 2L, "flaky"),
                TestCaseResult.single(null, TestOutcome.ERROR, false, 1, 3L, "failed on setup with \"KeyError\""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7849")
    @ParameterizedTest
    @CsvSource({"'PASS,FAIL', FAIL, false", "'FAIL,PASS,FAIL', FAIL, false", "'PASS,ERROR,PASS', PASS, true",
        "'FAIL,PASS', PASS, true"})
    @DisplayName("a test that one XML file lists several times has the outcome of its last attempt, as the adapters report it")
    void theLastAttemptCounts(String attempts, TestOutcome outcome, boolean flaky) throws IOException {
        String cases = Stream.of(attempts.split(",")).map(attempt -> """
                <testcase classname="A" name="t"><properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0001"/></properties>%s</testcase>
                """.formatted(Map.of("FAIL", "<failure message=\"wrong\"/>", "ERROR", "<error message=\"wrong\"/>")
                        .getOrDefault(attempt, ""))).collect(Collectors.joining());

        assertThat(merged("<testsuite>" + cases + "</testsuite>")).singleElement().extracting(ResultLine::result)
                .satisfies(result -> {
                    assertThat(result.outcome()).isEqualTo(outcome);
                    assertThat(result.flaky()).isEqualTo(flaky);
                    assertThat(result.attempts()).isEqualTo(attempts.split(",").length);
                    assertThat(result.message()).isEqualTo("wrong");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7715")
    @Test
    @DisplayName("the same test in a second file is a second run and no retry: its pass there does not hide the failure here, in either order")
    void aSecondFileIsNoRetry() {
        String failed = """
                <testsuite><testcase classname="A" name="t" time="1"><properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0001"/></properties>
                <failure message="wrong"/></testcase></testsuite>""";
        String passed = """
                <testsuite><testcase classname="A" name="t" time="2"><properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0001"/></properties>
                </testcase></testsuite>""";

        for (List<String> files : List.of(List.of(failed, passed), List.of(passed, failed))) {
            XmlCaseMerger merger = new XmlCaseMerger();
            for (String file : files) {
                merger.startFile();
                JUnitXmlReader.read(utf8(file), merger::add);
            }

            assertThat(merger.results()).singleElement().extracting(ResultLine::result).satisfies(result -> {
                assertThat(result.outcome()).isEqualTo(TestOutcome.FAIL);
                assertThat(result.flaky()).isFalse();
                assertThat(result.attempts()).isEqualTo(2);
                assertThat(result.durationMs()).isEqualTo(3000L);
                assertThat(result.message()).isEqualTo("wrong");
                assertThat(result.partCount()).isEqualTo(1);
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7716")
    @Test
    @DisplayName("a property of a case number that holds no number, a wrong one or one twice is refused with its line; a test has as many numbers as it checks")
    void aWrongCaseNumberOfAnXmlFileIsRefused() {
        List<String> many = IntStream.rangeClosed(1, 201).mapToObj("SHOP-TC-UNIT-%04d"::formatted).toList();
        List<XmlCase> cases = new ArrayList<>();
        JUnitXmlReader.read(utf8("<testsuite><testcase name=\"t\"><properties><property name=\"veridger.case_id\" value=\""
                + String.join(",", many) + "\"/></properties></testcase></testsuite>"), cases::add);
        assertThat(cases).singleElement().satisfies(read -> assertThat(read.caseIds()).isEqualTo(many));
        for (String value : List.of("", " ", "SHOP-TC-UNIT-1", "shop-tc-unit-0001", "SHOP-TC-UNIT-0001,",
                "SHOP-TC-UNIT-0001,SHOP-TC-UNIT-0001")) {
            IngestFormatException refused = refusal("<testsuite>\n<testcase name=\"t\"><properties>\n"
                    + "<property name=\"veridger.case_id\" value=\"" + value + "\"/></properties></testcase></testsuite>");
            assertThat(refused.problem()).as(value).isEqualTo(IngestProblem.BAD_KEY);
            assertThat(refused.line()).as(value).isEqualTo(3);
            assertThat(refused.field()).as(value).contains(JUnitXmlReader.CASE_ID_PROPERTY);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7717")
    @Test
    @DisplayName("only a property of the test itself names its cases: the one of a suite or of a deeper element does not")
    void onlyThePropertyOfTheTestCounts() throws IOException {
        String property = "<properties><property name=\"veridger.case_id\" value=\"SHOP-TC-UNIT-0001\"/></properties>";
        assertThat(merged("<testsuite>" + property + "<testcase name=\"t\"/></testsuite>")).isEmpty();
        assertThat(merged("<testsuite><testcase name=\"t\"><system-out>" + property + "</system-out></testcase></testsuite>"))
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0577")
    @Test
    @DisplayName("TCM-ING-03 the converted results write and read back as the same v3 manifest lines, parts included, byte for byte the same each time")
    void roundTrip() throws IOException {
        List<TestRecord> written = new ArrayList<>();
        written.add(new TestRecord.Header("ledger-cli tests-convert", "18.0.0", "backend", "ubuntu", 1));
        written.add(new TestLine("org.example.CartTest.addsItem()", "UNIT", List.of("SHOP-TC-UNIT-0001"), "junit5",
                "src/CartTest.java", true, 2));
        written.add(new TestLine("org.example.CartTest.isListed()", "UNIT", List.of(), null, null, false, 3));
        written.addAll(merged(SUREFIRE));
        written.add(new ResultLine("SHOP-TC-INT-0001", new TestCaseResult(TestOutcome.ERROR, false, 4, 9L, "broken", 201,
                List.of(new TestResultPart("ubuntu", "one", TestOutcome.ERROR, false, 5L, "broken"),
                        new TestResultPart("windows", null, TestOutcome.PASS, true, null, "slow"))), 9));
        String first = ndjson(written);
        List<TestRecord> read = new ArrayList<>();
        TestNdjsonReader.read(utf8(first), read::add);

        assertThat(ndjson(read)).isEqualTo(first);
        assertThat(read.subList(1, 3)).isEqualTo(written.subList(1, 3));
        assertThat(((ResultLine) read.getLast()).result()).isEqualTo(((ResultLine) written.getLast()).result());
        assertThat(first.lines().toList()).hasSize(9)
                .allSatisfy(line -> assertThat(line).startsWith("{\"format_version\":3,\"kind\":"));
        assertThat(first).contains("\"flaky\":true,\"attempts\":2,\"duration_ms\":1234500");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0579")
    @Test
    @DisplayName("TCM-ING-04 XXE, billion laughs and any document type are refused before an entity is read, and the refusal holds no text of the file")
    void doctypeIsRefused() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE testsuite [<!ENTITY x SYSTEM "file:///etc/passwd">]>
                <testsuite><testcase name="&x;"/></testsuite>
                """;
        String laughs = """
                <?xml version="1.0"?>
                <!DOCTYPE lolz [<!ENTITY lol "lol"><!ENTITY lol1 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
                <!ENTITY lol2 "&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;&lol1;">]>
                <testsuite><testcase name="&lol2;" classname="%s"/></testsuite>
                """.formatted(SECRET);
        assertThat(refusal(xxe).problem()).isEqualTo(IngestProblem.DOCTYPE);
        IngestFormatException refused = refusal(laughs);
        assertThat(refused.problem()).isEqualTo(IngestProblem.DOCTYPE);
        assertThat(refused.line()).isBetween(2L, 3L);
        assertThat(refused.getMessage()).doesNotContain(SECRET, "lol");
        assertThat(refused.getCause()).isNull();
        assertThat(refusal("<testsuite><testcase name=\"&undeclared;\"/></testsuite>").problem())
                .isEqualTo(IngestProblem.MALFORMED_XML);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0574")
    @Test
    @DisplayName("TCM-ING-05 deep nesting, too many attributes and a root that is no test suite are refused; an oversized text is cut, not kept whole")
    void xmlLimits() {
        String deep = "<testsuite>" + "<a>".repeat(40) + "</a>".repeat(40) + "</testsuite>";
        assertThat(refusal(deep).problem()).isEqualTo(IngestProblem.TOO_DEEP);

        StringBuilder attributes = new StringBuilder("<testsuite><testcase name=\"t\"");
        for (int i = 0; i < 70; i++) {
            attributes.append(" a").append(i).append("=\"v\"");
        }
        assertThat(refusal(attributes.append("/></testsuite>").toString()).problem())
                .isEqualTo(IngestProblem.TOO_MANY_ATTRIBUTES);
        assertThat(refusal("<html><body/></html>").problem()).isEqualTo(IngestProblem.NOT_JUNIT);
        assertThat(refusal("<testsuite><testcase classname=\"c\"/></testsuite>").problem()).isEqualTo(IngestProblem.BAD_FIELD);

        // the tests of a file have no limit
        assertThat(JUnitXmlReader.read(utf8("<testsuite>" + "<testcase name=\"t\"/>".repeat(100_001) + "</testsuite>"), _ -> { }))
                .isEqualTo(100_001);

        List<XmlCase> cases = new ArrayList<>();
        JUnitXmlReader.read(utf8("<testsuite><testcase name=\"t\"><failure>" + "x".repeat(200_000)
                + "</failure></testcase></testsuite>"), cases::add);
        assertThat(cases.getFirst().message()).hasSize(2000);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0580")
    @Test
    @DisplayName("TCM-ING-06 a gzip bomb stops at the expansion limit, a file over 64 MiB is refused, and a gzip file within the limits reads like the plain one")
    void compression() throws IOException {
        // it starts like an XML file, so its syntax is known and only the limit can stop it
        byte[] expanded = new byte[1024 * 1024];
        expanded[0] = '<';
        byte[] bomb = gzip(expanded);
        assertThat(bomb.length * (long) IngestLimits.MAX_EXPANSION_RATIO).as("the limit is below what the bomb expands to")
                .isLessThan(expanded.length);
        assertThatThrownBy(() -> {
            try (TestFileInput.Opened opened = TestFileInput.open(new ByteArrayInputStream(bomb), bomb.length)) {
                opened.content().transferTo(OutputSink.INSTANCE);
            }
        }).isInstanceOfSatisfying(IngestFormatException.class,
                e -> assertThat(e.problem()).isEqualTo(IngestProblem.EXPANDS_TOO_MUCH));

        assertThatThrownBy(() -> TestFileInput.open(InputStream.nullInputStream(), IngestLimits.MAX_FILE_BYTES + 1))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_LARGE));
        byte[] plain = "<?xml version=\"1.0\"?><testsuite/>".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(plain), plain.length - 5).content()
                .transferTo(OutputSink.INSTANCE)).isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_LARGE));

        byte[] packed = gzip(SUREFIRE.getBytes(StandardCharsets.UTF_8));
        try (TestFileInput.Opened opened = TestFileInput.open(new ByteArrayInputStream(packed), packed.length)) {
            assertThat(opened.syntax()).isEqualTo(TestFileSyntax.JUNIT_XML);
            XmlCaseMerger merger = new XmlCaseMerger();
            JUnitXmlReader.read(opened.content(), merger::add);
            assertThat(merger.results()).isEqualTo(merged(SUREFIRE));
        }
        byte[] manifest = ("\uFEFF " + ManifestText.HEADER).getBytes(StandardCharsets.UTF_8);
        assertThat(TestFileInput.open(new ByteArrayInputStream(manifest), manifest.length).syntax())
                .isEqualTo(TestFileSyntax.NDJSON);
        byte[] other = "PK\u0003\u0004".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(other), other.length))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0573")
    @Test
    @DisplayName("TCM-ING-07 manifest v3: bad UTF-8, a field named twice (also inside a nested object), a missing or another format version and an unknown kind are refused with the line")
    void manifestRefusals() {
        String header = ManifestText.HEADER;
        byte[] badUtf8 = (header + "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a").getBytes(StandardCharsets.UTF_8);
        byte[] broken = new byte[badUtf8.length + 3];
        System.arraycopy(badUtf8, 0, broken, 0, badUtf8.length);
        broken[badUtf8.length] = (byte) 0xC3;
        broken[badUtf8.length + 1] = (byte) 0x28;
        broken[badUtf8.length + 2] = '"';
        assertThat(ManifestText.refusal(broken)).satisfies(e -> {
            assertThat(e.problem()).isEqualTo(IngestProblem.BAD_ENCODING);
            assertThat(e.line()).isEqualTo(2);
        });
        assertProblem(header + "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a\",\"name\":\"b\",\"case_kind\":\"UNIT\"}",
                IngestProblem.DUPLICATE_FIELD);
        assertProblem(header + ManifestText.result(ManifestText.CASE, "PASS", ",\"x\":{\"y\":1,\"y\":2}"),
                IngestProblem.DUPLICATE_FIELD);
        assertProblem("{\"kind\":\"header\"}", IngestProblem.NO_FORMAT_VERSION);
        for (String version : List.of("1", "2", "4", "\"3\"", "3.0")) {
            assertProblem("{\"format_version\":" + version + ",\"kind\":\"header\",\"suite\":\"backend\"}",
                    IngestProblem.UNKNOWN_FORMAT_VERSION);
        }
        assertProblem(header + "{\"format_version\":3,\"kind\":\"case\"}", IngestProblem.UNKNOWN_KIND);
        assertProblem(ManifestText.result(ManifestText.CASE, "PASS", ""), IngestProblem.NO_HEADER);
        assertProblem(header + header, IngestProblem.HEADER_TWICE);
        assertProblem(header + "[1,2]", IngestProblem.BAD_JSON);
        assertProblem(header + "{\"format_version\":3} {}", IngestProblem.BAD_JSON);
        assertProblem(header + "{\"format_version\":3,\"kind\":\"result\",\"outcome\":\"PASS\"}", IngestProblem.BAD_KEY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0576")
    @Test
    @DisplayName("TCM-ING-08 manifest v3: a project field, a name or a number given twice, a number of another kind, deep nesting and long strings are refused; a message masks ledger ids, and a field of a later version is skipped")
    void manifestLimits() {
        String header = ManifestText.HEADER;
        assertProblem(header + ManifestText.test("a", ",\"project_id\":\"P\""), IngestProblem.PROJECT_FIELD);
        assertProblem("{\"format_version\":3,\"kind\":\"header\",\"suite\":\"s\",\"project\":\"P\"}", IngestProblem.PROJECT_FIELD);
        assertRefusedAt(header + ManifestText.test("a", "") + ManifestText.test("a", ""), IngestProblem.KEY_TWICE, "name");
        assertRefusedAt(header + ManifestText.test("a", "", ManifestText.CASE) + ManifestText.test("b", "", ManifestText.CASE),
                IngestProblem.KEY_TWICE, "case_ids");
        assertRefusedAt(header + ManifestText.result(ManifestText.CASE, "PASS", "")
                + ManifestText.result(ManifestText.CASE, "FAIL", ""), IngestProblem.KEY_TWICE, "case_id");
        assertRefusedAt(header + ManifestText.test("a", "", ManifestText.CASE) + ManifestText.test("b", "", "SHOP-TC-INT-0001"),
                IngestProblem.KIND_MISMATCH, "case_ids");
        String nested = "[".repeat(20) + "]".repeat(20);
        assertProblem(header + ManifestText.test("a", ",\"x\":" + nested), IngestProblem.JSON_LIMIT);
        String longString = "\"" + "y".repeat(70_000) + "\"";
        assertProblem(header + ManifestText.test("a", ",\"x\":" + longString), IngestProblem.JSON_LIMIT);

        List<TestRecord> records = ManifestText.read(header
                + ManifestText.test("a fixes ACME-I-0007", ",\"disabled\":true,\"future\":{\"z\":[1]}", ManifestText.CASE)
                + "\n" + ManifestText.result(ManifestText.CASE, "PASS", ",\"message\":\"see ACME-T-0092\"").strip() + "\r\n");
        assertThat(records.subList(1, 3)).containsExactly(
                new TestLine("a fixes ACME-I-0007", "UNIT", List.of(ManifestText.CASE), null, null, true, 2),
                new ResultLine(ManifestText.CASE, TestCaseResult.single(null, TestOutcome.PASS, false, 1, null, "see [id]"), 4));
    }

    private static void assertProblem(String manifest, IngestProblem problem) {
        IngestFormatException refused = ManifestText.refusal(manifest);
        assertThat(refused.problem()).as(manifest.substring(0, Math.min(200, manifest.length()))).isEqualTo(problem);
        assertThat(refused.getMessage()).doesNotContain("\"");
    }

    /** Asserts a refusal of the third line, the second after the header. */
    private static void assertRefusedAt(String manifest, IngestProblem problem, String field) {
        assertProblem(manifest, problem);
        IngestFormatException refused = ManifestText.refusal(manifest);
        assertThat(refused.line()).isEqualTo(3);
        assertThat(refused.field()).contains(field);
    }

    private static List<ResultLine> merged(String xml) throws IOException {
        XmlCaseMerger merger = new XmlCaseMerger();
        try (InputStream in = utf8(xml)) {
            JUnitXmlReader.read(in, merger::add);
        }
        return merger.results();
    }

    private static IngestFormatException refusal(String xml) {
        XmlCaseMerger merger = new XmlCaseMerger();
        List<XmlCase> seen = new ArrayList<>();
        try {
            JUnitXmlReader.read(utf8(xml), found -> {
                seen.add(found);
                merger.add(found);
            });
        } catch (IngestFormatException refused) {
            assertThat(refused.getCause()).isNull();
            return refused;
        }
        throw new AssertionError("not refused: " + seen.size() + " case(s) read");
    }

    private static String ndjson(List<TestRecord> records) throws IOException {
        StringWriter out = new StringWriter();
        TestNdjsonWriter writer = new TestNdjsonWriter(out);
        for (TestRecord record : records) {
            writer.write(record);
        }
        return out.toString();
    }

    private static InputStream utf8(String text) {
        return ManifestText.utf8(text);
    }

    private static byte[] gzip(byte[] content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(content);
        }
        return bytes.toByteArray();
    }

    /** Discards what it is given. */
    private static final class OutputSink extends java.io.OutputStream {

        static final OutputSink INSTANCE = new OutputSink();

        @Override
        public void write(int b) {
            // discarded
        }

        @Override
        public void write(byte[] b, int off, int len) {
            // discarded
        }
    }
}
