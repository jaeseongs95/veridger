// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.setup.SetupConfiguration;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.TestDriverJar;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.EmbeddedDatabaseRefusal;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (the URL half; the class half is DRV-015 in {@code DriverPageTest}): the driver form takes its checks from the one
 * {@code DriverRegistrar}, so a registration of the PostgreSQL jar and class is refused as well while the setting
 * {@code ledger.jdbc.url} is the URL of the embedded database H2 (the registrar of this context is made with such a URL, the rest
 * is the console of the admin tests).
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, properties = {AdminTestSettings.TOKEN_PROPERTY,
    AdminTestSettings.AGENT_TOKEN_PROPERTY, AdminTestSettings.NO_GLOBAL_CAP, AdminTestSettings.INSECURE_COOKIE,
    AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX,
    TestDriverJar.URL_PROPERTY})
@AutoConfigureMockMvc
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, DriverPageEmbeddedUrlTest.EmbeddedUrl.class})
class DriverPageEmbeddedUrlTest {

    private static final Path DIRECTORY = temporaryDirectory();
    private static final Path REGISTRATION = DIRECTORY.resolve("jdbc-driver.yaml");
    private static final Path DRIVERS = driverDirectory();

    /**
     * The registrar the driver form uses, made with the URL of an H2 database in place of the one of the ledger: it takes the
     * place of the registrar of {@link SetupConfiguration}, with the loader of that configuration and the allowed directory of
     * the settings of the console ({@link LedgerAdminProperties}).
     */
    @TestConfiguration(proxyBeanMethods = false)
    @Import(SetupConfiguration.class)
    @EnableConfigurationProperties(LedgerAdminProperties.class)
    static class EmbeddedUrl {

        @Bean
        @Primary
        DriverRegistrar driverRegistrarOfAnEmbeddedUrl(DriverLoader loader, LedgerAdminProperties admin) {
            return new DriverRegistrar(loader, "jdbc:h2:mem:not-the-ledger", admin.driverDirectory());
        }
    }

    @DynamicPropertySource
    static void registrationFile(DynamicPropertyRegistry registry) {
        registry.add("ledger.admin.driver-file", REGISTRATION::toString);
        registry.add("ledger.admin.driver-directory", DRIVERS::toString);
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("admin-driver-embedded-url").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path driverDirectory() {
        try {
            return OwnerOnlyFiles.restrict(Files.createDirectory(DIRECTORY.resolve("drivers")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A copy of the PostgreSQL driver jar inside the allowed directory: the jar the user would put there. */
    private static Path driverJar() {
        try {
            return OwnerOnlyFiles.restrict(Files.copy(TestDriverJar.jar(), DRIVERS.resolve("postgresql.jar"),
                    StandardCopyOption.REPLACE_EXISTING)).toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private Optional<String> registrationText() throws IOException {
        return Files.exists(REGISTRATION) ? Optional.of(Files.readString(REGISTRATION)) : Optional.empty();
    }

    private long auditRows() {
        return jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'DRIVER_REGISTERED'").query(Long.class)
                .single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7626")
    @Test
    @DisplayName("the driver form refuses the PostgreSQL jar and class while the JDBC URL is an H2 URL: 400 DRIVER_INVALID with the reason that the ledger database is a DBMS the operator installs, no registration file, no audit row")
    void anH2UrlIsRefusedAtTheForm() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Optional<String> before = registrationText();
        long rows = auditRows();
        String jar = driverJar().toString();

        String json = owner.perform(owner.form("/driver", Form.of("jar", jar, "className", TestDriverJar.DRIVER_CLASS),
                owner.csrfOf("/driver")).accept(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DRIVER_INVALID")).andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(json, "$.detail")).contains(EmbeddedDatabaseRefusal.REASON);
        String page = owner.perform(owner.form("/driver", Form.of("jar", jar, "className", TestDriverJar.DRIVER_CLASS),
                owner.csrfOf("/driver"))).andExpect(status().isBadRequest()).andReturn().getResponse()
                .getContentAsString();
        assertThat(page).contains("database system that the operator installs");
        assertThat(registrationText()).as("nothing is stored").isEqualTo(before);
        assertThat(auditRows()).as("no audit row of a refused registration").isEqualTo(rows);
    }
}
