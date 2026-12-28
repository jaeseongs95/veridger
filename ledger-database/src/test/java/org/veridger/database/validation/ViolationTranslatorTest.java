// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.validation;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Set;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Between;

/** The paths of the violations of one element of a request. */
@VeridgerKind("UNIT")
class ViolationTranslatorTest {

    private record Element(@Between(min = 1, max = 5) int maxRows, @Between(min = 1, max = 5, path = "defaultExpiryDays") int days) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8067")
    @Test
    @DisplayName("the path that a constraint names itself stands behind the prefix of the element as the path of a property does")
    void aNamedPathStandsBehindThePrefix() {
        Set<ConstraintViolation<Element>> violations;
        try (ValidatorFactory validators = Validation.byDefaultProvider().configure()
                .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory()) {
            violations = validators.getValidator().validate(new Element(0, 6));
            assertThat(validators.getValidator().validate(new Element(1, 5))).isEmpty();
        }

        assertThat(new ViolationTranslator().translate(violations).below("ops[2]").issues()).containsExactly(
                outOfRange("ops[2].defaultExpiryDays"), outOfRange("ops[2].max_rows"));
        assertThat(new ViolationTranslator().translate(violations).issues()).containsExactly(
                outOfRange("defaultExpiryDays"), outOfRange("max_rows"));
    }

    private static ValidationIssue outOfRange(String path) {
        return new ValidationIssue(path, ValidationReason.OUT_OF_RANGE, List.of("1", "5"));
    }
}
