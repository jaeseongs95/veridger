// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;

class TestNdjsonReaderBoundaryUnitTest {

    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"t\",\"tool_version\":\"17.0.0\"}\n";

    private static List<TestRecord> read(String text) throws IOException {
        List<TestRecord> out = new ArrayList<>();
        TestNdjsonReader.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), out::add);
        return out;
    }

    @Test
    @DisplayName("TestNdjsonReader strips UTF-8 BOM on line 1, handles blank priority, BigInteger/float/nested skipped objects")
    void bomBlankPriorityAndForwardCompatibleValues() throws IOException {
        String ndjson = "\uFEFF"
                + "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"t\",\"tool_version\":\"17.0.0\","
                + "\"extra_big\":99999999999999999999999999,\"extra_float\":1.5,"
                + "\"extra_obj\":{\"nested\":{\"a\":1},\"arr\":[{\"b\":2},[3]]}}\n"
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.t1\","
                + "\"title\":\"T1\",\"purpose\":\"P1\",\"priority\":\"   \"}\n";
        List<TestRecord> recs = read(ndjson);
        assertThat(recs).hasSize(2);
        CaseLine c = (CaseLine) recs.get(1);
        assertThat(c.priority()).isNull();
    }

    @Test
    @DisplayName("TestNdjsonReader rejects duplicate case_id/test_ref in results, invalid test_ref, and invalid optional QA prose")
    void duplicateResultsInvalidKeysAndOptionalProseRefusals() {
        String dupRef = HEADER
                + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.A.t1\",\"outcome\":\"PASS\"}\n"
                + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"pkg.A.t1\",\"outcome\":\"PASS\"}\n";
        assertThatThrownBy(() -> read(dupRef))
                .isInstanceOfSatisfying(IngestFormatException.class, e -> {
                    assertThat(e.problem()).isEqualTo(IngestProblem.KEY_TWICE);
                    assertThat(e.field()).contains("test_ref");
                });

        String dupCaseId = HEADER
                + "{\"format_version\":2,\"kind\":\"result\",\"case_id\":\"DEMO-TC-UNIT-0001\",\"outcome\":\"PASS\"}\n"
                + "{\"format_version\":2,\"kind\":\"result\",\"case_id\":\"DEMO-TC-UNIT-0001\",\"outcome\":\"FAIL\"}\n";
        assertThatThrownBy(() -> read(dupCaseId))
                .isInstanceOfSatisfying(IngestFormatException.class, e -> {
                    assertThat(e.problem()).isEqualTo(IngestProblem.KEY_TWICE);
                    assertThat(e.field()).contains("case_id");
                });

        String badRef = HEADER
                + "{\"format_version\":2,\"kind\":\"result\",\"test_ref\":\"DEMO-TC-UNIT-0001\",\"outcome\":\"PASS\"}\n";
        assertThatThrownBy(() -> read(badRef))
                .isInstanceOfSatisfying(IngestFormatException.class, e -> {
                    assertThat(e.problem()).isEqualTo(IngestProblem.BAD_KEY);
                    assertThat(e.field()).contains("test_ref");
                });

        String badProse = HEADER
                + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"pkg.A.t2\","
                + "\"title\":\"T2\",\"purpose\":\"P2\",\"preconditions\":\"bad\\u0007bell\"}\n";
        assertThatThrownBy(() -> read(badProse))
                .isInstanceOfSatisfying(IngestFormatException.class, e -> {
                    assertThat(e.problem()).isEqualTo(IngestProblem.BAD_FIELD);
                    assertThat(e.field()).contains("preconditions");
                });

        String validByCaseId = HEADER
                + "{\"format_version\":2,\"kind\":\"result\",\"case_id\":\"DEMO-TC-UNIT-0001\",\"outcome\":\"PASS\"}\n";
        assertThat(validByCaseId).contains("DEMO-TC-UNIT-0001");
        assertThat(assertValidResult(validByCaseId).caseId()).isEqualTo("DEMO-TC-UNIT-0001");
    }

    private static ResultLine assertValidResult(String ndjson) {
        try {
            return (ResultLine) read(ndjson).get(1);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }
}
