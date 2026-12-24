// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.ingest.JUnitXmlReader.XmlCase;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;

@VeridgerKind("UNIT")
class TestIngestReadersBoundaryTest {

    private static InputStream utf8(String text) {
        return ManifestText.utf8(text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7718")
    @Test
    void testNdjsonReaderEnforcesHeaderLimitsFieldTypesEncodingAndLineBounds() throws Exception {
        // Empty / whitespace-only stream -> NO_HEADER.
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8("   \n\t\n"), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.NO_HEADER));

        // File without trailing newline reads cleanly and exercises Lines.eof == true.
        List<TestRecord> noTrailingNl = new ArrayList<>();
        String noNlBody = """
                {"format_version":3,"kind":"header","suite":"backend","tool":"   ","extra_float":1.5,"extra_int":42,"extra_null":null}
                {"format_version":3,"kind":"test","case_kind":"UNIT","name":"pkg.A.t1()","case_ids":["SHOP-TC-UNIT-0001"],"disabled":false}
                {"format_version":3,"kind":"result","case_id":"SHOP-TC-UNIT-0001","outcome":"PASS","flaky":true}""";
        assertThat(TestNdjsonReader.read(utf8(noNlBody), noTrailingNl::add)).isEqualTo(2);
        ResultLine flakyDefault = (ResultLine) noTrailingNl.getLast();
        assertThat(flakyDefault.result()).isEqualTo(TestCaseResult.single(null, TestOutcome.PASS, true, 2, null, null));

        // Non-BOM 0xEF bytes fail JSON parsing cleanly.
        byte[] efNotBom = new byte[] { (byte) 0xEF, (byte) 0x80, (byte) 0x80 };
        assertThatThrownBy(() -> TestNdjsonReader.read(new ByteArrayInputStream(efNotBom), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_JSON));
        byte[] efBbNotBf = new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xB1 };
        assertThatThrownBy(() -> TestNdjsonReader.read(new ByteArrayInputStream(efBbNotBf), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_JSON));

        // Invalid field values and types; every refusal names its field.
        badResults().forEach((more, field) -> assertBadField(
                ManifestText.HEADER + ManifestText.result(ManifestText.CASE, "PASS", more), field));
        assertBadField(ManifestText.HEADER + ManifestText.result(ManifestText.CASE, "BOGUS", ""), "outcome");
        assertBadField(ManifestText.HEADER + ManifestText.result(ManifestText.CASE, "FAIL", ",\"flaky\":true"), "flaky");
        assertBadField(ManifestText.HEADER + "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a.b\"}\n", "case_kind");
        assertBadField(ManifestText.HEADER + "{\"format_version\":3,\"kind\":\"test\",\"case_kind\":\"UNIT\"}\n", "name");
        assertBadField(ManifestText.HEADER + ManifestText.test("a.b", ",\"framework\":123"), "framework");
        assertBadField(ManifestText.HEADER + ManifestText.test("a.b", ",\"disabled\":\"yes\""), "disabled");
        assertBadField(ManifestText.HEADER + "{\"format_version\":3,\"kind\":\"   \"}\n", "kind");
        assertBadField(ManifestText.HEADER + "{\"format_version\":3,\"kind\":\"12345678901234567\"}\n", "kind");
        assertBadField("{\"format_version\":3,\"kind\":\"header\",\"suite\":\"s\",\"tool\":\"" + "x".repeat(101) + "\"}\n", "tool");

        // Malformed case_id on result line -> BAD_KEY; more numbers on a test than it may have -> BAD_FIELD.
        assertThat(ManifestText.refusal(ManifestText.HEADER + ManifestText.result("BAD-ID", "PASS", "")).problem())
                .isEqualTo(IngestProblem.BAD_KEY);
        String[] manyIds = IntStream.rangeClosed(1, TestNdjsonReader.MAX_CASE_IDS + 1).mapToObj("SHOP-TC-UNIT-%04d"::formatted)
                .toArray(String[]::new);
        assertBadField(ManifestText.HEADER + ManifestText.test("a.b", "", manyIds), "case_ids");

        // Broken JSON syntax -> BAD_JSON.
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8("{broken\n"), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_JSON));

        // Line exceeding MAX_LINE_BYTES -> LINE_TOO_LONG.
        String oversizedLine = "{\"format_version\":3,\"kind\":\"header\",\"tool\":\""
                + "a".repeat(IngestLimits.MAX_LINE_BYTES) + "\"}\n";
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8(oversizedLine), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.LINE_TOO_LONG));

        // One line more than MAX_CASES, and tests that together carry more numbers than that -> TOO_MANY_CASES (streamed without
        // large memory allocation).
        List<IntFunction<String>> tooMany = List.of(
                line -> ManifestText.result("SHOP-TC-UNIT-%06d".formatted(line), "PASS", ""),
                line -> ManifestText.test("t" + line, "", IntStream.range(0, TestNdjsonReader.MAX_CASE_IDS)
                        .mapToObj(i -> "SHOP-TC-UNIT-%08d".formatted(line * TestNdjsonReader.MAX_CASE_IDS + i))
                        .toArray(String[]::new)));
        for (IntFunction<String> lines : tooMany) {
            assertThatThrownBy(() -> TestNdjsonReader.read(new Generated(lines), _ -> { }))
                    .isInstanceOfSatisfying(IngestFormatException.class,
                            e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_MANY_CASES));
        }
    }

    /** Further fields of a result line with the outcome PASS that make it a line to refuse, each with the field that is wrong. */
    private static Map<String, String> badResults() {
        String part = "{\"name\":\"one\",\"outcome\":\"PASS\"}";
        String manyParts = "[" + (part + ",").repeat(TestCaseResult.MAX_PARTS) + part + "]";
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put(",\"attempts\":0", "attempts");
        bad.put(",\"flaky\":true,\"attempts\":1", "attempts");
        bad.put(",\"attempts\":101", "attempts");
        bad.put(",\"duration_ms\":-1", "duration_ms");
        bad.put(",\"duration_ms\":\"10\"", "duration_ms");
        bad.put(",\"duration_ms\":1.5", "duration_ms");
        bad.put(",\"flaky\":\"yes\"", "flaky");
        bad.put(",\"message\":5", "message");
        bad.put(",\"part_count\":1", "parts");
        bad.put(",\"parts\":[" + part + "]", "part_count");
        bad.put(",\"part_count\":0,\"parts\":[" + part + "]", "part_count");
        bad.put(",\"part_count\":2147483648,\"parts\":[" + part + "]", "part_count");
        bad.put(",\"part_count\":2,\"parts\":[" + part + "," + part + "]", "parts");
        bad.put(",\"part_count\":1,\"parts\":[{\"outcome\":\"FAIL\"}]", "parts");
        bad.put(",\"part_count\":1,\"parts\":[1]", "parts");
        bad.put(",\"part_count\":1,\"parts\":\"one\"", "parts");
        bad.put(",\"part_count\":201,\"parts\":" + manyParts, "parts");
        bad.put(",\"part_count\":1,\"parts\":[{\"name\":\"one\"}]", "outcome");
        bad.put(",\"part_count\":1,\"parts\":[{\"name\":\" one\",\"outcome\":\"PASS\"}]", "name");
        bad.put(",\"part_count\":1,\"parts\":[{\"variant\":\"-x\",\"outcome\":\"PASS\"}]", "variant");
        return bad;
    }

    private static void assertBadField(String manifest, String field) {
        IngestFormatException refused = ManifestText.refusal(manifest);
        assertThat(refused.problem()).as(field).isEqualTo(IngestProblem.BAD_FIELD);
        assertThat(refused.field()).contains(field);
    }

    /** A manifest without an end: the header, then the line that {@code lines} gives for 0, 1, 2 and so on. */
    private static final class Generated extends InputStream {

        private final IntFunction<String> lines;
        private byte[] current = ManifestText.HEADER.getBytes(StandardCharsets.UTF_8);
        private int pos;
        private int index;

        Generated(IntFunction<String> lines) {
            this.lines = lines;
        }

        @Override
        public int read() {
            if (pos >= current.length) {
                current = lines.apply(index++).getBytes(StandardCharsets.UTF_8);
                pos = 0;
            }
            return current[pos++] & 0xff;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1098")
    @Test
    void junitXmlReaderCoversOutcomePrecedenceRetriesInvalidEncodingAndHelperBoundaries() throws IOException {
        // Outcome precedence: skipped < failure < error, plus reverse order error then failure, plus duplicate messages/retries.
        String xml = "<testsuite name=\"s\">"
                + "<testcase classname=\"A\" name=\"escalates\" time=\"1,234.567\" file=\"" + "p".repeat(1001) + "\">"
                + "<skipped message=\"skip-msg\"/><failure message=\"fail-1\"/><failure message=\"fail-2\"/>"
                + "<error message=\"err-1\"/><rerunFailure message=\"retry-1\"/><rerunError message=\"retry-2\"/>"
                + "</testcase>"
                + "<testcase classname=\"A\" name=\"staysError\" time=\"-0.1\">"
                + "<error message=\"err-first\"/><failure message=\"fail-later\"/>"
                + "</testcase>"
                + "<testcase classname=\"A\" name=\"A\">"
                + "<failure>\n  \n</failure>"
                + "</testcase>"
                + "<testcase classname=\"A\" name=\"A sub\" time=\"not-a-number\"/>"
                + "<testcase name=\"noClass\" time=\"99999999999999999999\"/>"
                + "<testcase name=\"tooLongTime\" time=\"" + "1".repeat(41) + "\"/>"
                + "</testsuite>";
        List<XmlCase> cases = new ArrayList<>();
        assertThat(JUnitXmlReader.read(utf8(xml), cases::add)).isEqualTo(6);
        assertThat(cases.getFirst().outcome()).isEqualTo(TestOutcome.ERROR);
        assertThat(cases.getFirst().durationMs()).isEqualTo(1_234_567L);
        assertThat(cases.getFirst().failedAttempts()).isEqualTo(2);
        assertThat(cases.getFirst().message()).isEqualTo("skip-msg");
        assertThat(cases.get(1).outcome()).isEqualTo(TestOutcome.ERROR);
        assertThat(cases.get(1).durationMs()).isNull();
        assertThat(cases.get(2).name()).isEqualTo("A");
        assertThat(cases.get(2).message()).isNull();
        assertThat(cases.get(3).name()).isEqualTo("A sub");
        assertThat(cases.get(3).durationMs()).isNull();
        assertThat(cases.get(4).name()).isEqualTo("noClass");
        assertThat(cases.get(4).durationMs()).isNull();
        assertThat(cases.get(5).durationMs()).isNull();

        // Missing or blank testcase name -> BAD_FIELD.
        assertThatThrownBy(() -> JUnitXmlReader.read(utf8("<testsuite><testcase classname=\"A\"/></testsuite>"), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD));
        assertThatThrownBy(() -> JUnitXmlReader.read(utf8("<testsuite><testcase name=\"   \"/></testsuite>"), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD));

        // Malformed UTF-8 bytes in XML -> BAD_ENCODING.
        byte[] badUtf8Xml = new byte[] { '<', 't', 'e', 's', 't', 's', 'u', 'i', 't', 'e', '>', (byte) 0xFF, (byte) 0xFE };
        assertThatThrownBy(() -> JUnitXmlReader.read(new ByteArrayInputStream(badUtf8Xml), _ -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_ENCODING));

        // Underlying stream throwing IngestFormatException is unwrapped verbatim by refusal().
        try (InputStream throwingIngest = new InputStream() {
            @Override
            public int read() {
                throw new IngestFormatException(IngestProblem.EXPANDS_TOO_MUCH, 7);
            }
        }) {
            assertThatThrownBy(() -> JUnitXmlReader.read(throwingIngest, _ -> { }))
                    .isInstanceOfSatisfying(IngestFormatException.class,
                            e -> assertThat(e.problem()).isEqualTo(IngestProblem.EXPANDS_TOO_MUCH));
        }

        // Static helper edge cases + entity reference + failing-on-create IOException + wrapped IngestFormatException.
        assertThat(JUnitXmlReader.firstLine("  \n\t\n")).isNull();
        assertThat(JUnitXmlReader.millis("   ")).isNull();
        assertThatThrownBy(() -> JUnitXmlReader.read(
                utf8("<testsuite><testcase classname='a' name='b'>&custom;</testcase></testsuite>"), _ -> {
                }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.MALFORMED_XML));
        try (InputStream failingOnCreate = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("simulated read failure");
            }
        }) {
            assertThatThrownBy(() -> JUnitXmlReader.read(failingOnCreate, _ -> {
            }))
                    .isInstanceOfSatisfying(IngestFormatException.class,
                            e -> assertThat(e.problem()).isEqualTo(IngestProblem.MALFORMED_XML));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1100")
    @Test
    void testFileInputCoversSizeBoundsBadGzipBomWhitespaceSkipAndCappedReads() throws Exception {
        assertThatThrownBy(() -> TestFileInput.open(utf8("{}"), -1))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_LARGE));
        assertThatThrownBy(() -> TestFileInput.open(utf8("{}"), IngestLimits.MAX_FILE_BYTES + 1))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_LARGE));

        // Damaged gzip magic header -> UNKNOWN_SYNTAX.
        byte[] damagedGzip = new byte[] { 0x1f, (byte) 0x8b, 0x00, 0x00 };
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(damagedGzip), damagedGzip.length))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));

        // Starts with 0x1f but second byte is not 0x8b -> not gzip -> UNKNOWN_SYNTAX.
        byte[] notGzip = new byte[] { 0x1f, 0x00 };
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(notGzip), notGzip.length))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));

        // UTF-8 BOM + whitespace (\t, \r, \n, space) before XML -> JUNIT_XML.
        byte[] bomXml = "\uFEFF \t\r\n<testsuite/>".getBytes(StandardCharsets.UTF_8);
        try (TestFileInput.Opened opened = TestFileInput.open(new ByteArrayInputStream(bomXml), bomXml.length)) {
            assertThat(opened.syntax()).isEqualTo(TestFileSyntax.JUNIT_XML);
        }

        // Partial BOM prefixes (0xEF 0x00 and 0xEF 0xBB 0x00) -> UNKNOWN_SYNTAX.
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(new byte[] { (byte) 0xEF, 0x00 }), 2))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(new byte[] { (byte) 0xEF, (byte) 0xBB, 0x00 }), 3))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));

        // > PEEK_BYTES (4096) leading spaces -> UNKNOWN_SYNTAX.
        byte[] tooMuchWhitespace = (" ".repeat(4100) + "<testsuite/>").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> TestFileInput.open(new ByteArrayInputStream(tooMuchWhitespace), tooMuchWhitespace.length))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.UNKNOWN_SYNTAX));

        // Gzip stream wraps GZIPInputStream directly in Capped -> single-byte read(), skip(), and EOF (-1) all execute Capped methods.
        byte[] gzBytes;
        try (var baos = new java.io.ByteArrayOutputStream();
                var gzos = new java.util.zip.GZIPOutputStream(baos)) {
            gzos.write("<testsuite/>".getBytes(StandardCharsets.UTF_8));
            gzos.finish();
            gzBytes = baos.toByteArray();
        }
        try (TestFileInput.Opened opened = TestFileInput.open(new ByteArrayInputStream(gzBytes), gzBytes.length)) {
            assertThat(opened.syntax()).isEqualTo(TestFileSyntax.JUNIT_XML);
            assertThat(opened.content().read()).isEqualTo('<');
            assertThat(opened.content().skip(2)).isEqualTo(2L);
            int drained = 0;
            while (opened.content().read() != -1) {
                drained++;
            }
            assertThat(drained).isPositive();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1099")
    @Test
    void xmlCaseMergerHandlesOutcomeRankingDurationSaturationAndMaxCasesLimit() {
        XmlCaseMerger merger = new XmlCaseMerger();
        merger.add(attempt(TestOutcome.SKIP, 0, Long.MAX_VALUE - 5, "s", 1));
        merger.add(attempt(TestOutcome.FAIL, 1, 100L, "f1", 2));
        merger.add(attempt(TestOutcome.FAIL, 1, 10L, "f2", 3));
        merger.add(attempt(TestOutcome.ERROR, 0, 10L, "e1", 4));
        merger.add(attempt(TestOutcome.SKIP, 0, 10L, "s2", 5));

        ResultLine folded = merger.results().getFirst();
        assertThat(folded.result())
                .isEqualTo(TestCaseResult.single(null, TestOutcome.ERROR, false, 7, Long.MAX_VALUE, "e1"));
        assertThat(folded.line()).isEqualTo(1);

        // MAX_CASES names are taken, one more is not; a known name still is. A number more than MAX_CASES is not taken either.
        XmlCaseMerger full = new XmlCaseMerger();
        for (int i = 1; i <= IngestLimits.MAX_CASES; i++) {
            full.add(passed("k" + i, "SHOP-TC-UNIT-%06d".formatted(i)));
        }
        full.add(passed("k1", "SHOP-TC-UNIT-000001"));
        for (XmlCase overflow : List.of(passed("overflow", "SHOP-TC-UNIT-000001"), passed("k1", "SHOP-TC-UNIT-999999"))) {
            assertThatThrownBy(() -> full.add(overflow))
                    .isInstanceOfSatisfying(IngestFormatException.class,
                            e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_MANY_CASES));
        }
    }

    private static XmlCase attempt(TestOutcome outcome, int failedAttempts, long durationMs, String message, long line) {
        return new XmlCase("pkg.S.t1()", List.of(ManifestText.CASE), outcome, failedAttempts, durationMs, message, line);
    }

    private static XmlCase passed(String name, String caseId) {
        return new XmlCase(name, List.of(caseId), TestOutcome.PASS, 0, 1L, null, 1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1101")
    @Test
    void testIngestPropertiesValidatesEveryBoundaryAndProvidesDefaults() {
        TestIngestProperties defs = TestIngestProperties.defaults();
        assertThat(defs.budgetBytes()).isEqualTo(DataSize.ofGigabytes(2));
        assertThat(defs.shardRows()).isEqualTo(10_000);

        DataSize one = DataSize.ofBytes(1);
        Duration zero = Duration.ZERO;
        Duration oneHour = Duration.ofHours(1);
        assertThatThrownBy(() -> new TestIngestProperties(DataSize.ofBytes(0), zero, oneHour, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, Duration.ofSeconds(-1), oneHour, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, zero, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 0, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 1, 100_001))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ledger.tests.ingest: every limit must be positive");
    }
}
