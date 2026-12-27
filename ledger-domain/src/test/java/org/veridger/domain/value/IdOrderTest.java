// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class IdOrderTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8157")
    @Test
    @DisplayName("ids with the same part before the number come in the order of the numbers, also past 9999")
    void idsComeInTheOrderOfTheirNumbers() {
        assertThat(Stream.of("ACME-TC-UNIT-0001", "ACME-TC-INT-10000", "ACME-TC-INT-9999", "ACME-TC-INT-2000", "ACME-TC-INT-10001")
                .sorted(IdOrder.BY_NUMBER))
                .containsExactly("ACME-TC-INT-2000", "ACME-TC-INT-9999", "ACME-TC-INT-10000", "ACME-TC-INT-10001", "ACME-TC-UNIT-0001");
    }
}
