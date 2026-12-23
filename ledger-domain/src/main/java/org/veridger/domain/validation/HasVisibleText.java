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
import org.veridger.domain.value.VisibleText;

/**
 * A text of which a reader sees something, by the rules of {@link VisibleText}: not missing, and more than white space, blank
 * fillers, combining marks and characters that no text field may hold.
 */
@Documented
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = HasVisibleText.Check.class)
public @interface HasVisibleText {

    String message() default "{reason.REQUIRED}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    /** Asks {@link VisibleText}. */
    final class Check implements ConstraintValidator<HasVisibleText, String> {

        @Override
        public boolean isValid(@Nullable String value, ConstraintValidatorContext context) {
            return VisibleText.clipped(value, true, Integer.MAX_VALUE) != null;
        }
    }
}
