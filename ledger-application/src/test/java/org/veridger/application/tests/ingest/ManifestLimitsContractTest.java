// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.value.TestCaseText;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The limits that the server reads a manifest with are the ones of the shared contract vectors the producers are held to. */
@VeridgerKind("UNIT")
class ManifestLimitsContractTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7702")
    @Test
    @DisplayName("TCM-ING-LIM the reader and the case rules of the server use the limits of adapters/contract/manifest-vectors.json")
    void theServerLimitsFollowTheContractVectors() throws IOException {
        JsonNode limits;
        try (InputStream in = ManifestLimitsContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("manifest-vectors.json on the test classpath").isNotNull();
            limits = JsonMapper.builder().build().readTree(in).get("limits");
        }
        assertThat(TestNdjsonReader.FORMAT_VERSION).isEqualTo(limits.get("formatVersion").asInt());
        assertThat(IngestLimits.MAX_CASES).isEqualTo(limits.get("maxTests").asInt());
        assertThat(TestNdjsonReader.MAX_TOOL).isEqualTo(limits.get("maxToolChars").asInt());
        assertThat(TestNames.MAX_BYTES).isEqualTo(limits.get("maxNameBytes").asInt());
        assertThat(TestNames.MAX_LABEL).isEqualTo(limits.get("maxSuiteChars").asInt());
        assertThat(TestNdjsonReader.MAX_CASE_IDS).isEqualTo(limits.get("maxCaseIds").asInt());
        assertThat(TestCaseText.MAX_PATH).isEqualTo(limits.get("maxPathChars").asInt());
        assertThat(TestCaseText.MAX_FRAMEWORK).isEqualTo(limits.get("maxFrameworkChars").asInt());
        assertThat(ResultMessage.MAX_CHARS).isEqualTo(limits.get("maxMessageChars").asInt());
        assertThat(ResultMessage.MAX_PART_CHARS).isEqualTo(limits.get("maxPartMessageChars").asInt());
        assertThat(TestCaseResult.MAX_PARTS).isEqualTo(limits.get("maxParts").asInt());
        assertThat(TestCaseResult.MAX_ATTEMPTS).isEqualTo(limits.get("maxAttempts").asInt());
    }
}
