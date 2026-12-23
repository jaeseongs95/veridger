// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.validation;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jspecify.annotations.Nullable;

/** The values of the record agree with each other: {@link SelfConsistent#inconsistencies()} is empty. */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = Consistent.Check.class)
public @interface Consistent {

    /** Not read: the failure is made of the issues that the record names. */
    String message() default "{consistent}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    /** Asks the record. */
    final class Check implements ConstraintValidator<Consistent, SelfConsistent> {

        @Override
        public boolean isValid(@Nullable SelfConsistent value, ConstraintValidatorContext context) {
            return value == null || value.inconsistencies().isEmpty();
        }
    }
}
