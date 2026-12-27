// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import tools.jackson.databind.JsonNode;

/**
 * The merger takes a file exactly when the server reader takes it: the same bundle of files goes through both, and a file
 * that one refuses the other refuses too, while a file the server takes merges cleanly.
 */
@VeridgerKind("UNIT")
class NdjsonReaderParityTest {

    private static final String TEST = "{\"format_version\":3,\"kind\":\"test\",\"case_kind\":\"UNIT\",";
    private static final String RESULT = "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"SHOP-TC-UNIT-0001\",";

    @TempDir
    Path tmp;

    /** A file of the bundle: its bytes, whether it is a manifest (else results), and whether the server takes it. */
    record Sample(String name, byte[] bytes, boolean manifest, boolean accepted) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Sample> tests() {
        String numbers = IntStream.rangeClosed(1, ManifestFormat.MAX_CASE_IDS + 1).mapToObj("\"SHOP-TC-UNIT-%04d\""::formatted)
                .collect(Collectors.joining(","));
        return Stream.of(
                test("a plain test", true, "\"name\":\"a\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"],\"framework\":\"junit5\","
                        + "\"path\":\"src/A.java\",\"disabled\":true"),
                test("no field for the numbers", true, "\"name\":\"a\""),
                test("unknown fields with a long integer, a fraction and a nested project field", true, "\"name\":\"a\","
                        + "\"x\":123456789012345678901234567890,\"y\":-1.5e+2,\"z\":{\"project_id\":\"P\",\"list\":[[[1]]]}"),
                test("a framework that is free text", true, "\"name\":\"a\",\"framework\":\"JUnit 5 (Jupiter)\""),
                file("a BOM and CRLF line ends", true, true,
                        "\uFEFF" + (ManifestFiles.HEADER + TEST + "\"name\":\"a\"}\n").replace("\n", "\r\n")),
                test("no name", false, "\"case_ids\":[]"),
                test("an empty name", false, "\"name\":\"\""),
                test("a name that is not cleaned", false, "\"name\":\" a\""),
                test("a name with a control character", false, "\"name\":\"a\\u0007\""),
                test("a name longer than the limit", false, "\"name\":\"" + "x".repeat(ManifestFormat.MAX_NAME_BYTES + 1) + "\""),
                test("a number for the name", false, "\"name\":5"),
                test("a kind in lower case", false, "\"name\":\"a\"", TEST.replace("UNIT", "unit")),
                test("more numbers than the limit", false, "\"name\":\"a\",\"case_ids\":[" + numbers + "]"),
                test("a number of another kind", false, "\"name\":\"a\",\"case_ids\":[\"SHOP-TC-INT-0001\"]"),
                test("one number twice", false, "\"name\":\"a\",\"case_ids\":[\"SHOP-TC-UNIT-0001\",\"SHOP-TC-UNIT-0001\"]"),
                test("a flag that is a text", false, "\"name\":\"a\",\"disabled\":\"true\""),
                test("a framework longer than the limit", false, "\"name\":\"a\",\"framework\":\""
                        + "x".repeat(ManifestFormat.MAX_FRAMEWORK_CHARS + 1) + "\""),
                test("a path longer than the limit", false, "\"name\":\"a\",\"path\":\""
                        + "p".repeat(ManifestFormat.MAX_PATH_CHARS + 1) + "\""),
                test("a path with a line break", false, "\"name\":\"a\",\"path\":\"a\\nb\""),
                test("an integer of sixty digits", false, "\"name\":\"a\",\"x\":" + "1".repeat(60)),
                test("a fraction of forty digits", true, "\"name\":\"a\",\"x\":-0." + "1".repeat(39)),
                test("a fraction of forty-one digits", false, "\"name\":\"a\",\"x\":0." + "1".repeat(40)),
                test("an exponent within forty digits", true, "\"name\":\"a\",\"x\":1." + "1".repeat(37) + "e-10"),
                test("an exponent beyond forty digits", false, "\"name\":\"a\",\"x\":1." + "1".repeat(37) + "e-100"),
                test("a path with other separators and a leading dot", true, "\"name\":\"a\",\"path\":\"./src\\\\A.java\""),
                test("a path and a framework that name a ledger ID", true,
                        "\"name\":\"a\",\"path\":\"src/test_ACME-I-0001.java\",\"framework\":\"ACME-I-0001\""),
                test("nesting deeper than the limit", false, "\"name\":\"a\",\"x\":" + "[".repeat(20) + "]".repeat(20)),
                test("a lone surrogate escape", false, "\"name\":\"k\\uD800\""),
                test("a signed unicode escape", false, "\"name\":\"k\\u+041\""),
                file("one name twice", true, false,
                        ManifestFiles.HEADER + TEST + "\"name\":\"a\"}\n" + TEST + "\"name\":\"a\"}\n"),
                file("one number on two tests", true, false, ManifestFiles.HEADER
                        + TEST + "\"name\":\"a\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"]}\n"
                        + TEST + "\"name\":\"b\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"]}\n"),
                file("more numbers on all tests than a file may link", true, false, ManifestFiles.HEADER + tooManyNumbers()),
                file("a vertical tab between tokens", true, false,
                        ManifestFiles.HEADER + TEST.replace(",\"kind\"", ",\u000B\"kind\"") + "\"name\":\"a\"}\n"),
                file("two objects split by a lone CR", true, false,
                        ManifestFiles.HEADER + TEST + "\"name\":\"a\"}\r" + TEST + "\"name\":\"b\"}\n"),
                malformedUtf8());
    }

    /** Tests that each link as many numbers as a test may, with one number more in all than a file may link. */
    private static String tooManyNumbers() {
        int tests = ManifestFormat.MAX_TESTS / ManifestFormat.MAX_CASE_IDS;
        return IntStream.rangeClosed(0, tests).mapToObj(test -> TEST + "\"name\":\"%d\",\"case_ids\":[%s]}\n".formatted(test,
                IntStream.rangeClosed(1, test == tests ? 1 : ManifestFormat.MAX_CASE_IDS)
                        .mapToObj(n -> "\"SHOP-TC-UNIT-%04d\"".formatted(test * ManifestFormat.MAX_CASE_IDS + n))
                        .collect(Collectors.joining(",")))).collect(Collectors.joining());
    }

    static Stream<Sample> headers() {
        return Stream.of(
                header("a header with every field", true, ",\"suite\":\"web\",\"variant\":\"x\",\"tool\":\"t\",\"tool_version\":\"1\""),
                header("no suite", false, ",\"tool\":\"t\""),
                header("an empty suite", false, ",\"suite\":\"\""),
                header("a suite with a space at an edge", false, ",\"suite\":\" web\""),
                header("a variant of another form", false, ",\"suite\":\"web\",\"variant\":\"a/b\""),
                header("a tool that is not a string", false, ",\"suite\":\"web\",\"tool\":5"),
                header("a tool longer than the limit", false, ",\"suite\":\"web\",\"tool\":\""
                        + "x".repeat(ManifestFormat.MAX_TOOL_CHARS + 1) + "\""),
                header("a tool with a control character", false, ",\"suite\":\"web\",\"tool\":\"t\\u0007\""),
                file("version 2", true, false, "{\"format_version\":2,\"kind\":\"header\",\"suite\":\"web\"}\n"),
                file("a version that is a text", true, false, "{\"format_version\":\"3\",\"kind\":\"header\",\"suite\":\"web\"}\n"),
                file("no version", true, false, "{\"kind\":\"header\",\"suite\":\"web\"}\n"),
                file("a line of an unknown kind", true, false, ManifestFiles.HEADER + "{\"format_version\":3,\"kind\":\"case\"}\n"));
    }

    static Stream<Sample> results() {
        String parts = IntStream.rangeClosed(0, ManifestFormat.MAX_PARTS).mapToObj("{\"name\":\"%d\",\"outcome\":\"PASS\"}"::formatted)
                .collect(Collectors.joining(","));
        return Stream.of(
                result("a plain result", true, "\"outcome\":\"FAIL\",\"attempts\":2,\"duration_ms\":5,\"message\":\"m\""),
                result("a message of several lines", true, "\"outcome\":\"FAIL\",\"message\":\"first\\nsecond\""),
                result("a message with terminal colors", true,
                        "\"outcome\":\"FAIL\",\"message\":\"\\u001b[31mred\\u001b[0m\""),
                result("a message with a character that cannot be stored", true,
                        "\"outcome\":\"FAIL\",\"message\":\"a\\u0000b\""),
                result("a blank message", true, "\"outcome\":\"FAIL\",\"message\":\" \\n\""),
                result("messages longer than the limits, with a ledger ID at the cut", true, "\"outcome\":\"FAIL\",\"message\":\""
                        + "m".repeat(ManifestFormat.MAX_MESSAGE_CHARS - 5) + " ACME-I-0001\",\"part_count\":2,\"parts\":["
                        + "{\"name\":\"a\",\"outcome\":\"FAIL\",\"message\":\""
                        + "p".repeat(ManifestFormat.MAX_PART_MESSAGE_CHARS - 5) + " ACME-I-0001\"},"
                        + "{\"name\":\"b\",\"outcome\":\"PASS\"}]"),
                result("attempts of a part, which a part does not have", true, "\"outcome\":\"PASS\",\"part_count\":2,\"parts\":["
                        + "{\"name\":\"a\",\"outcome\":\"PASS\",\"attempts\":0},"
                        + "{\"name\":\"b\",\"outcome\":\"PASS\",\"attempts\":\"bad\"}]"),
                result("two parts, one of another environment", true, "\"outcome\":\"FAIL\",\"part_count\":2,\"parts\":["
                        + "{\"name\":\"a\",\"outcome\":\"FAIL\"},{\"name\":\"a\",\"variant\":\"x\",\"outcome\":\"PASS\"}]"),
                result("more parts counted than listed", true,
                        "\"outcome\":\"PASS\",\"part_count\":300,\"parts\":[{\"name\":\"a\",\"outcome\":\"SKIP\"}]"),
                result("fewer parts counted than listed", false, "\"outcome\":\"PASS\",\"part_count\":1,\"parts\":["
                        + "{\"name\":\"a\",\"outcome\":\"PASS\"},{\"name\":\"b\",\"outcome\":\"PASS\"}]"),
                result("parts without their number", false, "\"outcome\":\"PASS\",\"parts\":[{\"name\":\"a\",\"outcome\":\"PASS\"}]"),
                result("a number of parts without parts", false, "\"outcome\":\"PASS\",\"part_count\":2"),
                result("one part twice", false, "\"outcome\":\"PASS\",\"part_count\":2,\"parts\":["
                        + "{\"name\":\"a\",\"outcome\":\"PASS\"},{\"name\":\"a\",\"outcome\":\"PASS\"}]"),
                result("a part graver than the result", false,
                        "\"outcome\":\"PASS\",\"part_count\":1,\"parts\":[{\"name\":\"a\",\"outcome\":\"FAIL\"}]"),
                result("a flaky part of a pass that is not", false, "\"outcome\":\"PASS\",\"part_count\":1,\"parts\":["
                        + "{\"name\":\"a\",\"outcome\":\"PASS\",\"flaky\":true}]"),
                result("a part that is no object", false, "\"outcome\":\"PASS\",\"part_count\":1,\"parts\":[1]"),
                result("more parts than the limit", false, "\"outcome\":\"PASS\",\"part_count\":201,\"parts\":[" + parts + "]"),
                result("a part with a name that is not cleaned", false,
                        "\"outcome\":\"PASS\",\"part_count\":1,\"parts\":[{\"name\":\"a \",\"outcome\":\"PASS\"}]"),
                result("a flaky failure", false, "\"outcome\":\"FAIL\",\"flaky\":true"),
                result("one attempt of a flaky pass", false, "\"outcome\":\"PASS\",\"flaky\":true,\"attempts\":1"),
                result("no attempt", false, "\"outcome\":\"PASS\",\"attempts\":0"),
                result("more attempts than the limit", false, "\"outcome\":\"PASS\",\"attempts\":101"),
                result("attempts as a long integer", false, "\"outcome\":\"PASS\",\"attempts\":" + "9".repeat(25)),
                result("a negative duration", false, "\"outcome\":\"PASS\",\"duration_ms\":-1"),
                result("no outcome", false, "\"message\":\"m\""),
                result("an unknown outcome", false, "\"outcome\":\"pass\""),
                result("an outcome longer than a token", false, "\"outcome\":\"PASSPASSPASSPASSX\""),
                file("one number twice", false, false,
                        ManifestFiles.HEADER + (RESULT + "\"outcome\":\"PASS\"}\n").repeat(2)),
                file("a number of a wrong form", false, false,
                        ManifestFiles.HEADER + RESULT.replace("0001", "1") + "\"outcome\":\"PASS\"}\n"),
                file("no number", false, false,
                        ManifestFiles.HEADER + "{\"format_version\":3,\"kind\":\"result\",\"outcome\":\"PASS\"}\n"));
    }

    /** What the shared contract vectors say of numbers, kinds, suites and names, as fields of a file. */
    static Stream<Sample> vectors() throws IOException {
        List<Sample> samples = new ArrayList<>();
        JsonNode caseIds = ContractVectors.of("caseIds");
        for (JsonNode invalid : caseIds.required("invalid")) {
            if (!invalid.required("ids").isEmpty()) {
                samples.add(test("numbers: " + invalid.required("why").asString(), false,
                        "\"name\":\"a\",\"case_ids\":" + invalid.required("ids")));
            }
        }
        for (JsonNode kind : ContractVectors.of("kinds").required("invalid")) {
            samples.add(test("kind: " + kind, false, "\"name\":\"a\"",
                    TEST.replace("\"UNIT\"", kind.toString())));
        }
        JsonNode linked = ContractVectors.of("linkedCases");
        for (JsonNode entry : linked.required("accepted")) {
            samples.add(linked(entry.required("name").asString(), true, entry));
        }
        for (JsonNode entry : linked.required("refused")) {
            samples.add(linked(entry.required("why").asString(), false, entry));
        }
        for (JsonNode name : ContractVectors.of("names").required("cases")) {
            samples.add(file("the cleaned name of: " + name.required("name").asString(), true, true, ManifestFiles.HEADER
                    + ManifestFormat.formatTest(new TestEntry(ContractVectors.text(name.required("input")), "UNIT", List.of(), null,
                            null, false)) + "\n"));
        }
        JsonNode suites = ContractVectors.of("suites");
        for (String suite : ContractVectors.texts(suites.required("valid"))) {
            samples.add(header("suite: " + suite, true, ",\"suite\":\"" + suite + "\""));
        }
        for (String suite : ContractVectors.texts(suites.required("invalid"))) {
            samples.add(header("suite: " + suite, false, ",\"suite\":\"" + suite + "\""));
        }
        return samples.stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7275")
    @ParameterizedTest(name = "{0}")
    @MethodSource({ "tests", "headers", "results", "vectors" })
    @DisplayName("The merger and the server reader take and refuse the same files, and the server reads the same from a merged file")
    void mergerAndServerReaderAgree(Sample sample) throws IOException {
        Throwable server = catchThrowable(() -> read(sample.bytes()));
        assertThat(server == null).as("the server takes %s (%s)", sample, server).isEqualTo(sample.accepted());

        Path input = Files.write(tmp.resolve("input.ndjson"), sample.bytes());
        Path out = tmp.resolve("out.ndjson");
        Throwable merger = catchThrowable(() -> VeridgerNdjsonMerger.run(new String[] {
                "--mode=" + (sample.manifest() ? "manifest" : "results"), "--out=" + out, input.toString() }));

        assertThat(merger == null).as("the merger takes %s (%s)", sample, merger).isEqualTo(sample.accepted());
        if (sample.accepted()) {
            assertThat(read(Files.readAllBytes(out))).as("what the server reads from the merged file").isEqualTo(read(sample.bytes()));
        } else {
            assertThat(merger).isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7975")
    @Test
    @DisplayName("Both readers take a file in blocks: they never ask its stream for a single byte")
    void bothReadersTakeAFileInBlocks() throws IOException {
        byte[] file = (ManifestFiles.HEADER + IntStream.range(0, 2_000)
                .mapToObj(i -> TEST + "\"name\":\"test %d\"}\n".formatted(i)).collect(Collectors.joining()))
                .getBytes(StandardCharsets.UTF_8);

        BlocksOnly server = new BlocksOnly(file);
        assertThat(TestNdjsonReader.read(server, _ -> { })).isEqualTo(2_000);
        BlocksOnly merger = new BlocksOnly(file);
        StrictNdjson.Lines lines = new StrictNdjson.Lines(merger);
        while (lines.next() != null) {
            assertThat(lines.number()).isPositive();
        }

        assertThat(lines.number()).isEqualTo(2_001);
        assertThat(List.of(server.reads, merger.reads)).as("reads of %d bytes", file.length)
                .allSatisfy(reads -> assertThat(reads).isBetween(1, file.length / 1_024));
    }

    /** A file that counts how often it is read and refuses to give one byte alone. */
    private static final class BlocksOnly extends ByteArrayInputStream {

        private int reads;

        BlocksOnly(byte[] file) {
            super(file);
        }

        @Override
        public int read() {
            throw new AssertionError("read byte by byte");
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            reads++;
            return super.read(target, offset, length);
        }
    }

    /** The tests and results that the server reads; the header tells which tool wrote the file. */
    private static List<TestRecord> read(byte[] file) throws IOException {
        List<TestRecord> records = new ArrayList<>();
        TestNdjsonReader.read(new ByteArrayInputStream(file), records::add);
        return records.stream().filter(line -> !(line instanceof TestRecord.Header)).toList();
    }

    private static Sample linked(String name, boolean accepted, JsonNode entry) {
        return file("linked: " + name, true, accepted, ManifestFiles.HEADER + ContractVectors.linkedTests(entry).stream()
                .map(test -> ManifestFormat.formatTest(test) + "\n").collect(Collectors.joining()));
    }

    private static Sample test(String name, boolean accepted, String fields) {
        return test(name, accepted, fields, TEST);
    }

    private static Sample test(String name, boolean accepted, String fields, String start) {
        return file(name, true, accepted, ManifestFiles.HEADER + start + fields + "}\n");
    }

    private static Sample header(String name, boolean accepted, String fields) {
        return file(name, true, accepted, "{\"format_version\":3,\"kind\":\"header\"" + fields + "}\n");
    }

    private static Sample result(String name, boolean accepted, String fields) {
        return file(name, false, accepted, ManifestFiles.HEADER + RESULT + fields + "}\n");
    }

    private static Sample file(String name, boolean manifest, boolean accepted, String text) {
        return new Sample(name, text.getBytes(StandardCharsets.UTF_8), manifest, accepted);
    }

    private static Sample malformedUtf8() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes((ManifestFiles.HEADER + TEST + "\"name\":\"").getBytes(StandardCharsets.UTF_8));
        out.write(0xC3);
        out.write(0x28);
        out.writeBytes("\"}\n".getBytes(StandardCharsets.UTF_8));
        return new Sample("malformed UTF-8 in the name", out.toByteArray(), true, false);
    }
}
