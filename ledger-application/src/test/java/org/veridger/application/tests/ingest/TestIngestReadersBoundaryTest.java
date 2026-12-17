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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.application.tests.ingest.JUnitXmlReader.XmlCase;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseKey;

class TestIngestReadersBoundaryTest {

    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"runner\"}\n";

    private static InputStream utf8(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void testNdjsonReaderEnforcesHeaderLimitsFieldTypesTagsEncodingAndLineBounds() throws Exception {
        // Empty / whitespace-only stream -> NO_HEADER.
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8("   \n\t\n"), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.NO_HEADER));

        // File without trailing newline reads cleanly and exercises Lines.eof == true.
        List<TestRecord> noTrailingNl = new ArrayList<>();
        String noNlBody = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"   \",\"extra_float\":1.5,\"extra_int\":42,\"extra_null\":null}\n"
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.t1()\",\"title\":\"Adds item\",\"purpose\":\"Verifies add\",\"priority\":\"P1\",\"disabled\":false}\n"
                + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.A.t1()\",\"outcome\":\"PASS\",\"flaky\":true}";
        assertThat(TestNdjsonReader.read(utf8(noNlBody), noTrailingNl::add)).isEqualTo(2);
        ResultLine flakyDefault = (ResultLine) noTrailingNl.getLast();
        assertThat(flakyDefault.flaky()).isTrue();
        assertThat(flakyDefault.attempts()).isEqualTo(2);

        // Non-BOM 0xEF bytes fail JSON parsing cleanly.
        byte[] efNotBom = new byte[] { (byte) 0xEF, (byte) 0x80, (byte) 0x80 };
        assertThatThrownBy(() -> TestNdjsonReader.read(new ByteArrayInputStream(efNotBom), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_JSON));
        byte[] efBbNotBf = new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xB1 };
        assertThatThrownBy(() -> TestNdjsonReader.read(new ByteArrayInputStream(efBbNotBf), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_JSON));

        // Invalid field values and types: outcome, attempts, duration, case_kind, title, purpose, priority, tags, tool length, wrong types.
        String validCasePrefix = "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a.b\",\"title\":\"T\",\"purpose\":\"P\",";
        List<String> badLines = List.of(
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"BOGUS\"}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"attempts\":0}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"flaky\":true,\"attempts\":1}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"attempts\":101}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"duration_ms\":-1}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"duration_ms\":\"10\"}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"duration_ms\":1.5}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"a.b\",\"outcome\":\"PASS\",\"flaky\":\"yes\"}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"case\",\"test_ref\":\"a.b\",\"title\":\"T\",\"purpose\":\"P\"}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a.b\",\"purpose\":\"P\"}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"a.b\",\"title\":\"T\"}\n",
                HEADER + validCasePrefix + "\"priority\":\"P9\"}\n",
                HEADER + validCasePrefix + "\"tags\":\"not-array\"}\n",
                HEADER + validCasePrefix + "\"tags\":[123]}\n",
                HEADER + validCasePrefix + "\"tags\":[\"   \"]}\n",
                HEADER + validCasePrefix + "\"tags\":[\"ACME-I-0001\"]}\n",
                HEADER + validCasePrefix + "\"framework\":123}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"   \"}\n",
                HEADER + "{\"format_version\":2,\"kind\":\"12345678901234567\"}\n",
                "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"" + "x".repeat(101) + "\"}\n");
        for (String payload : badLines) {
            assertThatThrownBy(() -> TestNdjsonReader.read(utf8(payload), r -> { }))
                    .as("payload: %s", payload)
                    .isInstanceOfSatisfying(IngestFormatException.class,
                            e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD));
        }

        // Malformed case_id on result line -> BAD_KEY.
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8(
                HEADER + "{\"format_version\":2,\"kind\":\"result\",\"case_id\":\"BAD-ID\",\"outcome\":\"PASS\"}\n"), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_KEY));

        // > 100 tags rejected.
        StringBuilder manyTags = new StringBuilder(HEADER)
                .append(validCasePrefix).append("\"tags\":[");
        for (int i = 0; i < 101; i++) {
            if (i > 0) {
                manyTags.append(',');
            }
            manyTags.append("\"t").append(i).append('"');
        }
        manyTags.append("]}\n");
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8(manyTags.toString()), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD));

        // Broken JSON syntax -> BAD_JSON.
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8("{broken\n"), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_JSON));

        // Line exceeding MAX_LINE_BYTES -> LINE_TOO_LONG.
        String oversizedLine = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\""
                + "a".repeat(IngestLimits.MAX_LINE_BYTES) + "\"}\n";
        assertThatThrownBy(() -> TestNdjsonReader.read(utf8(oversizedLine), r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.LINE_TOO_LONG));

        // Exceeding MAX_CASES -> TOO_MANY_CASES (streamed without large memory allocation).
        InputStream tooManyCases = new InputStream() {
            private final byte[] headerBytes = HEADER.getBytes(StandardCharsets.UTF_8);
            private byte[] current = headerBytes;
            private int pos;
            private int index;

            @Override
            public int read() {
                if (pos >= current.length) {
                    if (index > IngestLimits.MAX_CASES) {
                        return -1;
                    }
                    String line = "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"k" + (index++) + "\",\"outcome\":\"PASS\"}\n";
                    current = line.getBytes(StandardCharsets.UTF_8);
                    pos = 0;
                }
                return current[pos++] & 0xff;
            }
        };
        assertThatThrownBy(() -> TestNdjsonReader.read(tooManyCases, r -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_MANY_CASES));
    }

    @Test
    void junitXmlReaderCoversOutcomePrecedenceRetriesInvalidEncodingAndHelperBoundaries() {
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
        assertThat(cases.get(0).outcome()).isEqualTo(TestOutcome.ERROR);
        assertThat(cases.get(0).durationMs()).isEqualTo(1_234_567L);
        assertThat(cases.get(0).file()).isNull();
        assertThat(cases.get(0).failedAttempts()).isEqualTo(2);
        assertThat(cases.get(0).message()).isEqualTo("skip-msg");
        assertThat(cases.get(1).outcome()).isEqualTo(TestOutcome.ERROR);
        assertThat(cases.get(1).durationMs()).isNull();
        assertThat(cases.get(2).key().value()).isEqualTo("A");
        assertThat(cases.get(2).message()).isNull();
        assertThat(cases.get(3).key().value()).isEqualTo("A sub");
        assertThat(cases.get(3).durationMs()).isNull();
        assertThat(cases.get(4).key().value()).isEqualTo("noClass");
        assertThat(cases.get(4).durationMs()).isNull();
        assertThat(cases.get(5).durationMs()).isNull();

        // Missing or blank testcase name -> BAD_FIELD.
        assertThatThrownBy(() -> JUnitXmlReader.read(utf8("<testsuite><testcase classname=\"A\"/></testsuite>"), c -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD));
        assertThatThrownBy(() -> JUnitXmlReader.read(utf8("<testsuite><testcase name=\"   \"/></testsuite>"), c -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD));

        // Malformed UTF-8 bytes in XML -> BAD_ENCODING.
        byte[] badUtf8Xml = new byte[] { '<', 't', 'e', 's', 't', 's', 'u', 'i', 't', 'e', '>', (byte) 0xFF, (byte) 0xFE };
        assertThatThrownBy(() -> JUnitXmlReader.read(new ByteArrayInputStream(badUtf8Xml), c -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.BAD_ENCODING));

        // Underlying stream throwing IngestFormatException is unwrapped verbatim by refusal().
        InputStream throwingIngest = new InputStream() {
            @Override
            public int read() {
                throw new IngestFormatException(IngestProblem.EXPANDS_TOO_MUCH, 7);
            }
        };
        assertThatThrownBy(() -> JUnitXmlReader.read(throwingIngest, c -> { }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.EXPANDS_TOO_MUCH));

        // Static helper edge cases + entity reference + failing-on-create IOException + wrapped IngestFormatException.
        assertThat(JUnitXmlReader.firstLine("  \n\t\n")).isNull();
        assertThat(JUnitXmlReader.clipped("   ", 10)).isNull();
        assertThat(JUnitXmlReader.clipped("abcdef", 3)).isEqualTo("abc");
        assertThat(JUnitXmlReader.millis("   ")).isNull();
        assertThatThrownBy(() -> JUnitXmlReader.read(
                utf8("<testsuite><testcase classname='a' name='b'>&custom;</testcase></testsuite>"), c -> {
                }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.MALFORMED_XML));
        InputStream failingOnCreate = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("simulated read failure");
            }
        };
        assertThatThrownBy(() -> JUnitXmlReader.read(failingOnCreate, c -> {
        }))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.MALFORMED_XML));
    }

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
            while (opened.content().read() != -1) {
                // drain to EOF to cover read() == -1 branch
            }
        }
    }

    @Test
    void xmlCaseMergerHandlesOutcomeRankingDurationSaturationAndMaxCasesLimit() {
        XmlCaseMerger merger = new XmlCaseMerger();
        TestCaseKey k1 = TestCaseKey.of("pkg.S.t1()", "key");
        merger.add(new XmlCase(k1, "t1", null, TestOutcome.SKIP, 0, Long.MAX_VALUE - 5, "s", 1));
        merger.add(new XmlCase(k1, "t1", null, TestOutcome.FAIL, 1, 100L, "f1", 2));
        merger.add(new XmlCase(k1, "t1", null, TestOutcome.FAIL, 1, 10L, "f2", 3));
        merger.add(new XmlCase(k1, "t1", null, TestOutcome.ERROR, 0, 10L, "e1", 4));
        merger.add(new XmlCase(k1, "t1", null, TestOutcome.SKIP, 0, 10L, "s2", 5));

        ResultLine folded = merger.results().getFirst();
        assertThat(folded.outcome()).isEqualTo(TestOutcome.ERROR);
        assertThat(folded.durationMs()).isEqualTo(Long.MAX_VALUE);
        assertThat(folded.message()).isEqualTo("e1");

        // Adding MAX_CASES + 1 distinct keys throws TOO_MANY_CASES.
        XmlCaseMerger full = new XmlCaseMerger();
        for (int i = 0; i < IngestLimits.MAX_CASES; i++) {
            full.add(new XmlCase(TestCaseKey.of("k" + i, "key"), "n", null, TestOutcome.PASS, 0, 1L, null, i + 1L));
        }
        XmlCase overflow = new XmlCase(TestCaseKey.of("overflow", "key"), "n", null, TestOutcome.PASS, 0, 1L, null, 1L);
        assertThatThrownBy(() -> full.add(overflow))
                .isInstanceOfSatisfying(IngestFormatException.class,
                        e -> assertThat(e.problem()).isEqualTo(IngestProblem.TOO_MANY_CASES));
    }

    @Test
    void testIngestPropertiesValidatesEveryBoundaryAndProvidesDefaults() {
        TestIngestProperties defs = TestIngestProperties.defaults();
        assertThat(defs.budgetBytes()).isEqualTo(DataSize.ofGigabytes(2));
        assertThat(defs.shardRows()).isEqualTo(10_000);

        DataSize one = DataSize.ofBytes(1);
        Duration zero = Duration.ZERO;
        Duration oneHour = Duration.ofHours(1);
        assertThatThrownBy(() -> new TestIngestProperties(DataSize.ofBytes(0), zero, oneHour, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestIngestProperties(one, Duration.ofSeconds(-1), oneHour, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, zero, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestIngestProperties(one, zero, oneHour, 1, 1, 100_001))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
