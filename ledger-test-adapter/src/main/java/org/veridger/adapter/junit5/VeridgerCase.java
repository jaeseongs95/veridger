// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The numbers of the test cases that a test method checks, for example {@code @VeridgerCase("SHOP-TC-UNIT-0001")}. The server
 * issues a number when the test case is created; the title, the purpose and everything else of the case stay on the server.
 *
 * <p>One method may check several test cases, but a test case belongs to one method: two methods with the same number are
 * refused with both names. Every run of the method (the rows of a parameterized test, the repetitions, the dynamic tests and
 * the subclasses that inherit it) gives a part of the result of its test cases.
 *
 * <p>The static scan ({@code ledger-cli tests-scan}) reads the numbers without compiling, so each one is a string literal or a
 * string constant of the same file.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface VeridgerCase {

    /**
     * One number or more, each exactly as the server issued it and none twice. The kind in a number is the one that the class
     * states with {@link VeridgerKind}.
     */
    String[] value();
}
