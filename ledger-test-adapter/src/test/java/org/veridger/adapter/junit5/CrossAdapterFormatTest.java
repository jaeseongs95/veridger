// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;

/**
 * Verifies that the Veridger test manifest v2 NDJSON wire output emitted by every client adapter (JUnit 5, Maven,
 * Gradle, Jest, Vitest, pytest) parses cleanly through Veridger's real {@code TestFileInput} and
 * {@code TestNdjsonReader} and round-trips byte-for-byte through {@code TestNdjsonWriter}.
 */
class CrossAdapterFormatTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("Manifest and result files emitted in JUnit 5, Maven, Gradle, Jest, Vitest, and pytest v2 shapes round-trip byte-for-byte with TestNdjsonReader")
    void allSixAdapterShapesRoundTripWithVeridgerReader() throws Exception {
        List<String> manifestSamples = List.of(
                String.join("\n",
                        "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-junit5-adapter\",\"tool_version\":\"17.0.0\"}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"org.example.CartTest.addsItem()\",\"title\":\"Adds item (ACME-S-0001)\",\"purpose\":\"Verify item addition for ACME-S-0001\",\"preconditions\":\"Empty cart\",\"steps\":\"1. Add item\",\"expected_result\":\"Count is 1\",\"priority\":\"P1\",\"framework\":\"junit5\",\"path\":\"src/test/java/org/example/CartTest.java\",\"tags\":[\"fast\",\"unit\"]}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"org.example.CartTest.disabledItem()\",\"title\":\"disabledItem()\",\"purpose\":\"disabledItem()\",\"framework\":\"junit5\",\"path\":\"src/test/java/org/example/CartTest.java\",\"disabled\":true}") + "\n",
                String.join("\n",
                        "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-maven-adapter\",\"tool_version\":\"17.0.0\"}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"INT\",\"test_ref\":\"org.example.OrderTest.places()\",\"title\":\"places()\",\"purpose\":\"places()\",\"framework\":\"junit5\",\"path\":\"src/test/java/org/example/OrderTest.java\"}") + "\n",
                String.join("\n",
                        "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-gradle-adapter\",\"tool_version\":\"17.0.0\"}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"org.example.OrderTest.totals()\",\"title\":\"totals()\",\"purpose\":\"totals()\",\"framework\":\"junit5\",\"path\":\"src/test/java/org/example/OrderTest.java\"}") + "\n",
                String.join("\n",
                        "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-jest-reporter\",\"tool_version\":\"17.0.0\"}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"Cart adds item\",\"title\":\"adds item\",\"purpose\":\"adds item\",\"framework\":\"jest\",\"path\":\"src/cart.test.ts\",\"tags\":[\"fast\",\"unit\"]}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"Cart disabled case\",\"title\":\"disabled case\",\"purpose\":\"disabled case\",\"framework\":\"jest\",\"path\":\"src/cart.test.ts\",\"disabled\":true}") + "\n",
                String.join("\n",
                        "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-vitest-reporter\",\"tool_version\":\"17.0.0\"}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"E2E\",\"test_ref\":\"Order creates order\",\"title\":\"creates order\",\"purpose\":\"creates order\",\"priority\":\"P2\",\"framework\":\"vitest\",\"path\":\"src/order.spec.ts\",\"tags\":[\"checkout\"]}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"Order skipped in source\",\"title\":\"skipped in source\",\"purpose\":\"skipped in source\",\"framework\":\"vitest\",\"path\":\"src/order.spec.ts\",\"disabled\":true}") + "\n",
                String.join("\n",
                        "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-pytest-plugin\",\"tool_version\":\"17.0.0\"}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"SEC\",\"test_ref\":\"pkg.test_sample.test_pass\",\"title\":\"test_pass\",\"purpose\":\"Verify token guard for ACME-I-0002\",\"priority\":\"P1\",\"framework\":\"pytest\",\"path\":\"pkg/test_sample.py\",\"tags\":[\"smoke\"]}",
                        "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.test_sample.test_disabled\",\"title\":\"test_disabled\",\"purpose\":\"test_disabled\",\"framework\":\"pytest\",\"path\":\"pkg/test_sample.py\",\"disabled\":true}") + "\n");

        java.util.Set<String> seedKinds = java.util.Set.of("UNIT", "INT", "E2E", "SEC", "UI", "CLI", "MIG", "MANUAL");
        int idx = 0;
        for (String sample : manifestSamples) {
            Path file = tmp.resolve("manifest-" + (idx++) + ".ndjson");
            Files.writeString(file, sample, StandardCharsets.UTF_8);
            List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(file);
            assertThat(VeridgerTestExecutionListenerTest.canonicalRoundTrip(parsed)).isEqualTo(sample);
            List<CaseLine> cases = parsed.stream().filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
            assertThat(cases).isNotEmpty();
            assertThat(cases).allSatisfy(c -> assertThat(seedKinds)
                    .as("case_kind %s must exist in Veridger seed catalog", c.caseKind())
                    .contains(c.caseKind()));
        }

        // Verify QA prose fields preserve ledger IDs and map priority cleanly
        List<TestRecord> firstParsed = VeridgerTestExecutionListenerTest.parseWithVeridger(tmp.resolve("manifest-0.ndjson"));
        CaseLine firstCase = (CaseLine) firstParsed.get(1);
        assertThat(firstCase.caseKind()).isEqualTo("UNIT");
        assertThat(firstCase.title()).isEqualTo("Adds item (ACME-S-0001)");
        assertThat(firstCase.purpose()).isEqualTo("Verify item addition for ACME-S-0001");
        assertThat(firstCase.priority()).isEqualTo(TestCasePriority.P1);

        String resultsSample = String.join("\n",
                "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"veridger-pytest-plugin\",\"tool_version\":\"17.0.0\"}",
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.test_sample.test_pass\",\"outcome\":\"PASS\",\"duration_ms\":12}",
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.test_sample.test_flaky\",\"outcome\":\"PASS\",\"flaky\":true,\"attempts\":2,\"duration_ms\":45,\"message\":\"AssertionError: transient [id]\"}",
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.test_sample.test_fail\",\"outcome\":\"FAIL\",\"attempts\":2,\"duration_ms\":30,\"message\":\"expected 2\"}",
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.test_sample.test_error\",\"outcome\":\"ERROR\",\"duration_ms\":5,\"message\":\"setup boom\"}",
                "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.test_sample.test_skip\",\"outcome\":\"SKIP\",\"message\":\"disabled\"}") + "\n";

        Path resultsFile = tmp.resolve("results.ndjson");
        Files.writeString(resultsFile, resultsSample, StandardCharsets.UTF_8);
        List<TestRecord> parsedResults = VeridgerTestExecutionListenerTest.parseWithVeridger(resultsFile);
        assertThat(VeridgerTestExecutionListenerTest.canonicalRoundTrip(parsedResults)).isEqualTo(resultsSample);

        Map<String, ResultLine> byRef = parsedResults.stream()
                .filter(ResultLine.class::isInstance)
                .map(ResultLine.class::cast)
                .collect(Collectors.toMap(r -> r.testRef().value(), Function.identity()));
        assertThat(byRef.get("pkg.test_sample.test_flaky")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
        });
    }
}
