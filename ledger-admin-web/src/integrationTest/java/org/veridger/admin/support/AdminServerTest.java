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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.veridger.admin.LedgerAdminApplication;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * A test class of the admin web that needs a real server on a port of its own (a headless browser, the JDK HTTP client, what
 * Tomcat does with HTTP itself) or a sign-in with the admin token. It is the installation that a browser can sign in to: the
 * token sign-in, the OAuth surface, attachments with no other prepared place, and the update page switched off. Everything
 * else is as in {@link AdminTest}; MockMvc drives the same application.
 *
 * <p>The settings that the tests of this context prove wrong if they had an effect are here too: {@code server.address=0.0.0.0}
 * must not open the server to the network, and the session cookie keeps its default ({@code Secure}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class,
    AttachmentStorageInitializer.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY,
            AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX,
            "ledger.admin.sign-in=token", "ledger.admin.oauth.enabled=true", "ledger.admin.update.enabled=false",
            "server.address=0.0.0.0"})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class, RemoteAddressProbe.Configuration.class,
    CaughtSessions.Configuration.class})
@MockitoSpyBean(types = AttachmentFileRepository.class)
public @interface AdminServerTest {
}
