// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.application.tests.ingest.TestNdjsonReader;

/**
 * The merger takes a file exactly when the server reader takes it: the same bundle of files goes through both, and a file
 * that one refuses the other refuses too (the merger names the line), while a file the server takes merges cleanly.
 */
class NdjsonReaderParityTest {

    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\"}\n";
    private static final String CASE_START = "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":";
    private static final String RESULT_START = "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":";

    @TempDir
    Path tmp;

    /** A file of the bundle: its bytes, whether it is a manifest (else results), and whether the server takes it. */
    record Sample(String name, byte[] bytes, boolean manifest, boolean accepted) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Sample> bundle() {
        String longTitle = "t".repeat(ManifestFormat.MAX_TITLE_CHARS + 1);
        String longPath = "p/".repeat(ManifestFormat.MAX_PATH_CHARS / 2 + 1);
        String manyTags = String.join(",", Collections.nCopies(ManifestFormat.MAX_TAG_COUNT + 1, "\"t\""));
        String emoji = "\uD83D\uDE00";
        String wideCodePointTags = java.util.stream.Stream.of("a", "b", "c", "d", "e")
                .map(letter -> "\"" + emoji.repeat(100) + letter + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        String overCodePointTags = java.util.stream.Stream.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9")
                .map(digit -> "\"" + "a".repeat(99) + digit + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        return Stream.of(
                // taken by both
                manifest("a plain case", true, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"framework\":\"junit5\","
                        + "\"path\":\"src/A.java\",\"tags\":[\"fast\"],\"priority\":\"P1\",\"disabled\":true")),
                manifest("a ledger ID in the QA prose", true, caseLine("\"a.b()\",\"title\":\"Covers ACME-S-0001\",\"purpose\":\"p\"")),
                manifest("unknown fields with a long integer, a fraction and a nested project field", true, caseLine(
                        "\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"x\":123456789012345678901234567890,\"y\":-1.5e+2,"
                                + "\"z\":{\"project_id\":\"P\",\"list\":[[[1]]]}")),
                bytes("a BOM and CRLF line ends", true, true, "\uFEFF" + HEADER.replace("\n", "\r\n")
                        + caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\"").replace("\n", "\r\n")),
                results("a plain result", true, RESULT_START + "\"a.b()\",\"outcome\":\"FAIL\",\"attempts\":2,\"duration_ms\":5,"
                        + "\"message\":\"m\"}\n"),
                manifest("a title with trailing NBSP", true, caseLine("\"a.b()\",\"title\":\"Adds item\\u00a0\",\"purpose\":\"p\"")),
                manifest("emoji tags of 509 code points (1009 UTF-16 code units)", true,
                        caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"tags\":[" + wideCodePointTags + "]")),
                results("a blank case_id next to a test_ref", true, RESULT_START + "\"a.b()\",\"case_id\":\" \",\"outcome\":\"PASS\"}\n"),
                // refused by both
                manifest("a number for a string field", false, caseLine("123456789012345678901234567890,\"title\":\"t\",\"purpose\":\"p\"")),
                manifest("a number for the title", false, caseLine("\"a.b()\",\"title\":99999999999999999999,\"purpose\":\"p\"")),
                bytes("a leading zero", true, false, HEADER + "{\"format_version\":02,\"kind\":\"case\",\"case_kind\":\"UNIT\","
                        + "\"test_ref\":\"a.b()\",\"title\":\"t\",\"purpose\":\"p\"}\n"),
                manifest("a signed unicode escape", false, caseLine("\"k\\u+041\",\"title\":\"t\",\"purpose\":\"p\"")),
                manifest("a short unicode escape", false, caseLine("\"k\\u12\",\"title\":\"t\",\"purpose\":\"p\"")),
                manifest("a unicode escape that is not hexadecimal", false, caseLine("\"k\\u12GZ\",\"title\":\"t\",\"purpose\":\"p\"")),
                manifest("a lone surrogate escape in the test_ref", false, caseLine("\"k\\uD800\",\"title\":\"t\",\"purpose\":\"p\"")),
                bytes("a vertical tab between tokens", true, false, HEADER + "{\"format_version\":2,\u000B\"kind\":\"case\","
                        + "\"case_kind\":\"UNIT\",\"test_ref\":\"a.b()\",\"title\":\"t\",\"purpose\":\"p\"}\n"),
                bytes("two objects split by a lone CR", true, false, HEADER
                        + caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\"").replace("\n", "\r")
                        + caseLine("\"c.d()\",\"title\":\"t\",\"purpose\":\"p\"")),
                malformedUtf8(),
                manifest("a title longer than the limit", false, caseLine("\"a.b()\",\"title\":\"" + longTitle + "\",\"purpose\":\"p\"")),
                manifest("a line break in the title", false, caseLine("\"a.b()\",\"title\":\"a\\nb\",\"purpose\":\"p\"")),
                manifest("a blank title", false, caseLine("\"a.b()\",\"title\":\"  \",\"purpose\":\"p\"")),
                manifest("a control character in the purpose", false, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\\u0007\"")),
                manifest("a path longer than the limit", false, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"path\":\""
                        + longPath + "\"")),
                bytes("one test_ref twice in a file", true, false, HEADER + caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\"")
                        + caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\"")),
                manifest("more tags than the limit", false, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"tags\":[" + manyTags + "]")),
                manifest("a blank tag", false, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"tags\":[\" \"]")),
                manifest("joined tags of 1009 code points", false,
                        caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"tags\":[" + overCodePointTags + "]")),
                bytes("a tool that is not a string", true, false, "{\"format_version\":2,\"kind\":\"header\",\"tool\":5}\n"),
                bytes("a tool longer than the limit", true, false, "{\"format_version\":2,\"kind\":\"header\",\"tool\":\""
                        + "x".repeat(ManifestFormat.MAX_TOOL_CHARS + 1) + "\"}\n"),
                manifest("an integer of sixty digits", false, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"x\":"
                        + "1".repeat(60))),
                manifest("nesting deeper than the limit", false, caseLine("\"a.b()\",\"title\":\"t\",\"purpose\":\"p\",\"x\":"
                        + "[".repeat(20) + "]".repeat(20))),
                results("a result with a test_ref and a case_id", false, RESULT_START + "\"a.b()\",\"case_id\":\"P-TC-UNIT-0001\","
                        + "\"outcome\":\"PASS\"}\n"),
                results("an outcome token longer than the limit", false, RESULT_START + "\"a.b()\",\"outcome\":\"PASSPASSPASSPASSX\"}\n"),
                results("attempts as a long integer", false, RESULT_START + "\"a.b()\",\"outcome\":\"PASS\",\"attempts\":"
                        + "9".repeat(25) + "}\n"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bundle")
    @DisplayName("The merger and the server reader take and refuse the same files")
    void mergerAndServerReaderAgree(Sample sample) throws Exception {
        Throwable server = catchThrowable(() -> TestNdjsonReader.read(new ByteArrayInputStream(sample.bytes()), record -> { }));
        assertThat(server).as("server reader on %s", sample).satisfies(thrown -> {
            if (sample.accepted()) {
                assertThat(thrown).isNull();
            } else {
                assertThat(thrown).isNotNull();
            }
        });

        Path input = Files.write(tmp.resolve("input.ndjson"), sample.bytes());
        Path out = tmp.resolve("out.ndjson");
        Throwable merger = catchThrowable(() -> {
            if (sample.manifest()) {
                VeridgerNdjsonMerger.mergeManifests(List.of(input), out.toString(), "t", ManifestFormat.DEFAULT_TOOL_VERSION);
            } else {
                VeridgerNdjsonMerger.mergeResults(List.of(input), out.toString(), "t", ManifestFormat.DEFAULT_TOOL_VERSION);
            }
        });
        if (sample.accepted()) {
            assertThat(merger).as("merger on %s", sample).isNull();
            assertThat(catchThrowable(() -> TestNdjsonReader.read(new ByteArrayInputStream(Files.readAllBytes(out)),
                    record -> { }))).as("server reader on the merged %s", sample).isNull();
        } else {
            assertThat(merger).as("merger on %s", sample).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("line ");
        }
    }

    private static String caseLine(String afterTestRef) {
        return CASE_START + afterTestRef + "}\n";
    }

    private static Sample manifest(String name, boolean accepted, String caseLines) {
        return bytes(name, true, accepted, HEADER + caseLines);
    }

    private static Sample results(String name, boolean accepted, String resultLines) {
        return bytes(name, false, accepted, HEADER + resultLines);
    }

    private static Sample bytes(String name, boolean manifest, boolean accepted, String text) {
        return new Sample(name, text.getBytes(StandardCharsets.UTF_8), manifest, accepted);
    }

    private static Sample malformedUtf8() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(HEADER.getBytes(StandardCharsets.UTF_8));
        out.writeBytes((CASE_START + "\"a.b()\",\"title\":\"").getBytes(StandardCharsets.UTF_8));
        out.write(0xC3);
        out.write(0x28);
        out.writeBytes("\",\"purpose\":\"p\"}\n".getBytes(StandardCharsets.UTF_8));
        return new Sample("malformed UTF-8 in the title", out.toByteArray(), true, false);
    }
}
