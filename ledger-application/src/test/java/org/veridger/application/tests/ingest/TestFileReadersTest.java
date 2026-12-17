// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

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
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.tests.ingest.JUnitXmlReader.XmlCase;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestOutcome;

class TestFileReadersTest {

    /** A text that stands for what a file holds: no refusal and no record may carry it. */
    private static final String SECRET = "s3cr3t-content-marker";

    static final String SUREFIRE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="org.example.CartTest" tests="4" failures="1" errors="0" skipped="1">
              <properties><property name="java.version" value="25"/></properties>
              <testcase name="addsItem" classname="org.example.CartTest" time="0.012"/>
              <testcase name="removesItem" classname="org.example.CartTest" time="1,234.5">
                <flakyFailure message="expected 1 but was 2" type="org.opentest4j.AssertionFailedError">
                  <stackTrace>at org.example.CartTest.removesItem(CartTest.java:42)</stackTrace>
                  <system-out>%s</system-out>
                </flakyFailure>
              </testcase>
              <testcase name="totals" classname="org.example.CartTest" time="0.5">
                <failure message="total was 0" type="java.lang.AssertionError">java.lang.AssertionError: total was 0
                    at org.example.CartTest.totals(CartTest.java:50)</failure>
                <rerunFailure message="total was 0" type="java.lang.AssertionError"/>
                <rerunFailure message="total was 0" type="java.lang.AssertionError"/>
                <system-out>%s</system-out>
                <system-err>%s</system-err>
              </testcase>
              <testcase name="slow" classname="org.example.CartTest"><skipped message="disabled on CI"/></testcase>
            </testsuite>
            """.formatted(SECRET, SECRET, SECRET);

    static final String GRADLE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="org.example.CartTest" tests="3" skipped="0" failures="1" errors="0" hostname="h" time="0.6">
              <properties/>
              <testcase name="addsItem()" classname="org.example.CartTest" time="0.012"/>
              <testcase name="removesItem()" classname="org.example.CartTest" time="0.1">
                <failure message="org.opentest4j.AssertionFailedError: expected 1 but was 2" type="AssertionFailedError">trace</failure>
              </testcase>
              <testcase name="removesItem()" classname="org.example.CartTest" time="0.2"/>
              <testcase name="totals()" classname="org.example.CartTest" time="0.3">
                <failure message="total was 0" type="AssertionError">trace</failure>
              </testcase>
              <system-out><![CDATA[%s]]></system-out>
            </testsuite>
            """.formatted(SECRET);

    static final String JEST = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuites name="jest tests" tests="3" failures="1" errors="0" time="1.2">
              <testsuite name="Cart" errors="0" failures="1" skipped="1" timestamp="2026-12-12T00:00:00" time="1.2" tests="3">
                <testcase classname="Cart adds an item" name="Cart adds an item" time="0.004" file="src/cart.test.ts"/>
                <testcase classname="Cart totals" name="Cart totals" time="0.01" file="src/cart.test.ts">
                  <failure>Error: expect(received).toBe(expected)
            Expected: 3</failure>
                </testcase>
                <testcase classname="Cart later" name="Cart later" time="0"><skipped/></testcase>
              </testsuite>
            </testsuites>
            """;

    static final String PYTEST = """
            <?xml version="1.0" encoding="utf-8"?><testsuites><testsuite name="pytest" errors="1" failures="0" skipped="0" tests="3" time="0.1">
            <testcase classname="tests.test_cart" name="test_add[1-2]" file="tests/test_cart.py" line="3" time="0.001"/>
            <testcase classname="tests.test_cart" name="test_total" time="0.002">
              <rerun message="flaky">assert 0 == 3</rerun>
            </testcase>
            <testcase classname="tests.test_cart" name="test_db" time="0.003"><error message="failed on setup with &quot;KeyError&quot;">KeyError: db</error></testcase>
            </testsuite></testsuites>
            """;

    @Test
    @DisplayName("TCM-ING-01 Surefire XML: a flaky failure passes on a retry, rerun failures add attempts, a skip stays a skip, and only the message is kept, never the trace or the output")
    void surefire() throws IOException {
        List<ResultLine> results = merged(SUREFIRE);

        assertThat(results).extracting(r -> r.testRef().value()).containsExactly("org.example.CartTest.addsItem",
                "org.example.CartTest.removesItem", "org.example.CartTest.totals", "org.example.CartTest.slow");
        assertThat(results.get(0)).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isFalse();
            assertThat(r.attempts()).isEqualTo(1);
            assertThat(r.durationMs()).isEqualTo(12L);
        });
        assertThat(results.get(1)).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.durationMs()).isEqualTo(1_234_500L);
            assertThat(r.message()).isEqualTo("expected 1 but was 2");
        });
        assertThat(results.get(2)).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.FAIL);
            assertThat(r.attempts()).isEqualTo(3);
            assertThat(r.message()).isEqualTo("total was 0");
        });
        assertThat(results.get(3).outcome()).isEqualTo(TestOutcome.SKIP);
        assertThat(results).allSatisfy(r -> assertThat(String.valueOf(r.message())).doesNotContain(SECRET, "CartTest.java"));
    }

    @Test
    @DisplayName("TCM-ING-02 Gradle, jest-junit and pytest XML become the same results: a case written twice is one retry, the jest name is the key alone, a pytest rerun counts")
    void otherReporters() throws IOException {
        List<ResultLine> gradle = merged(GRADLE);
        assertThat(gradle).extracting(r -> r.testRef().value()).containsExactly("org.example.CartTest.addsItem()",
                "org.example.CartTest.removesItem()", "org.example.CartTest.totals()");
        assertThat(gradle.get(1)).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.durationMs()).isEqualTo(300L);
        });
        assertThat(gradle.get(2).outcome()).isEqualTo(TestOutcome.FAIL);

        List<ResultLine> jest = merged(JEST);
        assertThat(jest).extracting(r -> r.testRef().value()).containsExactly("Cart adds an item", "Cart totals", "Cart later");
        assertThat(jest).extracting(ResultLine::outcome).containsExactly(TestOutcome.PASS, TestOutcome.FAIL, TestOutcome.SKIP);
        assertThat(jest.get(1).message()).isEqualTo("Error: expect(received).toBe(expected)");

        List<ResultLine> pytest = merged(PYTEST);
        assertThat(pytest).extracting(r -> r.testRef().value()).containsExactly("tests.test_cart.test_add[1-2]",
                "tests.test_cart.test_total", "tests.test_cart.test_db");
        assertThat(pytest.get(1)).satisfies(r -> {
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
        });
        assertThat(pytest.get(2).outcome()).isEqualTo(TestOutcome.ERROR);
        assertThat(pytest.get(2).message()).isEqualTo("failed on setup with \"KeyError\"");

        XmlCaseMerger cases = new XmlCaseMerger();
        JUnitXmlReader.read(utf8(JEST), cases::add);
        assertThat(cases.cases("jest")).first().satisfies(c -> {
            assertThat(c.caseKind()).isEqualTo("UNIT");
            assertThat(c.title()).isEqualTo("Cart adds an item");
            assertThat(c.purpose()).isEqualTo("Cart adds an item");
            assertThat(c.path()).isEqualTo("src/cart.test.ts");
            assertThat(c.framework()).isEqualTo("jest");
        });
    }

    @Test
    @DisplayName("TCM-ING-03 the converted results write and read back as the same v2 manifest lines, byte for byte the same each time")
    void roundTrip() throws IOException {
        List<TestRecord> written = new ArrayList<>();
        written.add(new TestRecord.Header("ledger-cli tests-convert", "17.0.0", 1));
        written.addAll(merged(SUREFIRE));
        String first = ndjson(written);
        List<TestRecord> read = new ArrayList<>();
        TestNdjsonReader.read(utf8(first), read::add);

        assertThat(ndjson(read)).isEqualTo(first);
        assertThat(first.lines().toList()).hasSize(5)
                .allSatisfy(line -> assertThat(line).startsWith("{\"format_version\":2,\"kind\":"));
        assertThat(first).contains("\"flaky\":true,\"attempts\":2,\"duration_ms\":1234500");
    }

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

    @Test
    @DisplayName("TCM-ING-05 deep nesting, too many attributes, too many cases and a root that is no test suite are refused; an oversized text is cut, not kept whole")
    void xmlLimits() throws IOException {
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
        assertThat(refusal("<testsuite><testcase name=\"ACME-T-0001 works\"/></testsuite>").problem())
                .isEqualTo(IngestProblem.BAD_KEY);

        StringBuilder many = new StringBuilder("<testsuite>");
        for (int i = 0; i <= IngestLimits.MAX_CASES; i++) {
            many.append("<testcase name=\"t").append(i).append("\"/>");
        }
        assertThat(refusal(many.append("</testsuite>").toString()).problem()).isEqualTo(IngestProblem.TOO_MANY_CASES);

        String huge = "<testsuite><testcase name=\"t\"><failure>" + "x".repeat(200_000) + "</failure></testcase></testsuite>";
        List<ResultLine> results = merged(huge);
        assertThat(results.getFirst().message()).hasSize(2000);
    }

    @Test
    @DisplayName("TCM-ING-06 a gzip bomb stops at the expansion limit, a file over 64 MiB is refused, and a gzip file within the limits reads like the plain one")
    void compression() throws IOException {
        byte[] bomb = gzip(new byte[20 * 1024 * 1024]);
        assertThat(bomb.length).isLessThan(100_000);
        assertThatThrownBy(() -> {
            try (TestFileInput.Opened opened = TestFileInput.open(new ByteArrayInputStream(bomb), bomb.length)) {
                opened.content().transferTo(OutputSink.INSTANCE);
            }
        }).isInstanceOfSatisfying(IngestFormatException.class, e -> assertThat(e.problem())
                .isIn(IngestProblem.EXPANDS_TOO_MUCH, IngestProblem.UNKNOWN_SYNTAX));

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
        byte[] manifest = "\uFEFF {\"format_version\":2,\"kind\":\"header\"}\n".getBytes(StandardCharsets.UTF_8);
        assertThat(TestFileInput.open(new ByteArrayInputStream(manifest), manifest.length).syntax())
                .isEqualTo(TestFileSyntax.NDJSON);
        byte[] other = "PK\u0003\u0004".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(other), other.length))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));
    }

    @Test
    @DisplayName("TCM-ING-07 manifest v2: bad UTF-8, a field named twice (also inside a nested object), a missing or unknown format version and an unknown kind are refused with the line")
    void manifestRefusals() {
        String header = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"t\"}\n";
        byte[] badUtf8 = (header + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a").getBytes(StandardCharsets.UTF_8);
        byte[] broken = new byte[badUtf8.length + 3];
        System.arraycopy(badUtf8, 0, broken, 0, badUtf8.length);
        broken[badUtf8.length] = (byte) 0xC3;
        broken[badUtf8.length + 1] = (byte) 0x28;
        broken[badUtf8.length + 2] = '"';
        assertThat(manifestRefusal(broken)).satisfies(e -> {
            assertThat(e.problem()).isEqualTo(IngestProblem.BAD_ENCODING);
            assertThat(e.line()).isEqualTo(2);
        });
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"test_ref\":\"b\",\"outcome\":\"PASS\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.DUPLICATE_FIELD);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"outcome\":\"PASS\",\"x\":{\"y\":1,\"y\":2}}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.DUPLICATE_FIELD);
        assertThat(manifestRefusal("{\"kind\":\"header\"}")).extracting(IngestFormatException::problem)
                .isEqualTo(IngestProblem.NO_FORMAT_VERSION);
        assertThat(manifestRefusal("{\"format_version\":1,\"kind\":\"header\"}")).extracting(IngestFormatException::problem)
                .isEqualTo(IngestProblem.UNKNOWN_FORMAT_VERSION);
        assertThat(manifestRefusal("{\"format_version\":3,\"kind\":\"header\"}")).extracting(IngestFormatException::problem)
                .isEqualTo(IngestProblem.UNKNOWN_FORMAT_VERSION);
        assertThat(manifestRefusal("{\"format_version\":\"2\",\"kind\":\"header\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.UNKNOWN_FORMAT_VERSION);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"suite\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.UNKNOWN_KIND);
        assertThat(manifestRefusal("{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"outcome\":\"PASS\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.NO_HEADER);
        assertThat(manifestRefusal(header + header)).extracting(IngestFormatException::problem)
                .isEqualTo(IngestProblem.HEADER_TWICE);
        assertThat(manifestRefusal(header + "[1,2]")).extracting(IngestFormatException::problem)
                .isEqualTo(IngestProblem.BAD_JSON);
        assertThat(manifestRefusal(header + "{\"format_version\":2} {}")).extracting(IngestFormatException::problem)
                .isEqualTo(IngestProblem.BAD_JSON);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"result\",\"outcome\":\"PASS\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.BAD_KEY);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"case_id\":\"ACME-TC-UNIT-0001\",\"outcome\":\"PASS\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.BAD_KEY);
    }

    @Test
    @DisplayName("TCM-ING-08 manifest v2: a project field, a test_ref naming a ledger id, duplicates, deep nesting and long strings are refused; QA prose preserves ledger ids while message masks them")
    void manifestLimits() throws IOException {
        String header = "{\"format_version\":2,\"kind\":\"header\"}\n";
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a\",\"title\":\"T\",\"purpose\":\"P\",\"project_id\":\"P\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.PROJECT_FIELD);
        assertThat(manifestRefusal("{\"format_version\":2,\"kind\":\"header\",\"project\":\"P\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.PROJECT_FIELD);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"ACME-T-0092\",\"title\":\"T\",\"purpose\":\"P\"}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.BAD_KEY);
        String twice = "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a\",\"title\":\"T\",\"purpose\":\"P\"}\n";
        assertThat(manifestRefusal(header + twice + twice)).satisfies(e -> {
            assertThat(e.problem()).isEqualTo(IngestProblem.KEY_TWICE);
            assertThat(e.line()).isEqualTo(3);
        });
        String nested = "[".repeat(20) + "]".repeat(20);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a\",\"title\":\"T\",\"purpose\":\"P\",\"x\":" + nested + "}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.JSON_LIMIT);
        String longString = "\"" + "y".repeat(70_000) + "\"";
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a\",\"title\":\"T\",\"purpose\":\"P\",\"x\":" + longString + "}"))
                .extracting(IngestFormatException::problem).isEqualTo(IngestProblem.JSON_LIMIT);
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"outcome\":\"FAIL\",\"flaky\":true}"))
                .satisfies(e -> assertThat(e.field()).contains("flaky"));
        assertThat(manifestRefusal(header + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"outcome\":\"PASS\",\"attempts\":101}"))
                .satisfies(e -> assertThat(e.field()).contains("attempts"));

        List<TestRecord> records = new ArrayList<>();
        int count = TestNdjsonReader.read(utf8(header
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a\",\"title\":\"fixes ACME-I-0007\",\"purpose\":\"Covers ACME-S-0001\",\"tags\":[\"slow\"],\"disabled\":true,\"future\":{\"z\":[1]}}\n"
                + "\n{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a\",\"outcome\":\"PASS\",\"message\":\"see ACME-T-0092\"}\r\n"
                + "{\"format_version\":2,\"kind\":\"result\",\"case_id\":\"ACME-TC-MANUAL-0001\",\"outcome\":\"PASS\"}\n"),
                records::add);
        assertThat(count).isEqualTo(3);
        assertThat(records.get(1)).isInstanceOfSatisfying(CaseLine.class, c -> {
            assertThat(c.caseKind()).isEqualTo("UNIT");
            assertThat(c.title()).isEqualTo("fixes ACME-I-0007");
            assertThat(c.purpose()).isEqualTo("Covers ACME-S-0001");
            assertThat(c.tags()).containsExactly("slow");
            assertThat(c.disabled()).isTrue();
        });
        assertThat(records.get(2)).isInstanceOfSatisfying(ResultLine.class, r -> {
            assertThat(r.testRef().value()).isEqualTo("a");
            assertThat(r.caseId()).isNull();
            assertThat(r.message()).isEqualTo("see [id]");
            assertThat(r.line()).isEqualTo(4);
        });
        assertThat(records.get(3)).isInstanceOfSatisfying(ResultLine.class, r -> {
            assertThat(r.testRef()).isNull();
            assertThat(r.caseId()).isEqualTo("ACME-TC-MANUAL-0001");
            assertThat(r.line()).isEqualTo(5);
        });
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

    private static IngestFormatException manifestRefusal(String text) {
        return manifestRefusal(text.getBytes(StandardCharsets.UTF_8));
    }

    private static IngestFormatException manifestRefusal(byte[] bytes) {
        try {
            TestNdjsonReader.read(new ByteArrayInputStream(bytes), record -> {
            });
        } catch (IngestFormatException refused) {
            assertThat(refused.getMessage()).doesNotContain("\"");
            return refused;
        } catch (IOException unexpected) {
            throw new AssertionError(unexpected);
        }
        throw new AssertionError("not refused");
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
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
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
