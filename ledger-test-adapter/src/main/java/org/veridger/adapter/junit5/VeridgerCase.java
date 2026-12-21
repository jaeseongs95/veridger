// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Optional lightweight metadata annotation for linking JUnit test methods or classes to Veridger QA test case
 * specifications (case kind, stable test reference, title, purpose, preconditions, steps, expected result, priority,
 * and tags) without making network calls.
 *
 * <p>Recognized identically by both the JUnit Platform runtime adapter ({@link VeridgerJUnitDiscovery},
 * {@link VeridgerTestExecutionListener}) and the zero-compile static source extractor ({@code ledger-cli tests-scan}).
 *
 * <ul>
 *   <li>{@link #kind()} specifies the uppercase test case kind code (for example {@code UNIT}, {@code INT}, {@code E2E},
 *       {@code SEC}; matches {@code ^[A-Z][A-Z0-9_]{0,31}$}). When placed on an enclosing class, child test methods
 *       inherit the kind unless overridden.</li>
 *   <li>{@link #testRef()} overrides the derived runner reference so refactoring a class or method name does not break
 *       test history. Must never contain a Veridger ledger ID (for example {@code PRJ-I-0001} or
 *       {@code PRJ-TC-UNIT-0001}).</li>
 *   <li>{@link #title()}, {@link #purpose()}, {@link #preconditions()}, {@link #steps()}, and
 *       {@link #expectedResult()} carry human-authored QA prose and preserve ledger record IDs for requirement
 *       traceability.</li>
 *   <li>{@link #priority()} sets an optional priority token ({@code P1}, {@code P2}, or {@code P3}).</li>
 *   <li>{@link #tags()} adds normalized tags (merged with JUnit {@code @Tag} values and enclosing class
 *       {@code @VeridgerCase} tags). Tags must not contain commas or ledger IDs.</li>
 * </ul>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface VeridgerCase {

    /**
     * Optional uppercase test case kind code ({@code ^[A-Z][A-Z0-9_]{0,31}$}); without one, the kind is the one that
     * {@value TestKindMap#FILE_NAME} gives the source path of the test.
     */
    String kind() default "";

    /** Optional stable runner reference (at most 512 UTF-8 bytes; must not contain control characters or ledger IDs). */
    String testRef() default "";

    /** Optional single-line QA title (1..300 code points; preserves ledger IDs). */
    String title() default "";

    /** Optional multi-line QA purpose (1..2000 code points; preserves ledger IDs; falls back to title). */
    String purpose() default "";

    /** Optional multi-line QA preconditions (at most 2000 code points; preserves ledger IDs). */
    String preconditions() default "";

    /** Optional multi-line QA execution steps (at most 4000 code points; preserves ledger IDs). */
    String steps() default "";

    /** Optional multi-line QA expected result (at most 2000 code points; preserves ledger IDs). */
    String expectedResult() default "";

    /** Optional QA priority token ({@code P1}, {@code P2}, or {@code P3}). */
    String priority() default "";

    /** Optional tags merged with JUnit {@code @Tag} annotations and enclosing class tags. */
    String[] tags() default {};
}
