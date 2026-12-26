// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.JsonDocument;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class LedgerJsonTest {

    private final LedgerJson json = new LedgerJson(JsonMapper.builder().build());

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7646")
    @ParameterizedTest
    @ValueSource(strings = { "null", " null ", "{" })
    @DisplayName("The JSON text null is refused as a text that is not JSON is, so a read never answers null")
    void aReadNeverAnswersNull(String text) {
        assertThatThrownBy(() -> json.read(text, Map.class)).satisfies(failedWith(InfrastructureCode.INTERNAL_ERROR));
        assertThatThrownBy(() -> json.read(JsonDocument.of(text), String[].class))
                .satisfies(failedWith(InfrastructureCode.INTERNAL_ERROR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8039")
    @Test
    @DisplayName("An object that names a member twice is refused, at any depth and in every way the ledger reads JSON")
    void aMemberNamedTwiceIsRefused() {
        for (String text : List.of("{\"a\":1,\"a\":1}", "{\"b\":{\"a\":1,\"c\":2,\"a\":3}}", "[{\"a\":1,\"a\":2}]")) {
            assertThatThrownBy(() -> json.read(text, Object.class)).as(text)
                    .satisfies(failedWith(InfrastructureCode.INTERNAL_ERROR));
            assertThatThrownBy(() -> json.read(text.getBytes(StandardCharsets.UTF_8), Object.class)).as(text)
                    .satisfies(failedWith(InfrastructureCode.INTERNAL_ERROR));
            assertThatThrownBy(() -> json.readStored(text, Object.class, "row 1")).as(text)
                    .isInstanceOf(InfrastructureException.class);
        }
        assertThat(json.read("[{\"a\":1},{\"a\":2}]", Object.class)).isEqualTo(List.of(Map.of("a", 1), Map.of("a", 2)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8040")
    @Test
    @DisplayName("Bytes are read as UTF-8, and bytes that are not UTF-8 are refused instead of replaced")
    void bytesAreReadAsUtf8() {
        assertThat(json.read("[\"é\"]".getBytes(StandardCharsets.UTF_8), String[].class)).containsExactly("é");
        assertThatThrownBy(() -> json.read("[\"é\"]".getBytes(StandardCharsets.ISO_8859_1), String[].class))
                .satisfies(failedWith(InfrastructureCode.INTERNAL_ERROR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7647")
    @Test
    @DisplayName("A document of the type is read")
    void aDocumentIsRead() {
        assertThat(json.read("[\"a\",\"b\"]", String[].class)).containsExactly("a", "b");
    }
}
