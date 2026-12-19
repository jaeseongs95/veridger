// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The formats of the attribute slots of a code. */
class AttributeFormatTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.attributeFormatNormalizesAndRejectsAllFormats()")
    @DisplayName("AttributeFormat normalizes FLAG, INTEGER, DATE, TEXT, CODE, and null values and rejects invalid inputs")
    void attributeFormatNormalizesAndRejectsAllFormats() {
        assertThat(AttributeFormat.INTEGER.normalize("count", null)).isNull();
        assertThat(AttributeFormat.INTEGER.normalize("count", " 0042 ")).isEqualTo("42");
        assertThat(AttributeFormat.INTEGER.normalize("count", "-007")).isEqualTo("-7");
        assertThat(AttributeFormat.INTEGER.normalize("count", "+15")).isEqualTo("15");
        assertThatThrownBy(() -> AttributeFormat.INTEGER.normalize("count", "not-a-number"))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.NOT_AN_INTEGER));

        assertThat(AttributeFormat.DATE.normalize("due", " 2026-12-13 ")).isEqualTo("2026-12-13");
        assertThatThrownBy(() -> AttributeFormat.DATE.normalize("due", "2026-02-30"))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.NOT_A_DATE));

        assertThat(AttributeFormat.FLAG.normalize("flag", " n ")).isEqualTo(AttributeFormat.NO);
        assertThat(AttributeFormat.TEXT.normalize("note", "free text")).isEqualTo("free text");
        assertThat(AttributeFormat.CODE.normalize("kind", "SOFTWARE")).isEqualTo("SOFTWARE");
    }
}
