// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.veridger.admin.LedgerAdminApplication;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;

/**
 * A test class of the admin web: the real application in a Spring Boot context (the whole Spring Security chain, the
 * pages, the services) on the PostgreSQL of the test PC, in a database of its own copied from the template that the real schema files
 * have built, driven through MockMvc. Nothing is mocked. Spring's test context cache shares the one context (and its database) between
 * the test classes that use the same annotations; every test works in a project of its own ({@link Seeds}) and from a client address of its own ({@link Browser}), so they do not collide.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, properties = {AdminTestSettings.TOKEN_PROPERTY,
    AdminTestSettings.AGENT_TOKEN_PROPERTY, AdminTestSettings.LOW_BUDGET, AdminTestSettings.DELAY_BEYOND_THE_BUDGET,
    AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG,
    AdminTestSettings.NO_JMX})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class, ProbeController.class})
public @interface AdminTest {
}
