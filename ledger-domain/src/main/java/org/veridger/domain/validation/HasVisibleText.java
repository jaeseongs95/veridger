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
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.VisibleText;

/**
 * A text of which a reader sees something, by the rules of {@link VisibleText}: no character that a field of its lines may not
 * hold (the reason {@code CONTAINS_CONTROL_CHAR}), not missing, and more than white space, blank fillers and combining marks
 * (the reason {@code REQUIRED}). The value is judged as it is and never cleaned.
 */
@Documented
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = HasVisibleText.Check.class)
public @interface HasVisibleText {

    String message() default "{reason.REQUIRED}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    /** Whether the field holds many lines: only then may the text hold line feeds and tabs. */
    boolean multiLine() default false;

    /** Whether the field may be left out: then a missing text is right too, but never one that shows nothing. */
    boolean optional() default false;

    /** Asks {@link VisibleText}. */
    final class Check implements ConstraintValidator<HasVisibleText, String> {

        private boolean multiLine;
        private boolean optional;

        @Override
        public void initialize(HasVisibleText constraint) {
            multiLine = constraint.multiLine();
            optional = constraint.optional();
        }

        @Override
        public boolean isValid(@Nullable String value, ConstraintValidatorContext context) {
            if (value == null) {
                return optional;
            }
            if (VisibleText.firstDisallowed(value, multiLine) >= 0) {
                context.disableDefaultConstraintViolation();
                context.buildConstraintViolationWithTemplate("{" + ValidationReason.CONTAINS_CONTROL_CHAR.messageKey() + "}")
                        .addConstraintViolation();
                return false;
            }
            return VisibleText.hasVisibleGlyph(value);
        }
    }
}
