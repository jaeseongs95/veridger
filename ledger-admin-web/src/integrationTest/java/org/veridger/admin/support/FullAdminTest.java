// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.admin.LedgerAdminApplication;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * A test class of the admin web on an installation that has everything switched on ({@link FullInstallation}): the OAuth
 * surface with dynamic client registration, attachments with a second prepared place, the health address of an MCP server and
 * a folder of JDBC drivers. Everything else, the passkey sign-in included, is as in {@link AdminTest}, which is the
 * installation as it is after the setup.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class,
    FullInstallation.class})
@SpringBootTest(classes = LedgerAdminApplication.class, properties = {AdminTestSettings.TOKEN_PROPERTY,
    AdminTestSettings.AGENT_TOKEN_PROPERTY, AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG,
    AdminTestSettings.NO_JMX, "ledger.admin.oauth.enabled=true", "ledger.mcp.oauth.dcr-enabled=true",
    TestDriverJar.URL_PROPERTY})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class})
public @interface FullAdminTest {
}
