// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.TestPropertySource;

/**
 * A {@link LedgerServiceTest} of what every project has: the rule sets and the defaults of the attributes. Its property gives it a
 * context, and so a database, that only the classes of this annotation share: a change of such a set or default is worked out for
 * each project of the database, and the database of {@link LedgerServiceTest} holds the projects of all the other tests.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@LedgerServiceTest
@TestPropertySource(properties = "test.context=work-rules")
public @interface WorkRuleContext {
}
