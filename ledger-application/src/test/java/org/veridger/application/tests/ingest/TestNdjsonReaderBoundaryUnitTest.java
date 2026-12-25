// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class TestNdjsonReaderBoundaryUnitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7719")
    @Test
    @DisplayName("a byte order mark on the first line is skipped, and so are fields of a later version, whatever their value")
    void bomAndForwardCompatibleValues() {
        String manifest = "\uFEFF{\"format_version\":3,\"kind\":\"header\",\"suite\":\"backend\",\"tool\":\"t\",\"tool_version\":\"18.0.0\","
                + "\"extra_big\":99999999999999999999999999,\"extra_float\":1.5,\"extra_obj\":{\"nested\":{\"a\":1},\"arr\":[{\"b\":2},[3]]}}\n"
                + ManifestText.test("pkg.A.t1", "");

        assertThat(ManifestText.read(manifest)).containsExactly(
                new TestRecord.Header("t", "18.0.0", "backend", null, 1),
                new TestRecord.TestLine("pkg.A.t1", "UNIT", List.of(), null, null, false, 2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7720")
    @Test
    @DisplayName("A control or format character in the path or the framework of a test is refused with its line and field, at an edge too; a clean one is trimmed, and its ledger ids are masked before its length counts")
    void pathAndFrameworkHoldOneCleanLine() {
        for (String field : List.of("path", "framework")) {
            for (String bad : List.of("a\\u0007b", "a\\tb", "a\\nb", "\\u0000", "\\ta", "a\\n", "a\\u001c", "a\\u202eb",
                    "a\\u200bb", "a\\ufeffb", "\\ud800")) {
                IngestFormatException refused = ManifestText.refusal(ManifestText.HEADER
                        + ManifestText.test("pkg.A.ok()", text(field, "clean")) + ManifestText.test("pkg.A.bad()", text(field, bad)));
                assertThat(refused.problem()).as("%s %s", field, bad).isEqualTo(IngestProblem.BAD_FIELD);
                assertThat(refused.line()).as("%s %s", field, bad).isEqualTo(3);
                assertThat(refused.field()).as("%s %s", field, bad).contains(field);
            }
        }
        assertThat(ManifestText.readTest(ManifestText.test("pkg.A.t()", text("path", "  src/A.java  "))).path())
                .isEqualTo("src/A.java");
        assertThat(framework("  ")).isNull();
        String masked = "a".repeat(28) + " DEMO-I-0001";
        assertThat(framework(masked.substring(1))).isEqualTo("a".repeat(27) + " [id]");
        assertThat(ManifestText.refusal(ManifestText.HEADER + ManifestText.test("pkg.A.t()", text("framework", masked))).field())
                .contains("framework");
    }

    private static @Nullable String framework(String json) {
        return ManifestText.readTest(ManifestText.test("pkg.A.t()", text("framework", json))).framework();
    }

    private static String text(String field, String json) {
        return ",\"" + field + "\":\"" + json + "\"";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7721")
    @Test
    @DisplayName("the tool of a manifest is one clean line of at most 100 characters: blank is none, ids are masked, a control or format character is refused")
    void theToolIsOneCleanLine() {
        assertThat(tool(" ")).isNull();
        assertThat(tool(" runner of ACME-T-0001 ")).isEqualTo("runner of [id]");
        for (String bad : List.of("\\t", "run\\u0000ner", "run\\u202Ener", "r".repeat(101))) {
            IngestFormatException refused = ManifestText.refusal(headerOf(bad));
            assertThat(refused.problem()).as(bad).isEqualTo(IngestProblem.BAD_FIELD);
            assertThat(refused.line()).isEqualTo(1L);
            assertThat(refused.field()).as(bad).contains("tool");
        }
    }

    private static @Nullable String tool(String json) {
        return ((TestRecord.Header) ManifestText.read(headerOf(json) + ManifestText.test("pkg.A.t1", "")).getFirst()).tool();
    }

    private static String headerOf(String json) {
        return "{\"format_version\":3,\"kind\":\"header\",\"suite\":\"backend\"" + text("tool", json) + "}\n";
    }
}
