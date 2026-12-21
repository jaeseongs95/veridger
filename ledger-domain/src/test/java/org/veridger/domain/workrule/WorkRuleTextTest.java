// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.attestation.ProductVersion;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Reason;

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
        assertThatThrownBy(() -> WorkRuleText.requiredTitle("   \u3000  "))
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
        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", "x".repeat(Reason.MAX + 1)))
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

    @Test
    @DisplayName("work rule texts follow the visible-text policy: a title and a set name are one visible line, no field holds "
            + "a control or bidirectional character")
    void theTextsFollowTheVisibleTextPolicy() {
        String hangulFiller = Character.toString(0x3164);
        assertThatThrownBy(() -> WorkRuleText.requiredTitle(hangulFiller))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));
        for (String title : List.of("x\n### OTHER-R-0001 (v1): forged", "a\u202Eb", "a\tb")) {
            assertThatThrownBy(() -> WorkRuleText.requiredTitle(title))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR));
        }
        assertThatThrownBy(() -> WorkRuleText.requiredSetName("a\nb")).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> WorkRuleText.requiredBody("ok\u200Bok")).isInstanceOfSatisfying(ValidationException.class,
                e -> assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+200B"));
        assertThatThrownBy(() -> WorkRuleText.optionalSourceQuote("q\u0007")).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", "a long enough\u202E reason"))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredTitle(hangulFiller + " Test first \u3000")).isEqualTo("Test first");
        assertThat(WorkRuleText.requiredBody("line 1\r\n\tline 2")).isEqualTo("line 1\n\tline 2");
        assertThat(WorkRuleText.optionalSourceQuote(hangulFiller)).isNull();
    }

    @Test
    @DisplayName("a control character at an edge of a work rule text is refused, never stripped away, and a waiver reason is held to the reason rule")
    void controlCharactersAtEdgesAreRefused() {
        for (String title : List.of("\u000BTitle", "Title\u001F", "   \t  ", "Title\r")) {
            assertThatThrownBy(() -> WorkRuleText.requiredTitle(title)).as(title)
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertSingleReason(e, "title", ValidationReason.CONTAINS_CONTROL_CHAR));
        }
        assertThatThrownBy(() -> WorkRuleText.requiredSetName("\u001CSet"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "name", ValidationReason.CONTAINS_CONTROL_CHAR));
        assertThatThrownBy(() -> WorkRuleText.optionalAdrRef("DEMO-ADR-0001\u000B"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "adr_ref", ValidationReason.CONTAINS_CONTROL_CHAR));
        assertThatThrownBy(() -> WorkRuleText.requiredBody("\u000Bbody"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "body", ValidationReason.CONTAINS_CONTROL_CHAR));
        String hangulFiller = Character.toString(0x3164);
        assertThat(WorkRuleText.requiredTitle("Cafe\u0301")).isEqualTo("Café");
        assertThat(WorkRuleText.optionalWaivedReason(hangulFiller + "\u3000")).isNull();
        assertThatThrownBy(() -> WorkRuleText.optionalWaivedReason(hangulFiller.repeat(12) + "\u202E"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "rules_waived_reason", ValidationReason.CONTAINS_CONTROL_CHAR));
        assertThatThrownBy(() -> WorkRuleText.requiredReason("rules_waived_reason", hangulFiller.repeat(12)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "rules_waived_reason", ValidationReason.MUST_BE_CHARS_RANGE));
    }

    @Test
    @DisplayName("the hook version that work rules require is the first release of the running major version, so a hook of the same "
            + "major version qualifies and one of an earlier major does not")
    void theRequiredHookVersionIsTheFirstOfTheRunningMajor() {
        assertThat(WorkRuleText.MIN_HOOK_VERSION).isEqualTo(ProductVersion.current().major() + ".0.0");
        assertThat(ProductVersion.parse(WorkRuleText.MIN_HOOK_VERSION)).hasValueSatisfying(version -> {
            assertThat(version.major()).isEqualTo(ProductVersion.current().major());
            assertThat(version.minor()).isZero();
            assertThat(version.patch()).isZero();
        });
    }
}
