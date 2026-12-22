// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;

/** The attributes of a common code. */
class CodeAttributesTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.codeAttributesEnforcesSlotCountLengthAndGroupChecks()")
    @DisplayName("CodeAttributes enforces slot count, length limits, varargs padding, and group checks")
    void codeAttributesEnforcesSlotCountLengthAndGroupChecks() {
        for (List<@Nullable String> notTenSlots : Arrays.<@Nullable List<@Nullable String>>asList(null, List.of("only-one"))) {
            assertThatThrownBy(() -> new CodeAttributes(notTenSlots)).as("%s", notTenSlots)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("10");
        }

        CodeAttributes padded = CodeAttributes.of("Y", "extra");
        assertThat(padded.get(1)).isEqualTo("Y");
        assertThat(padded.get(2)).isEqualTo("extra");
        assertThat(padded.get(3)).isNull();
        assertThat(padded.present()).containsExactly(
                java.util.Map.entry("atrb01", "Y"),
                java.util.Map.entry("atrb02", "extra"));

        String tooLong = "x".repeat(TextRule.CODE_ATTRIBUTE.max() + 1);
        assertThatThrownBy(() -> CodeAttributes.of("ok", tooLong))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> {
                    ValidationException ve = (ValidationException) ex;
                    assertThat(ve.issues()).singleElement().satisfies(issue -> {
                        assertThat(issue.path()).isEqualTo("atrb02");
                        assertThat(issue.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
                    });
                });

        // Optional declared slot with null value passes through checkedFor unchanged
        CodeAttributes optionalMissing = CodeAttributes.NONE.checkedFor(CodeGroup.PROJECT_KIND);
        assertThat(optionalMissing.get(CodeGroup.TEST_CASES_SUGGESTION_SLOT)).isNull();

        CodeAttributes normalizedFlag = CodeAttributes.of(" y ").checkedFor(CodeGroup.PROJECT_KIND);
        assertThat(normalizedFlag.get(1)).isEqualTo(AttributeFormat.YES);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.commonCodeNormalizesNullAttributes()")
    @DisplayName("CommonCode canonical constructor normalizes null attributes to CodeAttributes.NONE")
    void commonCodeNormalizesNullAttributes() {
        CommonCode code = new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", "Web",
                null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER, null);
        assertThat(code.attributes()).isEqualTo(CodeAttributes.NONE);
    }

    @Test
    @DisplayName("CommonCode English text without a visible glyph falls back to the Korean text, as the text rule judges blank")
    void commonCodeEnglishTextFallsBackWhenItHasNoVisibleGlyph() {
        CommonCode filler = new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", Character.toString(0x3164),
                "웹 설명", "\u00A0", 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        assertThat(filler.nameEn()).isEqualTo("웹");
        assertThat(filler.descriptionEn()).isEqualTo("웹 설명");

        CommonCode given = new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", " Web ",
                "웹 설명", "Web text", 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        assertThat(given.nameEn()).isEqualTo("Web");
        assertThat(given.descriptionEn()).isEqualTo("Web text");
    }
}
