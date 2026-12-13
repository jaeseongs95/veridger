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
import org.veridger.domain.rule.TestOutcome;

/**
 * Verifies that the Veridger test manifest v1 NDJSON wire output emitted by every client adapter (JUnit 5, Maven,
 * Gradle, Jest, Vitest, pytest) parses cleanly through Veridger's real {@code TestFileInput} and
 * {@code TestNdjsonReader} and round-trips byte-for-byte through {@code TestNdjsonWriter}.
 */
class CrossAdapterFormatTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("Manifest and result files emitted in JUnit 5, Maven, Gradle, Jest, Vitest, and pytest shapes round-trip byte-for-byte with TestNdjsonReader")
    void allSixAdapterShapesRoundTripWithVeridgerReader() throws Exception {
        List<String> manifestSamples = List.of(
                String.join("\n",
                        "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-junit5-adapter\",\"tool_version\":\"15.3.0\"}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"org.example.CartTest.addsItem()\",\"framework\":\"junit5\",\"name\":\"addsItem()\",\"path\":\"src/test/java/org/example/CartTest.java\",\"tags\":[\"fast\",\"unit\"]}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"org.example.CartTest.disabledItem()\",\"framework\":\"junit5\",\"name\":\"disabledItem()\",\"path\":\"src/test/java/org/example/CartTest.java\",\"disabled\":true}") + "\n",
                String.join("\n",
                        "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-maven-adapter\",\"tool_version\":\"15.3.0\"}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"org.example.OrderTest.places()\",\"framework\":\"junit5\",\"name\":\"places()\",\"path\":\"src/test/java/org/example/OrderTest.java\"}") + "\n",
                String.join("\n",
                        "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-gradle-adapter\",\"tool_version\":\"15.3.0\"}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"org.example.OrderTest.totals()\",\"framework\":\"junit5\",\"name\":\"totals()\",\"path\":\"src/test/java/org/example/OrderTest.java\"}") + "\n",
                String.join("\n",
                        "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-jest-reporter\",\"tool_version\":\"15.3.0\"}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"Cart adds item\",\"framework\":\"jest\",\"name\":\"adds item\",\"path\":\"src/cart.test.ts\",\"tags\":[\"fast\",\"unit\"]}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"Cart disabled case\",\"framework\":\"jest\",\"name\":\"disabled case\",\"path\":\"src/cart.test.ts\",\"disabled\":true}") + "\n",
                String.join("\n",
                        "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-vitest-reporter\",\"tool_version\":\"15.3.0\"}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"Order creates order\",\"framework\":\"vitest\",\"name\":\"creates order\",\"path\":\"src/order.spec.ts\",\"tags\":[\"checkout\"]}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"Order skipped in source\",\"framework\":\"vitest\",\"name\":\"skipped in source\",\"path\":\"src/order.spec.ts\",\"disabled\":true}") + "\n",
                String.join("\n",
                        "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-pytest-plugin\",\"tool_version\":\"15.3.0\"}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"pkg.test_sample.test_pass\",\"framework\":\"pytest\",\"name\":\"test_pass\",\"path\":\"pkg/test_sample.py\",\"tags\":[\"smoke\"]}",
                        "{\"format_version\":1,\"kind\":\"case\",\"key\":\"pkg.test_sample.test_disabled\",\"framework\":\"pytest\",\"name\":\"test_disabled\",\"path\":\"pkg/test_sample.py\",\"disabled\":true}") + "\n");

        int idx = 0;
        for (String sample : manifestSamples) {
            Path file = tmp.resolve("manifest-" + (idx++) + ".ndjson");
            Files.writeString(file, sample, StandardCharsets.UTF_8);
            List<TestRecord> parsed = VeridgerTestExecutionListenerTest.parseWithVeridger(file);
            assertThat(VeridgerTestExecutionListenerTest.canonicalRoundTrip(parsed)).isEqualTo(sample);
            List<CaseLine> cases = parsed.stream().filter(CaseLine.class::isInstance).map(CaseLine.class::cast).toList();
            assertThat(cases).isNotEmpty();
        }

        String resultsSample = String.join("\n",
                "{\"format_version\":1,\"kind\":\"header\",\"tool\":\"veridger-pytest-plugin\",\"tool_version\":\"15.3.0\"}",
                "{\"format_version\":1,\"kind\":\"result\",\"key\":\"pkg.test_sample.test_pass\",\"outcome\":\"PASS\",\"duration_ms\":12}",
                "{\"format_version\":1,\"kind\":\"result\",\"key\":\"pkg.test_sample.test_flaky\",\"outcome\":\"PASS\",\"flaky\":true,\"attempts\":2,\"duration_ms\":45,\"message\":\"AssertionError: transient [id]\"}",
                "{\"format_version\":1,\"kind\":\"result\",\"key\":\"pkg.test_sample.test_fail\",\"outcome\":\"FAIL\",\"attempts\":2,\"duration_ms\":30,\"message\":\"expected 2\"}",
                "{\"format_version\":1,\"kind\":\"result\",\"key\":\"pkg.test_sample.test_error\",\"outcome\":\"ERROR\",\"duration_ms\":5,\"message\":\"setup boom\"}",
                "{\"format_version\":1,\"kind\":\"result\",\"key\":\"pkg.test_sample.test_skip\",\"outcome\":\"SKIP\",\"message\":\"disabled\"}") + "\n";

        Path resultsFile = tmp.resolve("results.ndjson");
        Files.writeString(resultsFile, resultsSample, StandardCharsets.UTF_8);
        List<TestRecord> parsedResults = VeridgerTestExecutionListenerTest.parseWithVeridger(resultsFile);
        assertThat(VeridgerTestExecutionListenerTest.canonicalRoundTrip(parsedResults)).isEqualTo(resultsSample);

        Map<String, ResultLine> byKey = parsedResults.stream()
                .filter(ResultLine.class::isInstance)
                .map(ResultLine.class::cast)
                .collect(Collectors.toMap(r -> r.key().value(), Function.identity()));
        assertThat(byKey.get("pkg.test_sample.test_flaky")).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(r.flaky()).isTrue();
            assertThat(r.attempts()).isEqualTo(2);
        });
    }
}
