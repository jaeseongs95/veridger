// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The kind of the tests of a class, for example {@code @VeridgerKind("INT")}. Every top-level test class needs one, also when
 * none of its tests has a test case number: without it no manifest is written, and the static scan fails.
 *
 * <p>A class has one kind. Its methods and its nested classes cannot change it, so tests of two kinds stand in two classes. A
 * subclass inherits the kind of its superclass unless it states its own, and the tests of an abstract superclass have the kind
 * of the class that runs them. The number of a test case ({@link VeridgerCase}) holds its kind too, and both must be the same.
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface VeridgerKind {

    /**
     * The code of a test case kind as the server has it: upper case letters, digits and {@code _}, starting with a letter, at
     * most 32 characters.
     */
    String value();
}
