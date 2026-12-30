// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class FilterValuesTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8682")
    @DisplayName("여러 값 필터는 빈 값과 중복을 빼고 순서를 하나로 맞춘다")
    void givenValuesDoNotDependOnTheOrderOfTheAddress() {
        assertThat(FilterValues.given(Arrays.asList("RESOLVED", " ", null, " OPEN ", "RESOLVED")))
                .containsExactly("OPEN", "RESOLVED");
        assertThat(FilterValues.given(null)).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8683")
    @DisplayName("값이 없거나 하나인 필터의 커서 키는 값 하나를 받던 때와 같다")
    void cursorKeyOfNoneAndOneIsAsBefore() {
        assertThat(FilterValues.shown(List.of())).isNull();
        assertThat(FilterValues.shown(List.of("OPEN"))).isEqualTo("OPEN");
        assertThat(FilterValues.shown(List.of("OPEN", "RESOLVED"))).isEqualTo(List.of("OPEN", "RESOLVED"));
    }
}
