// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** The attribute slots of a code group. */
class CodeAttributeSlotTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.codeAttributeSlotValidatesBoundsAndFormat()")
    @DisplayName("CodeAttributeSlot rejects out-of-range slots and nested CODE format")
    void codeAttributeSlotValidatesBoundsAndFormat() {
        assertThatThrownBy(() -> new CodeAttributeSlot(0, "이름", "Name", AttributeFormat.TEXT, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0");
        assertThatThrownBy(() -> new CodeAttributeSlot(11, "이름", "Name", AttributeFormat.TEXT, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("11");
        assertThatThrownBy(() -> new CodeAttributeSlot(1, "이름", "Name", AttributeFormat.CODE, false))
                .isInstanceOf(IllegalArgumentException.class);

        CodeAttributeSlot slot = new CodeAttributeSlot(10, "메모", "Memo", AttributeFormat.TEXT, true);
        assertThat(slot.column()).isEqualTo("atrb10");
        assertThat(slot.required()).isTrue();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.codeGroupAttributeSlotLookup()")
    @DisplayName("CodeGroup.attributeSlot returns declared slot or empty for undeclared slots")
    void codeGroupAttributeSlotLookup() {
        assertThat(CodeGroup.PROJECT_KIND.attributeSlot(1))
                .isPresent()
                .get()
                .extracting(CodeAttributeSlot::column, CodeAttributeSlot::format)
                .containsExactly("atrb01", AttributeFormat.FLAG);
        assertThat(CodeGroup.PROJECT_KIND.attributeSlot(2)).isEmpty();
        assertThat(CodeGroup.ISSUE_CATEGORY.attributeSlot(1)).isEmpty();
    }
}
