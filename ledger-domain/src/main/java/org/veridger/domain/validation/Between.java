// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.validation;

import jakarta.validation.Constraint;
import jakarta.validation.OverridesAttribute;
import jakarta.validation.Payload;
import jakarta.validation.ReportAsSingleViolation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A whole number from {@link #min} to {@link #max}: {@link Min} and {@link Max} as one constraint, so that the failure names both
 * bounds (the reason {@code OUT_OF_RANGE}). A missing value is valid.
 */
@Documented
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = {})
@Min(0)
@Max(0)
@ReportAsSingleViolation
public @interface Between {

    String message() default "{reason.OUT_OF_RANGE}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    @OverridesAttribute(constraint = Min.class, name = "value")
    long min();

    @OverridesAttribute(constraint = Max.class, name = "value")
    long max();

    /** The path of the failure when it is not the wire name of the property: the name of the form field that the value comes from. */
    String path() default "";
}
