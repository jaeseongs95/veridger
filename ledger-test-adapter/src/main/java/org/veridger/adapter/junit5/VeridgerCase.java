// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Optional lightweight metadata annotation for linking JUnit test methods or classes to stable Veridger test case
 * keys, display names, and tags without making network calls or embedding ledger IDs.
 *
 * <p>Recognized identically by both the JUnit Platform runtime adapter ({@link VeridgerJUnitDiscovery},
 * {@link VeridgerTestExecutionListener}) and the zero-compile static source extractor ({@code ledger-cli tests-scan}).
 *
 * <ul>
 *   <li>{@link #key()} overrides the derived method key so refactoring a class or method name does not break test
 *       history or require manual rename mappings. Must never contain a Veridger ledger ID (for example
 *       {@code PRJ-I-0001}).</li>
 *   <li>{@link #name()} overrides the human-readable display name recorded in the test manifest.</li>
 *   <li>{@link #tags()} adds normalized tags (merged with JUnit {@code @Tag} values and enclosing class
 *       {@code @VeridgerCase} tags).</li>
 * </ul>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface VeridgerCase {

    /** Optional stable test case key (at most 512 UTF-8 bytes; must not contain control characters or ledger IDs). */
    String key() default "";

    /** Optional human-readable display name recorded in the manifest. */
    String name() default "";

    /** Optional tags merged with JUnit {@code @Tag} annotations and enclosing class tags. */
    String[] tags() default {};
}
