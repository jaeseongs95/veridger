// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.TestKindMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The kind that the backfill gives an older case against the shared contract vectors of the producers: a case whose kind a producer
 * takes from the path of its file keeps that kind, so the first sync after the upgrade does not find it under another one.
 */
class InferredKindContractTest {

    @ParameterizedTest
    @ValueSource(strings = {"java", "js", "python"})
    @DisplayName("the backfill gives the test refs of adapters/contract/manifest-vectors.json the kind their producers give the path")
    void theBackfillAgreesWithTheProducers(String language) throws IOException {
        JsonNode testRefs;
        try (InputStream in = InferredKindContractTest.class.getResourceAsStream("/manifest-vectors.json")) {
            assertThat(in).as("manifest-vectors.json on the test classpath").isNotNull();
            testRefs = JsonMapper.builder().build().readTree(in).get("testRefs");
        }
        TestKindMap kinds = TestKindMap.parse(testRefs.get("kindMap").asString());
        int compared = 0;
        for (JsonNode source : testRefs.get(language)) {
            String path = source.get("path").asString();
            String kindOfPath = kinds.kindOf(path);
            for (JsonNode testCase : source.get("cases")) {
                // a kind that the source declares is known to the producer only
                if (kindOfPath.equals(testCase.get("kind").asString())) {
                    String testRef = testCase.get("testRef").asString();
                    assertThat(TestCaseV17Renumbering.inferKind("", testRef, path, null)).as("%s in %s", testRef, path)
                            .isEqualTo(kindOfPath);
                    compared++;
                }
            }
        }
        assertThat(compared).as("cases of %s whose kind comes from the path", language).isGreaterThanOrEqualTo(4);
    }
}
