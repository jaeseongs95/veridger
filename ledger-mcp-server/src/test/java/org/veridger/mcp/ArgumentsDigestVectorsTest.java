// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.testing.ContractVectors;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCW-047: the digest of the arguments that the server computes for the call it received is the digest that the hook signs.
 * The hook and the server are two programs that compute it with the one {@link ArgumentsDigest}; both are tested against the
 * vectors of {@code contract/arguments-digest-vectors.json} (the hook side runs the same file), so a change of what "the same
 * arguments" means in one of them cannot go unnoticed. The server reads the arguments the way the MCP SDK hands them to a tool:
 * a JSON object as a map of the Jackson types (an integer, a double, a text, a list, a map).
 */
@VeridgerKind("UNIT")
class ArgumentsDigestVectorsTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final TypeReference<LinkedHashMap<String, Object>> OBJECT = new TypeReference<>() {
    };

    static Stream<Arguments> vectors() {
        JsonNode file = MAPPER.readTree(ContractVectors.read(ContractVectors.ARGUMENTS_DIGESTS));
        List<Arguments> cases = new java.util.ArrayList<>();
        file.path("vectors").forEach(vector -> cases.add(Arguments.argumentSet(vector.path("name").stringValue(), vector)));
        return cases.stream();
    }

    private static Map<String, Object> argumentsOf(JsonNode vector) {
        if (vector.has("chunk")) {
            JsonNode chunk = vector.path("chunk");
            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("uploadId", chunk.path("uploadId").stringValue());
            arguments.put("sequence", chunk.path("sequence").intValue());
            arguments.put("data", chunk.path("unit").stringValue().repeat(chunk.path("units").intValue()));
            return arguments;
        }
        return MAPPER.readValue(vector.path("arguments").stringValue(), OBJECT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6565")
    @ParameterizedTest
    @MethodSource("vectors")
    @DisplayName("MCW-047 the server computes, from the arguments as the SDK hands them over, the digest of the contract vector (the hook signs the same)")
    void theServerComputesTheVectorDigest(JsonNode vector) {
        assertThat(ArgumentsDigest.of(argumentsOf(vector))).isEqualTo(vector.path("digest").stringValue());
    }
}
