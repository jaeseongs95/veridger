// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.apptest.LedgerTestCategories;
import org.veridger.apptest.ClonedLedgerInfrastructure;
import org.veridger.apptest.LedgerTestSettings;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;

/**
 * A service test class: the ledger services in the Spring Boot application of {@link TestApplication}, on the
 * PostgreSQL of the test PC, in a database of its own copied from the migrated template of the test platform (a bean of the
 * context, dropped when the context closes; the initializer {@link ClonedDatabaseInitializer} names its schema), with the categories of an installation
 * that has been set up. Spring's test context cache shares the one context between all test classes that name the same
 * initializer; every test works in a project of its own (a {@link Scenario}, a method parameter), so they do not
 * collide. The projects are never removed, so the list of all projects grows with every test of the run: a test that
 * looks for its own row in a list of every project (or every common code) reads all the pages through the cursor,
 * never only the first one.
 *
 * <p>No transaction wraps a test method: the class is not {@code @Transactional}, so Spring's transactional test
 * listener starts none and nothing is rolled back at the end of a test. The services open and commit their own
 * transactions, and the race tests (SVC-RACE, SVC-RCP-09..11, SVC-GATE-18, SVC-GRT-06, SVC-BEF-08/09) run real
 * threads that commit. {@link ScenarioExtension} fails a test that would run inside a transaction.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(classes = TestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {LedgerTestSettings.QUIET_BANNER, LedgerTestSettings.QUIET_LOG, LedgerTestSettings.NO_JMX})
@ContextConfiguration(initializers = ClonedDatabaseInitializer.class)
@Import({ClonedLedgerInfrastructure.class, LedgerTestCategories.class})
@ExtendWith(ScenarioExtension.class)
public @interface LedgerServiceTest {
}
