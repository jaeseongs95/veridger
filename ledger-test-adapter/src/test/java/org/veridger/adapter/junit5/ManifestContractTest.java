// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.RunResult.Outcome;
import org.veridger.domain.rule.TestCaseResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The rules of the manifest in this module give what the shared contract vectors expect of every producer. */
@VeridgerKind("UNIT")
class ManifestContractTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CASE_ID = "SHOP-TC-UNIT-0001";

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7262")
    @Test
    @DisplayName("The limits are the ones of the vectors")
    void limits() throws IOException {
        JsonNode limits = ContractVectors.of("limits");
        assertThat(limits.propertyNames()).containsExactlyInAnyOrder("formatVersion", "maxTests", "maxNameBytes",
                "maxToolChars", "maxPathChars", "maxFrameworkChars", "maxSuiteChars", "maxCaseIds", "maxMessageChars", "maxPartMessageChars", "maxParts",
                "maxAttempts");
        assertThat(ManifestFormat.FORMAT_VERSION).isEqualTo(limits.required("formatVersion").asInt());
        assertThat(ManifestFormat.MAX_TESTS).isEqualTo(limits.required("maxTests").asInt());
        assertThat(ManifestFormat.MAX_NAME_BYTES).isEqualTo(limits.required("maxNameBytes").asInt());
        assertThat(ManifestFormat.MAX_TOOL_CHARS).isEqualTo(limits.required("maxToolChars").asInt());
        assertThat(ManifestFormat.MAX_PATH_CHARS).isEqualTo(limits.required("maxPathChars").asInt());
        assertThat(ManifestFormat.MAX_FRAMEWORK_CHARS).isEqualTo(limits.required("maxFrameworkChars").asInt());
        assertThat(ManifestFormat.MAX_SUITE_CHARS).isEqualTo(limits.required("maxSuiteChars").asInt());
        assertThat(ManifestFormat.MAX_CASE_IDS).isEqualTo(limits.required("maxCaseIds").asInt());
        assertThat(ManifestFormat.MAX_MESSAGE_CHARS).isEqualTo(limits.required("maxMessageChars").asInt());
        assertThat(ManifestFormat.MAX_PART_MESSAGE_CHARS).isEqualTo(limits.required("maxPartMessageChars").asInt());
        assertThat(ManifestFormat.MAX_PARTS).isEqualTo(limits.required("maxParts").asInt());
        assertThat(ManifestFormat.MAX_ATTEMPTS).isEqualTo(limits.required("maxAttempts").asInt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7263")
    @Test
    @DisplayName("Test case numbers are taken exactly as the server issued them, one or more and none twice")
    void caseIds() throws IOException {
        JsonNode vectors = ContractVectors.of("caseIds");
        for (JsonNode valid : vectors.required("valid")) {
            List<String> ids = ContractVectors.texts(valid.required("ids"));
            assertThat(ManifestFormat.checkCaseIds(ids)).as(valid.required("name").asString()).isEqualTo(ids);
        }
        for (JsonNode invalid : vectors.required("invalid")) {
            assertThatIllegalArgumentException().as(invalid.required("why").asString())
                    .isThrownBy(() -> ManifestFormat.checkCaseIds(ContractVectors.texts(invalid.required("ids"))));
        }
        assertThat(ManifestFormat.checkCaseIds(numbers(ManifestFormat.MAX_CASE_IDS))).hasSize(ManifestFormat.MAX_CASE_IDS);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ManifestFormat.checkCaseIds(numbers(ManifestFormat.MAX_CASE_IDS + 1)))
                .withMessageContaining("at most " + ManifestFormat.MAX_CASE_IDS);
        assertThat(ManifestFormat.kindOfCaseId("SHOP_2-TC-IT_DB2-0001")).isEqualTo("IT_DB2");
    }

    private static List<String> numbers(int count) {
        List<String> numbers = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            numbers.add("SHOP-TC-UNIT-%04d".formatted(i));
        }
        return numbers;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7264")
    @Test
    @DisplayName("A kind is taken exactly as written")
    void kinds() throws IOException {
        JsonNode vectors = ContractVectors.of("kinds");
        for (String valid : ContractVectors.texts(vectors.required("valid"))) {
            assertThat(ManifestFormat.checkKind(valid)).isEqualTo(valid);
        }
        for (String invalid : ContractVectors.texts(vectors.required("invalid"))) {
            assertThatIllegalArgumentException().as(invalid).isThrownBy(() -> ManifestFormat.checkKind(invalid));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7265")
    @Test
    @DisplayName("The name of a suite or a variant is checked, and a blank one is none")
    void suites() throws IOException {
        JsonNode vectors = ContractVectors.of("suites");
        for (String valid : ContractVectors.texts(vectors.required("valid"))) {
            assertThat(ManifestFormat.settingName(valid, "suite")).isEqualTo(valid);
        }
        for (String invalid : ContractVectors.texts(vectors.required("invalid"))) {
            assertThatIllegalArgumentException().as(invalid).isThrownBy(() -> ManifestFormat.settingName(invalid, "variant"))
                    .withMessageContaining("variant");
        }
        for (String blank : ContractVectors.texts(vectors.required("blank"))) {
            assertThat(ManifestFormat.settingName(blank, "suite")).isNull();
        }
        assertThat(ManifestFormat.settingName(null, "suite")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7266")
    @Test
    @DisplayName("Names, paths and messages are cleaned as the vectors expect")
    void texts() throws IOException {
        for (JsonNode vector : ContractVectors.of("names").required("cases")) {
            assertThat(ManifestFormat.displayName(ContractVectors.text(vector.required("input"))))
                    .as(vector.required("name").asString()).isEqualTo(ContractVectors.text(vector.required("expect")));
        }
        for (JsonNode vector : ContractVectors.of("paths").required("cases")) {
            assertThat(ManifestFormat.sanitizePath(ContractVectors.text(vector.required("input"))))
                    .as(vector.required("name").asString()).isEqualTo(ContractVectors.textOrNull(vector.required("expect")));
        }
        for (JsonNode vector : ContractVectors.of("messages").required("cases")) {
            assertThat(ManifestFormat.sanitizeMessage(ContractVectors.text(vector.required("input"))))
                    .as(vector.required("name").asString()).isEqualTo(ContractVectors.textOrNull(vector.required("expect")));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7267")
    @Test
    @DisplayName("The numbers of all tests of a manifest are counted together, up to the count that the vectors take")
    void linkedCases() throws IOException {
        JsonNode vectors = ContractVectors.of("linkedCases");
        for (JsonNode accepted : vectors.required("accepted")) {
            List<TestEntry> tests = ContractVectors.linkedTests(accepted);
            TestCollection collection = new TestCollection();
            tests.forEach(collection::add);
            assertThat(collection.tests()).as(accepted.required("name").asString()).isEqualTo(tests);
            assertThat(collection.problems(true)).isEmpty();
        }
        for (JsonNode refused : vectors.required("refused")) {
            TestCollection collection = new TestCollection();
            assertThatIllegalStateException().as(refused.required("why").asString())
                    .isThrownBy(() -> ContractVectors.linkedTests(refused).forEach(collection::add))
                    .withMessageContaining("more than " + ManifestFormat.MAX_TESTS + " test case numbers");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7268")
    @Test
    @DisplayName("Every combination of the outcomes of the parts gives the outcome of the vectors, in any order")
    void combinations() throws IOException {
        for (JsonNode vector : ContractVectors.of("results").required("combinations")) {
            List<String> outcomes = ContractVectors.texts(vector.required("outcomes"));
            for (List<String> order : List.of(outcomes, outcomes.reversed())) {
                List<CaseResult.Part> runs = new ArrayList<>();
                for (String outcome : order) {
                    AttemptFold run = new AttemptFold();
                    run.addAttempt(Outcome.valueOf(outcome), null, null);
                    runs.add(new CaseResult.Part(null, outcome, run.result()));
                }
                assertThat(CaseResult.ofRuns(runs).total().outcome().name()).as(order.toString())
                        .isEqualTo(vector.required("expect").asString());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7269")
    @Test
    @DisplayName("The runs of a test give the result line of the vectors")
    void results() throws IOException {
        for (JsonNode vector : ContractVectors.of("results").required("tests")) {
            List<CaseResult.Part> runs = new ArrayList<>();
            for (JsonNode run : vector.required("runs")) {
                AttemptFold attempts = new AttemptFold();
                for (JsonNode attempt : run.required("attempts")) {
                    attempts.addAttempt(Outcome.valueOf(attempt.required("outcome").asString()),
                            attempt.has("duration_ms") ? attempt.required("duration_ms").asLong() : null,
                            attempt.has("message") ? attempt.required("message").asString() : null);
                }
                runs.add(new CaseResult.Part(null, run.required("part").asString(), attempts.result()));
            }
            ObjectNode line = (ObjectNode) JSON.readTree(ManifestFormat.formatResult(CASE_ID, CaseResult.ofRuns(runs), null));
            assertThat(line.required("case_id").asString()).isEqualTo(CASE_ID);
            line.remove(List.of("format_version", "kind", "case_id"));
            assertThat(line).as(vector.required("name").asString()).isEqualTo(vector.required("expect"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7270")
    @Test
    @DisplayName("The merger joins the results of several files as the vectors expect of the receiver")
    void files() throws IOException {
        for (JsonNode vector : ContractVectors.of("results").required("files")) {
            String name = vector.required("name").asString();
            List<String> args = new ArrayList<>(List.of("--mode=results", "--out=" + tmp.resolve("merged.ndjson")));
            for (JsonNode file : vector.required("files")) {
                Path input = tmp.resolve("input-" + args.size() + ".ndjson");
                ObjectNode result = JSON.createObjectNode().put("format_version", 3).put("kind", "result").put("case_id", CASE_ID);
                result.setAll((ObjectNode) file.required("result"));
                Files.writeString(input, ManifestFormat.formatHeader("t", null, "backend",
                        ContractVectors.textOrNull(file.required("variant"))) + "\n" + result + "\n", StandardCharsets.UTF_8);
                args.add(input.toString());
            }

            VeridgerNdjsonMerger.run(args.toArray(String[]::new));

            TestCaseResult merged = ManifestFiles.results(tmp.resolve("merged.ndjson")).get(CASE_ID);
            JsonNode expected = vector.required("expect");
            assertThat(merged.outcome().name()).as(name).isEqualTo(expected.required("outcome").asString());
            assertThat(merged.message()).as(name)
                    .isEqualTo(expected.has("message") ? expected.required("message").asString() : null);
            assertThat(merged.partCount()).as(name).isEqualTo(expected.required("part_count").asInt());
            List<String> parts = new ArrayList<>();
            for (JsonNode part : expected.required("parts")) {
                parts.add(ContractVectors.textOrNull(part.required("variant")) + "/" + part.required("name").asString() + "/"
                        + part.required("outcome").asString());
            }
            assertThat(merged.parts()).as(name)
                    .extracting(part -> part.variant() + "/" + Objects.requireNonNullElse(part.name(), "") + "/" + part.outcome())
                    .containsExactlyInAnyOrderElementsOf(parts);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7271")
    @Test
    @DisplayName("At most 200 parts are listed, the failed ones first, and all are counted; the message of a part is shorter")
    void manyParts() {
        List<CaseResult.Part> runs = new ArrayList<>();
        for (int i = 0; i < ManifestFormat.MAX_PARTS + 50; i++) {
            AttemptFold run = new AttemptFold();
            run.addAttempt(i == 240 ? Outcome.FAIL : Outcome.PASS, 1L, i == 240 ? "x".repeat(3000) : null);
            runs.add(new CaseResult.Part(null, "row " + i, run.result()));
        }

        JsonNode line = JSON.readTree(ManifestFormat.formatResult(CASE_ID, CaseResult.ofRuns(runs), null));

        assertThat(line.required("part_count").asInt()).isEqualTo(250);
        assertThat(line.required("attempts").asInt()).isEqualTo(ManifestFormat.MAX_ATTEMPTS);
        assertThat(line.required("duration_ms").asLong()).isEqualTo(250);
        assertThat(line.required("message").asString()).hasSize(ManifestFormat.MAX_MESSAGE_CHARS);
        assertThat(line.required("parts")).hasSize(ManifestFormat.MAX_PARTS);
        JsonNode first = line.required("parts").get(0);
        assertThat(first.required("name").asString()).isEqualTo("row 240");
        assertThat(first.required("message").asString()).hasSize(ManifestFormat.MAX_PART_MESSAGE_CHARS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7272")
    @Test
    @DisplayName("The sum of the durations stops at the largest number")
    void durationsSaturate() {
        assertThat(RunResult.sum(Long.MAX_VALUE - 5, 100L)).isEqualTo(Long.MAX_VALUE);
        assertThat(RunResult.sum(3L, 4L)).isEqualTo(7);
        assertThat(RunResult.sum(null, 4L)).isEqualTo(4);
        assertThat(RunResult.sum(3L, null)).isEqualTo(3);
        AttemptFold untimed = new AttemptFold();
        untimed.addAttempt(Outcome.PASS, null, null);
        assertThat(RunResult.join(List.of(untimed.result(), untimed.result())).durationMs()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7273")
    @Test
    @DisplayName("The header and a test have their fields in one order, and the optional ones are left out")
    void lines() {
        assertThat(ManifestFormat.formatHeader("ACME-T-0001 tool\u0007", " ", "backend", "ubuntu"))
                .isEqualTo("{\"format_version\":3,\"kind\":\"header\",\"tool\":\"[id] tool\",\"suite\":\"backend\","
                        + "\"variant\":\"ubuntu\"}");
        assertThat(ManifestFormat.formatTest(new TestEntry("a \"quoted\" name", "UNIT",
                List.of("SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0002"), "junit5", "src/A.java", true)))
                .isEqualTo("{\"format_version\":3,\"kind\":\"test\",\"name\":\"a \\\"quoted\\\" name\",\"case_kind\":\"UNIT\","
                        + "\"case_ids\":[\"SHOP-TC-UNIT-0001\",\"SHOP-TC-UNIT-0002\"],\"framework\":\"junit5\","
                        + "\"path\":\"src/A.java\",\"disabled\":true}");
        TestEntry withoutKind = new TestEntry("a", null, List.of(), null, null, false);
        assertThatIllegalArgumentException().isThrownBy(() -> ManifestFormat.formatTest(withoutKind));
        StringBuilder escaped = new StringBuilder();
        ManifestFormat.appendJsonString(escaped, "a\b\f\n\r\t\u0001\\z");
        assertThat(escaped.toString()).isEqualTo("\"a\\b\\f\\n\\r\\t\\u0001\\\\z\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7274")
    @Test
    @DisplayName("A framework name set by a build is short and plain")
    void frameworks() {
        assertThat(ManifestFormat.sanitizeFramework(" junit5 ")).isEqualTo("junit5");
        assertThat(ManifestFormat.sanitizeFramework(" ")).isNull();
        assertThat(ManifestFormat.sanitizeFramework(null)).isNull();
        for (String invalid : List.of("junit 5", "-junit", "x".repeat(33), "ACME-T-0001")) {
            assertThatIllegalArgumentException().as(invalid).isThrownBy(() -> ManifestFormat.sanitizeFramework(invalid));
        }
    }
}
