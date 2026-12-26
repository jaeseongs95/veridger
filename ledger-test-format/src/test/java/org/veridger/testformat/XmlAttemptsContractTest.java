// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The attempts of a test in JUnit XML come to the result that the shared contract vectors expect of the adapters, whether a tool
 * writes each attempt as a test case of its own or the failed ones as elements of one, as Surefire does.
 */
@VeridgerKind("UNIT")
class XmlAttemptsContractTest {

    /** The elements for a failed attempt: the test case's own, before a pass or a skip, and after another failure. */
    private static final Map<TestOutcome, List<String>> ELEMENTS = Map.of(
            TestOutcome.FAIL, List.of("failure", "flakyFailure", "rerunFailure"),
            TestOutcome.ERROR, List.of("error", "flakyError", "rerunError"),
            TestOutcome.SKIP, List.of("skipped"));

    /** One attempt of a vector. */
    private record Attempt(TestOutcome outcome, long durationMs, @Nullable String message) {

        static Attempt of(JsonNode node) {
            return new Attempt(TestOutcome.valueOf(node.required("outcome").asString()), node.path("duration_ms").asLong(0),
                    messageOf(node));
        }

        /** The element with the name at {@code place} of {@link #ELEMENTS}. */
        String element(int place) {
            return "<" + ELEMENTS.get(outcome).get(place) + (message == null ? "" : " message=\"" + message + "\"") + "/>";
        }
    }

    /** A vector and the way its attempts are written; the name of the vector shows in the report. */
    record Written(String name, boolean inOneElement, JsonNode vector) {
        @Override
        public String toString() {
            return name + (inOneElement ? ", in one element" : ", each in its own");
        }
    }

    static Stream<Written> vectors() throws IOException {
        try (InputStream in = XmlAttemptsContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            JsonNode tests = JsonMapper.builder().build().readTree(Objects.requireNonNull(in, "manifest-vectors.json"))
                    .required("results").required("tests");
            assertThat(tests).isNotEmpty();
            return Stream.of(false, true).flatMap(inOneElement -> tests.valueStream()
                    .map(vector -> new Written(vector.required("name").asString(), inOneElement, vector)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7974")
    @ParameterizedTest
    @MethodSource("vectors")
    @DisplayName("The attempts of a test in JUnit XML come to the result that the vectors expect, each in a test case of its own or "
            + "the failed ones as elements of one")
    void theAttemptsComeToTheResultOfTheVectors(Written written) {
        XmlCaseMerger merger = new XmlCaseMerger();
        for (JsonNode run : written.vector().required("runs")) {
            List<Attempt> attempts = run.required("attempts").valueStream().map(Attempt::of).toList();
            // a run is no retry of another one, also under the same name: it stands in a file of its own
            merger.startFile();
            JUnitXmlReader.read(ManifestText.utf8("<testsuite>" + cases(run.required("part").asString(), attempts,
                    written.inOneElement()) + "</testsuite>"), merger::add);
        }

        TestCaseResult result = merger.results().getFirst().result();

        JsonNode expected = written.vector().required("expect");
        assertThat(result.outcome().name()).isEqualTo(expected.required("outcome").asString());
        assertThat(result.flaky()).isEqualTo(expected.path("flaky").asBoolean(false));
        assertThat(result.attempts()).isEqualTo(expected.path("attempts").asInt(1));
        assertThat(result.durationMs()).isEqualTo(expected.path("duration_ms").asLong(0));
        assertThat(result.message()).isEqualTo(messageOf(expected));
        assertThat(result.partCount()).isEqualTo(expected.path("part_count").asInt(1));
        if (expected.has("parts")) {
            assertThat(result.parts()).extracting(XmlAttemptsContractTest::describe).containsExactlyInAnyOrderElementsOf(
                    expected.required("parts").valueStream().map(XmlAttemptsContractTest::describe).toList());
        }
    }

    private static String describe(TestResultPart part) {
        return part.name() + " " + part.outcome() + (part.flaky() ? " flaky " : " ") + part.message();
    }

    private static String describe(JsonNode part) {
        return part.required("name").asString() + " " + part.required("outcome").asString()
                + (part.path("flaky").asBoolean(false) ? " flaky " : " ") + messageOf(part);
    }

    private static @Nullable String messageOf(JsonNode node) {
        return node.has("message") ? node.required("message").asString() : null;
    }

    /** The test cases of the attempts; {@code inOneElement} joins failures that follow each other, and the pass or skip after them. */
    private static String cases(String name, List<Attempt> attempts, boolean inOneElement) {
        StringBuilder cases = new StringBuilder();
        List<Attempt> failures = new ArrayList<>();
        for (Attempt attempt : attempts) {
            boolean failed = attempt.outcome() == TestOutcome.FAIL || attempt.outcome() == TestOutcome.ERROR;
            if (inOneElement && failed) {
                failures.add(attempt);
            } else {
                cases.append(testCase(name, attempt, failures, 1));
                failures.clear();
            }
        }
        if (!failures.isEmpty()) {
            cases.append(testCase(name, failures.getFirst(), failures.subList(1, failures.size()), 2));
        }
        return cases.toString();
    }

    /** One test case: what the attempt itself came to, and the elements of the others, whose names stand at {@code place}. */
    private static String testCase(String name, Attempt own, List<Attempt> others, int place) {
        StringBuilder elements = new StringBuilder(own.outcome() == TestOutcome.PASS ? "" : own.element(0));
        long durationMs = own.durationMs();
        for (Attempt other : others) {
            elements.append(other.element(place));
            durationMs += other.durationMs();
        }
        return "<testcase name=\"%s\" time=\"%s\"><properties><property name=\"%s\" value=\"%s\"/></properties>%s</testcase>".formatted(
                name, BigDecimal.valueOf(durationMs, 3).toPlainString(), JUnitXmlReader.CASE_ID_PROPERTY, ManifestText.CASE, elements);
    }
}
