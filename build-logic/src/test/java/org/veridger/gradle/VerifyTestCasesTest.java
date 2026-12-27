// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class VerifyTestCasesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8295")
    @Test
    @DisplayName("a test of a manifest without the number of a test case is named, and the tests with a number and the header are not")
    void aTestWithoutACaseIsNamed() {
        assertThat(VerifyTestCases.testsWithoutCase(List.of(
                "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"t\",\"suite\":\"java\"}",
                "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a.T.numbered()\",\"case_kind\":\"UNIT\",\"case_ids\":[\"SHOP-TC-UNIT-0001\"]}",
                "{\"format_version\":3,\"kind\":\"test\",\"name\":\"a.T.bare()\",\"case_kind\":\"UNIT\",\"case_ids\":[]}")))
                .containsExactly("a.T.bare()");
    }
}
