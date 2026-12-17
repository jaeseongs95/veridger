// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The texts of a work rule. */
class WorkRuleTextTest {

    private static void assertSingleReason(ValidationException e, String field, ValidationReason reason) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo(field);
        assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.textValidationBoundaries()")
    @DisplayName("WorkRuleText enforces required/blank/length bounds and field-specific reason validation")
    void textValidationBoundaries() {
        assertThatThrownBy(() -> WorkRuleText.requiredTitle(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "title", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRuleText.requiredTitle("   \t  "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "title", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRuleText.requiredBody(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "body", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRuleText.requiredBody("  \n  "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "body", ValidationReason.REQUIRED));

        assertThat(WorkRuleText.optionalSourceQuote(null)).isNull();
        assertThat(WorkRuleText.optionalSourceQuote("   ")).isNull();
        assertThat(WorkRuleText.optionalAdrRef(null)).isNull();

        assertThatThrownBy(() -> WorkRuleText.requiredSetName(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "name", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> WorkRuleText.requiredSetName("  "))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertSingleReason(e, "name", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.REASON_INVALID));
        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", "x".repeat(WorkRuleText.MAX_REASON + 1)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ValidationCode.REASON_INVALID));
        assertThat(WorkRuleText.optionalWaivedReason("   ")).isNull();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainTest.textBounds()")
    @DisplayName("Text bounds enforce character counts and normalization")
    void textBounds() {
        assertThat(WorkRuleText.requiredTitle("a".repeat(200))).hasSize(200);
        assertThatThrownBy(() -> WorkRuleText.requiredTitle("a".repeat(201)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredBody("b".repeat(4000))).hasSize(4000);
        assertThatThrownBy(() -> WorkRuleText.requiredBody("b".repeat(4001)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.optionalSourceQuote("c".repeat(4000))).hasSize(4000);
        assertThatThrownBy(() -> WorkRuleText.optionalSourceQuote("c".repeat(4001)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.optionalAdrRef("DEMO-ADR-0001")).isEqualTo("DEMO-ADR-0001");
        assertThat(WorkRuleText.optionalAdrRef("  ")).isNull();
        assertThatThrownBy(() -> WorkRuleText.optionalAdrRef("not-an-adr"))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredSetName("Shared Set")).isEqualTo("Shared Set");
        assertThatThrownBy(() -> WorkRuleText.requiredSetName("n".repeat(101)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredReason("reason", "Valid reason text here")).isEqualTo("Valid reason text here");
        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", "short"))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).code())
                .isEqualTo(ValidationCode.REASON_INVALID);
        assertThat(WorkRuleText.optionalWaivedReason(null)).isNull();
        assertThat(WorkRuleText.optionalWaivedReason("Waived because offline test host")).isNotNull();
        assertThatThrownBy(() -> WorkRuleText.optionalWaivedReason("short"))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).code())
                .isEqualTo(ValidationCode.VALIDATION_FAILED);
    }
}
