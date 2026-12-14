// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeAttributes;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;

/**
 * Boundary tests for domain attribute formats, code attribute slots, common code defaults, work-rule history scopes,
 * and CI session author recognition.
 */
class DomainModelsAndRulesBoundaryTest {

    @Test
    @DisplayName("CodeAttributes enforces slot count, length limits, varargs padding, and group checks")
    void codeAttributesEnforcesSlotCountLengthAndGroupChecks() {
        assertThatThrownBy(() -> new CodeAttributes(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("10");
        assertThatThrownBy(() -> new CodeAttributes(List.of("only-one")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("10");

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

    @Test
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

    @Test
    @DisplayName("HistoryEntity maps work-rule entity create and update scopes accurately")
    void historyEntityWorkRuleScopes() {
        assertThat(HistoryEntity.RULE.createScope()).isEqualTo(Scope.RULE_PUBLISH);
        assertThat(HistoryEntity.RULE_PROPOSAL.createScope()).isEqualTo(Scope.RULE_PROPOSE);
        assertThat(HistoryEntity.RULE_ACK.createScope()).isEqualTo(Scope.RULE_PROPOSE);

        assertThat(HistoryEntity.RULE.updateScope()).isEqualTo(Scope.RULE_PUBLISH);
        assertThat(HistoryEntity.RULE_PROPOSAL.updateScope()).isEqualTo(Scope.RULE_PUBLISH);
        assertThat(HistoryEntity.RULE_ACK.updateScope()).isEqualTo(Scope.RULE_PROPOSE);
    }

    @Test
    @DisplayName("CommonCode canonical constructor normalizes null attributes to CodeAttributes.NONE")
    void commonCodeNormalizesNullAttributes() {
        CommonCode code = new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", "Web",
                null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER, null);
        assertThat(code.attributes()).isEqualTo(CodeAttributes.NONE);
    }

    @Test
    @DisplayName("AuthorId.isCiSessionId recognizes ci and ci-oidc namespaces and rejects all other authors")
    void authorIdRecognizesCiNamespaces() {
        assertThat(AuthorId.isCiSessionId("ci:tok-1")).isTrue();
        assertThat(AuthorId.isCiSessionId("ci-oidc:policy-1")).isTrue();
        assertThat(AuthorId.isCiSessionId("claude:sess-1")).isFalse();
        assertThat(AuthorId.isCiSessionId("oauth:conn-1")).isFalse();
        assertThat(AuthorId.isCiSessionId("user:owner")).isFalse();
        assertThat(AuthorId.isCiSessionId(null)).isFalse();
        assertThat(AuthorId.isCiSessionId("invalid-no-colon")).isFalse();
    }
}
