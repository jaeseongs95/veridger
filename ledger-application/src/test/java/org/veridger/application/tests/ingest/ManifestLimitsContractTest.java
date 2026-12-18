// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.write.TestResultsOperation;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The limits that the server reads a manifest with are the ones of the shared contract vectors the producers are held to. */
class ManifestLimitsContractTest {

    @Test
    @DisplayName("TCM-ING-LIM the reader and the case rules of the server use the limits of adapters/contract/manifest-vectors.json")
    void theServerLimitsFollowTheContractVectors() throws IOException {
        JsonNode limits;
        try (InputStream in = ManifestLimitsContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("manifest-vectors.json on the test classpath").isNotNull();
            limits = JsonMapper.builder().build().readTree(in).get("limits");
        }
        assertThat(TestNdjsonReader.FORMAT_VERSION).isEqualTo(limits.get("formatVersion").asInt());
        assertThat(TestCaseKey.MAX_BYTES).isEqualTo(limits.get("maxKeyBytes").asInt());
        assertThat(TestCaseText.MAX_TITLE).isEqualTo(limits.get("maxTitleChars").asInt());
        assertThat(TestCaseText.MAX_PURPOSE).isEqualTo(limits.get("maxPurposeChars").asInt());
        assertThat(TestCaseText.MAX_PRECONDITIONS).isEqualTo(limits.get("maxPreconditionsChars").asInt());
        assertThat(TestCaseText.MAX_STEPS).isEqualTo(limits.get("maxStepsChars").asInt());
        assertThat(TestCaseText.MAX_EXPECTED_RESULT).isEqualTo(limits.get("maxExpectedResultChars").asInt());
        assertThat(TestCaseText.MAX_PATH).isEqualTo(limits.get("maxPathChars").asInt());
        assertThat(TestCaseText.MAX_TAG_COUNT).isEqualTo(limits.get("maxTagCount").asInt());
        assertThat(TestCaseText.MAX_TAGS).isEqualTo(limits.get("maxTagsJoinedChars").asInt());
        assertThat(TestCaseText.MAX_FRAMEWORK).isEqualTo(limits.get("maxFrameworkChars").asInt());
        assertThat(TestResultsOperation.MAX_MESSAGE).isEqualTo(limits.get("maxMessageChars").asInt());
    }
}
