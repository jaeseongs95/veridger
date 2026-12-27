// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.Positive;
import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Between;
import org.veridger.domain.validation.Consistent;
import org.veridger.domain.validation.SelfConsistent;

/** Shared assertions of the domain tests. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Expect {

    /** The one validation engine of the tests, open until the JVM ends: safe for many threads, and costly to build. */
    private static final ValidatorFactory VALIDATORS = Validation.byDefaultProvider().configure()
            .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory();

    /** What the constraints say against a record that is about to be stored, as the ledger answers it; empty when it may be stored. */
    public static List<ValidationIssue> brokenRules(Object record) {
        return VALIDATORS.getValidator().validate(record).stream().flatMap(violation -> issues(violation).stream()).toList();
    }

    private static List<ValidationIssue> issues(ConstraintViolation<?> violation) {
        Annotation constraint = violation.getConstraintDescriptor().getAnnotation();
        if (constraint instanceof Consistent && violation.getLeafBean() instanceof SelfConsistent bean) {
            return bean.inconsistencies();
        }
        if (constraint instanceof Between range) {
            return List.of(new ValidationIssue(range.path().isEmpty() ? property(violation) : range.path(), ValidationReason.OUT_OF_RANGE,
                    List.of(Long.toString(range.min()), Long.toString(range.max()))));
        }
        if (constraint instanceof Positive) {
            return List.of(new ValidationIssue(property(violation), ValidationReason.MUST_BE_POSITIVE, List.of()));
        }
        throw new AssertionError("a constraint that no test reads yet: " + constraint);
    }

    private static String property(ConstraintViolation<?> violation) {
        return violation.getPropertyPath().toString().replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
    }

    /** Asserts that a record may not be stored, because of {@code reason} at {@code path}. */
    public static void assertNotStorable(Object record, String path, ValidationReason reason) {
        assertThat(brokenRules(record)).as("the constraints against %s", record)
                .extracting(ValidationIssue::path, ValidationIssue::reason).contains(tuple(path, reason));
    }

    /** The call fails with a {@link LedgerException} that carries {@code code}. */
    public static LedgerException failsWith(ErrorCode code, ThrowingCallable call) {
        LedgerException[] caught = new LedgerException[1];
        assertThatThrownBy(call).isInstanceOfSatisfying(LedgerException.class, e -> {
            assertThat(e.code()).as("code of %s", e).isEqualTo(code);
            caught[0] = e;
        });
        return caught[0];
    }

    /** Asserts that the call fails with a {@link LedgerException} that carries {@code code}. */
    public static void assertFailsWith(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(LedgerException.class,
                e -> assertThat(e.code()).as("code of %s", e).isEqualTo(code));
    }

    public static LedgerException invalid(ThrowingCallable call) {
        return failsWith(ValidationCode.VALIDATION_FAILED, call);
    }
}
