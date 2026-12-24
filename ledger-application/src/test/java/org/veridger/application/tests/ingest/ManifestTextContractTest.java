// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.ingest.TestRecord.Header;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The server reads a manifest as the shared contract vectors say, the ones every producer of a manifest is held to: what a
 * producer writes is read here as it was meant, and what a producer refuses is not accepted here.
 */
@VeridgerKind("UNIT")
class ManifestTextContractTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNode VECTORS = vectors();

    private static JsonNode vectors() {
        try (InputStream in = ManifestTextContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("manifest-vectors.json on the test classpath").isNotNull();
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The vectors of one list; a list that holds none would pass every test over it. */
    private static JsonNode vectorsOf(String group, String name) {
        JsonNode found = VECTORS.path(group).path(name);
        assertThat(found).as("%s.%s", group, name).isNotEmpty();
        return found;
    }

    /** A text of a vector: null, a string as it is, or {@code before}, {@code repeat} {@code count} times and {@code then}. */
    private static @Nullable String optionalText(JsonNode node) {
        return node.isNull() ? null : text(node);
    }

    private static String text(JsonNode node) {
        if (node.isString()) {
            return node.stringValue();
        }
        return node.path("before").asString("") + node.get("repeat").stringValue().repeat(node.get("count").intValue())
                + node.path("then").asString("");
    }

    private static ObjectNode line(String kind) {
        return JSON.createObjectNode().put("format_version", 3).put("kind", kind);
    }

    private static ObjectNode testLine(String kind) {
        return line("test").put("name", "pkg.A.one()").put("case_kind", kind);
    }

    private static ObjectNode resultLine(JsonNode fields) {
        ObjectNode line = line("result").put("case_id", ManifestText.CASE);
        fields.properties().forEach(field -> line.set(field.getKey(), field.getValue()));
        return line;
    }

    private static void assertRefused(ObjectNode line, IngestProblem problem, String field, String why) {
        IngestFormatException refused = ManifestText.refusal(ManifestText.HEADER + line);
        assertThat(refused.problem()).as(why).isEqualTo(problem);
        assertThat(refused.line()).as(why).isEqualTo(2);
        assertThat(refused.field()).as(why).contains(field);
    }

    /** The kind that the first number names; a number of a wrong form is refused before its kind is compared. */
    private static String kindOf(JsonNode ids) {
        return ids.get(0).stringValue().split("-")[2];
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7703")
    @Test
    @DisplayName("the case numbers of a test are read, or refused with the line and the field, as the contract vectors say")
    void caseNumbersFollowTheVectors() {
        for (JsonNode vector : vectorsOf("caseIds", "valid")) {
            JsonNode ids = vector.get("ids");
            ObjectNode line = testLine(kindOf(ids));
            line.set("case_ids", ids);
            assertThat(ManifestText.readTest(line.toString()).caseIds()).as(vector.get("name").stringValue())
                    .containsExactlyElementsOf(ids.valueStream().map(JsonNode::stringValue).toList());
        }
        for (JsonNode vector : vectorsOf("caseIds", "invalid")) {
            JsonNode ids = vector.get("ids");
            if (!ids.isEmpty()) {
                ObjectNode line = testLine("UNIT");
                line.set("case_ids", ids);
                boolean twice = ids.size() > 1 && ids.get(0).equals(ids.get(1));
                assertRefused(line, twice ? IngestProblem.KEY_TWICE : IngestProblem.BAD_KEY, "case_ids",
                        vector.get("why").stringValue());
            }
        }
        for (JsonNode vector : vectorsOf("caseIds", "invalidValues")) {
            JsonNode value = vector.get("value");
            if (!value.isNull()) {
                ObjectNode line = testLine("UNIT");
                line.set("case_ids", value);
                assertRefused(line, value.isArray() ? IngestProblem.BAD_KEY : IngestProblem.BAD_FIELD, "case_ids",
                        vector.get("why").stringValue());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7704")
    @Test
    @DisplayName("a test without a number is a line with no number: an empty list, null and no field read the same")
    void aTestWithoutANumber() {
        ObjectNode empty = testLine("UNIT");
        empty.putArray("case_ids");
        for (ObjectNode line : List.of(empty, testLine("UNIT").putNull("case_ids"), testLine("UNIT"))) {
            assertThat(ManifestText.readTest(line.toString()).caseIds()).as(line.toString()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7705")
    @Test
    @DisplayName("the kind of a test is read exactly as written, or refused, as the contract vectors say")
    void kindsFollowTheVectors() {
        for (JsonNode kind : vectorsOf("kinds", "valid")) {
            assertThat(ManifestText.readTest(testLine(kind.stringValue()).toString()).caseKind()).isEqualTo(kind.stringValue());
        }
        for (JsonNode kind : vectorsOf("kinds", "invalid")) {
            assertRefused(testLine(kind.stringValue()), IngestProblem.BAD_FIELD, "case_kind", "kind " + kind);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7706")
    @Test
    @DisplayName("a name is cleaned as the contract vectors say; a cleaned name is read as it is and one that is not clean is refused")
    void namesFollowTheVectors() {
        for (JsonNode vector : vectorsOf("names", "cases")) {
            String why = vector.get("name").stringValue();
            String raw = text(vector.get("input"));
            String clean = text(vector.get("expect"));

            assertThat(TestNames.clean(raw)).as(why).isEqualTo(clean);
            assertThat(ManifestText.readTest(testLine("UNIT").put("name", clean).toString()).name()).as(why).isEqualTo(clean);
            if (!raw.equals(clean)) {
                assertRefused(testLine("UNIT").put("name", raw), IngestProblem.BAD_FIELD, "name", why);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7707")
    @Test
    @DisplayName("a path and a message that a producer cleaned as the contract vectors say are read as they are")
    void pathsAndMessagesFollowTheVectors() {
        for (JsonNode vector : vectorsOf("paths", "cases")) {
            String clean = optionalText(vector.get("expect"));
            assertThat(ManifestText.readTest(testLine("UNIT").put("path", clean).toString()).path())
                    .as(vector.get("name").stringValue()).isEqualTo(clean);
        }
        for (JsonNode vector : vectorsOf("messages", "cases")) {
            String clean = optionalText(vector.get("expect"));
            ObjectNode line = line("result").put("case_id", ManifestText.CASE).put("outcome", "FAIL").put("message", clean);
            assertThat(ManifestText.readResult(line.toString()).result().message()).as(vector.get("name").stringValue())
                    .isEqualTo(clean);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7708")
    @Test
    @DisplayName("the names of a suite and of a variant are read, or refused, as the contract vectors say; the suite is required")
    void suitesFollowTheVectors() {
        for (JsonNode name : vectorsOf("suites", "valid")) {
            String text = name.stringValue();
            Header header = (Header) ManifestText.read(line("header").put("suite", text).put("variant", text).toString())
                    .getFirst();
            assertThat(header.suite()).isEqualTo(text);
            assertThat(header.variant()).isEqualTo(text);
        }
        List<String> refused = new ArrayList<>();
        vectorsOf("suites", "invalid").forEach(name -> refused.add(text(name)));
        vectorsOf("suites", "blank").forEach(name -> refused.add(text(name)));
        for (String name : refused) {
            assertThat(ManifestText.refusal(line("header").put("suite", name).toString()).field()).as("suite '%s'", name)
                    .contains("suite");
            assertThat(ManifestText.refusal(line("header").put("suite", "backend").put("variant", name).toString()).field())
                    .as("variant '%s'", name).contains("variant");
        }
        assertThat(ManifestText.refusal(line("header").toString()).field()).contains("suite");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7709")
    @Test
    @DisplayName("the outcome of several parts is the one of the contract vectors, whatever the order in which they are joined")
    void outcomesCombineAsTheVectorsSay() {
        for (JsonNode vector : vectorsOf("results", "combinations")) {
            List<TestCaseResult> parts = new ArrayList<>();
            for (JsonNode outcome : vector.get("outcomes")) {
                TestOutcome each = TestOutcome.valueOf(outcome.stringValue());
                parts.add(new TestCaseResult(each, false, 1, null, null, 1,
                        List.of(new TestResultPart(null, "part " + parts.size(), each, false, null, null))));
            }
            TestOutcome expected = TestOutcome.valueOf(vector.get("expect").stringValue());

            assertThat(joined(parts).outcome()).as("%s", vector).isEqualTo(expected);
            assertThat(joined(parts.reversed()).outcome()).as("reversed %s", vector).isEqualTo(expected);
        }
    }

    private static TestCaseResult joined(List<TestCaseResult> results) {
        return results.stream().reduce(TestCaseResult::mergedWith).orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7710")
    @Test
    @DisplayName("a result line that a producer writes as the contract vectors say is read with its outcome, attempts, time, message and parts")
    void resultLinesFollowTheVectors() {
        for (JsonNode vector : vectorsOf("results", "tests")) {
            JsonNode expect = vector.get("expect");
            TestCaseResult result = ManifestText.readResult(resultLine(expect).toString()).result();

            String why = vector.get("name").stringValue();
            assertThat(result.outcome().name()).as(why).isEqualTo(expect.get("outcome").stringValue());
            assertThat(result.flaky()).as(why).isEqualTo(expect.path("flaky").asBoolean(false));
            assertThat(result.attempts()).as(why).isEqualTo(expect.path("attempts").asInt(1));
            assertThat(result.durationMs()).as(why)
                    .isEqualTo(expect.has("duration_ms") ? expect.get("duration_ms").longValue() : null);
            assertThat(result.message()).as(why).isEqualTo(expect.has("message") ? expect.get("message").stringValue() : null);
            assertThat(result.partCount()).as(why).isEqualTo(expect.path("part_count").asInt(1));
            if (expect.has("parts")) {
                assertParts(result, expect.get("parts"), why);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7711")
    @Test
    @DisplayName("the lines that several files of one run give for one case are joined as the contract vectors say, in either order of the files")
    void filesAreJoinedAsTheVectorsSay() {
        for (JsonNode vector : vectorsOf("results", "files")) {
            List<TestCaseResult> results = new ArrayList<>();
            for (JsonNode file : vector.get("files")) {
                ObjectNode header = line("header").put("suite", "backend").put("variant", optionalText(file.get("variant")));
                List<TestRecord> records = ManifestText.read(header + "\n" + resultLine(file.get("result")));
                results.add(((ResultLine) records.get(1)).result());
            }
            JsonNode expect = vector.get("expect");
            for (TestCaseResult result : List.of(joined(results), joined(results.reversed()))) {
                String why = vector.get("name").stringValue();
                assertThat(result.outcome().name()).as(why).isEqualTo(expect.get("outcome").stringValue());
                assertThat(result.flaky()).as(why).isFalse();
                assertThat(result.message()).as(why)
                        .isEqualTo(expect.has("message") ? expect.get("message").stringValue() : null);
                assertThat(result.partCount()).as(why).isEqualTo(expect.get("part_count").intValue());
                assertParts(result, expect.get("parts"), why);
            }
        }
    }

    /**
     * The parts are the expected ones, those that failed first. The server keeps the others in an order of its own (by variant and
     * by name), because it joins files that arrive in any order.
     */
    private static void assertParts(TestCaseResult result, JsonNode expected, String why) {
        List<String> wanted = expected.valueStream().map(part -> part.path("variant").asString("") + "/"
                + part.get("name").stringValue() + "/" + part.get("outcome").stringValue()).toList();
        List<String> kept = result.parts().stream().map(part -> (part.variant() == null ? "" : part.variant()) + "/"
                + (part.name() == null ? "" : part.name()) + "/" + part.outcome()).toList();
        assertThat(kept).as(why).containsExactlyInAnyOrderElementsOf(wanted);
        assertThat(kept.stream().filter(ManifestTextContractTest::failed).toList()).as(why)
                .isEqualTo(wanted.stream().filter(ManifestTextContractTest::failed).toList());
        long failures = wanted.stream().filter(ManifestTextContractTest::failed).count();
        assertThat(kept.stream().limit(failures)).as(why).allMatch(ManifestTextContractTest::failed);
    }

    private static boolean failed(String part) {
        return part.endsWith("/ERROR") || part.endsWith("/FAIL");
    }
}
