// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The value of this argument is one of the constants of closed sets of the domain. The schema carries them as its
 * enumeration and a value outside them is refused before the tool runs, unless {@link #readByTheTool()} says otherwise. A set that has a wire token uses it,
 * otherwise the constant name is the value.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
public @interface Choice {

    /** The enums whose constants make the set, in order. */
    Class<? extends Enum<?>>[] from();

    /** Fixed literal values included before the enum constants (e.g. filter shorthands such as {@code valid}, {@code all}). */
    String[] fixed() default {};

    /** When not empty, only the constants of {@link #from()} with these names. */
    String[] only() default {};

    /**
     * Whether the tool itself reads the value and refuses what it does not know. The schema then shows the values, and a spelling that
     * the tool has always taken besides them, such as another case, stays valid.
     */
    boolean readByTheTool() default false;

    /** Whether the verification states (VERIFIED, MET, NOT_MET) are part of the set. */
    Verification verification() default Verification.INCLUDED;

    /** Treatment of the verification states of lifecycle enums. */
    enum Verification {
        INCLUDED, EXCLUDED
    }
}
