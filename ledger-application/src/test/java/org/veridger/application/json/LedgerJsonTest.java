// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7647")
    @Test
    @DisplayName("A document of the type is read")
    void aDocumentIsRead() {
        assertThat(json.read("[\"a\",\"b\"]", String[].class)).containsExactly("a", "b");
    }
}
