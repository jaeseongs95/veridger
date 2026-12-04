// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.value.TextRule;

class TextRuleNormalizedTest {

    @Test
    @DisplayName("I0183-02: normalized strips Unicode white space of a trimmed field as optional does, keeps an untrimmed field and checks no length")
    void normalizedIsTheNormalizationOfOptional() {
        String padded = "　  v1.0\t　";
        assertThat(TextRule.MILESTONE_NAME.normalized(padded)).isEqualTo("v1.0")
                .isEqualTo(TextRule.MILESTONE_NAME.optional(padded));
        assertThat(TextRule.MILESTONE_NAME.normalized(null)).isNull();
        assertThat(TextRule.MILESTONE_NAME.normalized("　  ")).isNull();
        assertThat(TextRule.TITLE.normalized(" a ")).isEqualTo(" a ");

        String tooLong = "m".repeat(TextRule.MILESTONE_NAME.max() + 1);
        assertThat(TextRule.MILESTONE_NAME.normalized(" " + tooLong + " ")).isEqualTo(tooLong);
        assertThatThrownBy(() -> TextRule.MILESTONE_NAME.optional(tooLong)).isInstanceOf(ValidationException.class);
    }
}
