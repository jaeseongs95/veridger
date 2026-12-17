// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.TextRule;

/** The texts of a deliverable. */
class DeliverableTest {

    private static void assertRefusedAt(Runnable call, String path) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ValidationException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
            assertThat(failure.issues().getFirst().path()).isEqualTo(path);
            assertThat(failure.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
            assertThat(failure.issues().getFirst().reasonArgs()).containsExactly("300");
        });
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DeliverableTextLimitsTest.deliverableRefLimit()")
    @DisplayName("DOM-029: a deliverable_ref of 300 characters is accepted and one of 301 is VALIDATION_FAILED at deliverable_ref; blank is REQUIRED")
    void deliverableRefLimit() {
        assertThat(TextRule.DELIVERABLE_REF.required("r".repeat(300))).hasSize(300);
        assertThat(TextRule.DELIVERABLE_REF.required("  " + "r".repeat(300) + "  ")).as("the limit is of the trimmed text")
                .hasSize(300);
        assertRefusedAt(() -> TextRule.DELIVERABLE_REF.required("r".repeat(301)), "deliverable_ref");
        assertThatThrownBy(() -> TextRule.DELIVERABLE_REF.required("   ")).isInstanceOfSatisfying(ValidationException.class,
                failure -> assertThat(failure.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DeliverableTextLimitsTest.locationLimit()")
    @DisplayName("DOM-029: a location of 300 characters is accepted and one of 301 is VALIDATION_FAILED at location; blank is no location")
    void locationLimit() {
        assertThat(TextRule.LOCATION.optional("l".repeat(300))).hasSize(300);
        assertRefusedAt(() -> TextRule.LOCATION.optional("l".repeat(301)), "location");
        assertThat(TextRule.LOCATION.optional("   ")).isNull();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DeliverableTextLimitsTest.koreanTextCountsCharacters()")
    @DisplayName("DOM-029: Korean text counts characters, not bytes: 300 Korean characters are accepted for both fields and 301 are refused")
    void koreanTextCountsCharacters() {
        assertThatCode(() -> TextRule.DELIVERABLE_REF.required("가".repeat(300))).doesNotThrowAnyException();
        assertThatCode(() -> TextRule.LOCATION.optional("나".repeat(300))).doesNotThrowAnyException();
        assertRefusedAt(() -> TextRule.DELIVERABLE_REF.required("가".repeat(301)), "deliverable_ref");
        assertRefusedAt(() -> TextRule.LOCATION.optional("나".repeat(301)), "location");
    }
}
