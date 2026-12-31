// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.sql.DataSource;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.fake.BaseFakeDriver;
import org.veridger.database.fake.NoDefaultConstructorDriver;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * Unit tests for {@link RegisteredDriverDataSource}, {@link ApplicationAccountConfiguration},
 * {@link DriverDataSources}, {@link DriverLoader}, and {@link RegisteredDriver} covering schema folding,
 * connection cleanup on failure, pool refusal paths, and isolated class-loader instantiation failures.
 */
@VeridgerKind("INT")
class ApplicationAccountDriverBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");

    /** Fake driver whose public no-arg constructor throws, exercising InvocationTargetException in DriverLoader. */
    public static final class FailingConstructorDriver extends BaseFakeDriver {
        public FailingConstructorDriver() {
            throw new IllegalStateException("constructor failed");
        }
    }

    /** Abstract fake driver, exercising InstantiationException in DriverLoader. */
    @NoArgsConstructor
    public abstract static class AbstractFakeDriver extends BaseFakeDriver {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0129")
    @Test
    @DisplayName("application account data source sets the schema in the case of the database, refuses a missing schema, and closes on "
            + "failure")
    void applicationAccountDataSourceFoldsSchemaAndClosesOnFailure() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection lowerConn = mock(Connection.class);
        DatabaseMetaData lowerMeta = mock(DatabaseMetaData.class);
        when(lowerConn.getMetaData()).thenReturn(lowerMeta);
        when(lowerMeta.storesUpperCaseIdentifiers()).thenReturn(false);
        when(lowerMeta.storesLowerCaseIdentifiers()).thenReturn(true);
        when(driver.connect(eq("jdbc:postgresql://localhost/ledger"), any(Properties.class))).thenReturn(lowerConn);

        RegisteredDriverDataSource lowerDs = new RegisteredDriverDataSource(driver,
                "jdbc:postgresql://localhost/ledger", "app_user", "secret", "Ledger_Schema");
        Connection obtainedLower = lowerDs.getConnection();
        assertThat(obtainedLower).isSameAs(lowerConn);
        verify(lowerConn).setSchema("ledger_schema");
        verify(lowerConn, never()).close();

        assertThatThrownBy(() -> new RegisteredDriverDataSource(driver,
                "jdbc:postgresql://localhost/default", "app_user", "secret", null))
                .isInstanceOf(NullPointerException.class);

        Connection failingConn = mock(Connection.class);
        DatabaseMetaData failingMeta = mock(DatabaseMetaData.class);
        when(failingConn.getMetaData()).thenReturn(failingMeta);
        when(failingMeta.storesUpperCaseIdentifiers()).thenReturn(false);
        when(failingMeta.storesLowerCaseIdentifiers()).thenReturn(false);
        doThrow(new SQLException("schema rejected")).when(failingConn).setSchema("bad_schema");
        when(driver.connect(eq("jdbc:postgresql://localhost/failing"), any(Properties.class)))
                .thenReturn(failingConn);

        RegisteredDriverDataSource failingDs = new RegisteredDriverDataSource(driver,
                "jdbc:postgresql://localhost/failing", "app_user", "secret", "bad_schema");
        assertThatThrownBy(failingDs::getConnection)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("schema rejected");
        verify(failingConn).close();

        SQLException closeFailed = new SQLException("connection lost");
        doThrow(closeFailed).when(failingConn).close();
        assertThatThrownBy(failingDs::getConnection).as("the refused schema is the reason, the failed close is attached")
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("schema rejected")
                .hasSuppressedException(closeFailed);
    }

    /** The check as the container assembles it from the product's configuration, for these settings. */
    private static ApplicationAccountAccess accountAccess(RegisteredDriver driver, ApplicationAccountSettings account,
            PathMatchingResourcePatternResolver resolver, SchemaProperties schema) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            // handed over as it is: the try-with-resources of the test closes it
            context.getBeanFactory().registerSingleton("registeredDriver", driver);
            context.registerBean(ApplicationAccountSettings.class, () -> account);
            context.registerBean(PathMatchingResourcePatternResolver.class, () -> resolver);
            context.registerBean(SchemaProperties.class, () -> schema);
            context.registerBean(GrantTemplate.class, GrantTemplate::packaged);
            context.register(ApplicationAccountConfiguration.class);
            context.refresh();
            return context.getBean(ApplicationAccountAccess.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0125")
    @Test
    @DisplayName("application account configuration builds unconfigured and configured access beans")
    void applicationAccountConfigurationHandlesBothConfiguredStates(@TempDir Path dir) throws Exception {
        Driver driver = mock(Driver.class);
        when(driver.acceptsURL("jdbc:postgresql://127.0.0.1:5432/ledger")).thenReturn(true);
        when(driver.connect(eq("jdbc:postgresql://127.0.0.1:5432/ledger"), any(Properties.class)))
                .thenThrow(new SQLException("connection refused"));

        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        SchemaProperties schema = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, "ledger_app_schema");

        try (RegisteredDriver registered = new RegisteredDriver(driver, new URLClassLoader(new URL[0]),
                dir.resolve("unused-copy.jar"))) {
            ApplicationAccountAccess unconfigured = accountAccess(registered, ApplicationAccountSettings.NOT_CONFIGURED,
                    resolver, schema);
            assertThat(unconfigured.account()).isEqualTo("(not configured)");
            assertThat(unconfigured.canUseSchema()).isFalse();

            LedgerJdbcProperties appProps = new LedgerJdbcProperties("jdbc:postgresql://127.0.0.1:5432/ledger",
                    "ledger_app", "pw", 2, new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            ApplicationAccountAccess configured = accountAccess(registered, new ApplicationAccountSettings(appProps),
                    resolver, schema);
            assertThat(configured.account()).isEqualTo("ledger_app");
            assertThat(configured.canUseSchema()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0126")
    @Test
    @DisplayName("driver data sources validates application account url and cleans up pool on connection or product failure")
    void driverDataSourcesValidatesUrlsAndHandlesCreationFailures(@TempDir Path dir) throws Exception {
        Driver driver = mock(Driver.class);
        when(driver.acceptsURL("jdbc:postgresql://127.0.0.1:5432/ledger")).thenReturn(true);
        when(driver.acceptsURL("jdbc:postgresql://127.0.0.1:5433/ledger")).thenReturn(true);
        when(driver.acceptsURL("jdbc:postgresql://127.0.0.1:5434/ledger")).thenReturn(true);
        when(driver.acceptsURL("jdbc:other://127.0.0.1/ledger")).thenReturn(false);
        when(driver.acceptsURL("jdbc:mysql://127.0.0.1:3306/ledger")).thenReturn(true);

        try (RegisteredDriver registered = new RegisteredDriver(driver, new URLClassLoader(new URL[0]),
                dir.resolve("copy-a.jar"))) {
            LedgerJdbcProperties h2Props = new LedgerJdbcProperties("jdbc:h2:mem:ledger", "sa", "", 1,
                    new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            assertThatThrownBy(() -> DriverDataSources.applicationAccountDataSource(registered, h2Props, "ledger"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                        assertThat(e.args()).containsExactly(EmbeddedDatabaseRefusal.REASON);
                    });

            LedgerJdbcProperties rejectedUrlProps = new LedgerJdbcProperties("jdbc:other://127.0.0.1/ledger", "app",
                    "pw", 1, new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            assertThatThrownBy(() -> DriverDataSources.applicationAccountDataSource(registered, rejectedUrlProps, "ledger"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                        assertThat(e.args().getFirst()).contains("does not accept");
                    });

            // a URL of another product that the driver itself accepts is refused before a connection is made
            LedgerJdbcProperties otherProductProps = new LedgerJdbcProperties("jdbc:mysql://127.0.0.1:3306/ledger", "app",
                    "pw", 1, new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            assertThatThrownBy(() -> DriverDataSources.applicationAccountDataSource(registered, otherProductProps, "ledger"))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED));
            assertThatThrownBy(() -> DriverDataSources.create(registered, otherProductProps, "ledger"))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED));
            assertThat(mockingDetails(driver).getInvocations()).extracting(call -> call.getMethod().getName())
                    .doesNotContain("connect");

            Connection validConn = mock(Connection.class);
            DatabaseMetaData pgMeta = mock(DatabaseMetaData.class);
            when(validConn.getMetaData()).thenReturn(pgMeta);
            when(pgMeta.storesUpperCaseIdentifiers()).thenReturn(false);
            when(pgMeta.storesLowerCaseIdentifiers()).thenReturn(true);
            when(pgMeta.getDatabaseProductName()).thenReturn("PostgreSQL");
            when(validConn.isValid(anyInt())).thenReturn(true);
            when(driver.connect(eq("jdbc:postgresql://127.0.0.1:5432/ledger"), any(Properties.class)))
                    .thenReturn(validConn);

            LedgerJdbcProperties okAppProps = new LedgerJdbcProperties("jdbc:postgresql://127.0.0.1:5432/ledger",
                    "app", "pw", 1, new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            DataSource appDs = DriverDataSources.applicationAccountDataSource(registered, okAppProps, "AppSchema");
            assertThat(appDs).isInstanceOf(RegisteredDriverDataSource.class);
            assertThat(appDs.getConnection()).isSameAs(validConn);
            verify(validConn).setSchema("appschema");

            // Schema folding connection failure in DriverDataSources.create wraps into DRIVER_INVALID
            when(driver.connect(eq("jdbc:postgresql://127.0.0.1:5432/ledger"), any(Properties.class)))
                    .thenThrow(new SQLException("no login for app at 127.0.0.1"));
            assertThatThrownBy(() -> DriverDataSources.create(registered, okAppProps, "app_schema"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                        assertThat(e.args()).as("the text of the driver stays with the cause")
                                .containsExactly("cannot connect with the registered driver");
                        assertThat(e).hasRootCauseMessage("no login for app at 127.0.0.1");
                    });

            // a PostgreSQL URL whose connections report another product: the pool is closed, DATABASE_PRODUCT_MISMATCH
            Connection mismatchConn = mock(Connection.class);
            DatabaseMetaData mismatchMeta = mock(DatabaseMetaData.class);
            when(mismatchConn.getMetaData()).thenReturn(mismatchMeta);
            when(mismatchMeta.getDatabaseProductName()).thenReturn("MySQL");
            when(mismatchConn.isValid(anyInt())).thenReturn(true);
            when(driver.connect(eq("jdbc:postgresql://127.0.0.1:5433/ledger"), any(Properties.class)))
                    .thenReturn(mismatchConn);

            LedgerJdbcProperties mismatchProps = new LedgerJdbcProperties("jdbc:postgresql://127.0.0.1:5433/ledger",
                    "app", "pw", 1, new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            assertThatThrownBy(() -> DriverDataSources.create(registered, mismatchProps, "ledger"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_MISMATCH);
                        assertThat(e.args()).containsExactly("POSTGRESQL", "MySQL");
                    });

            // a PostgreSQL server that is too old: refused before any statement is asked for, and the pool is closed
            Connection olderConn = mock(Connection.class);
            DatabaseMetaData olderMeta = mock(DatabaseMetaData.class);
            when(olderConn.getMetaData()).thenReturn(olderMeta);
            when(olderMeta.getDatabaseProductName()).thenReturn("PostgreSQL");
            when(olderMeta.getDatabaseMajorVersion()).thenReturn(17);
            when(olderMeta.getDatabaseProductVersion()).thenReturn("17.4");
            when(olderConn.isValid(anyInt())).thenReturn(true);
            when(driver.connect(eq("jdbc:postgresql://127.0.0.1:5434/ledger"), any(Properties.class)))
                    .thenReturn(olderConn);

            LedgerJdbcProperties olderProps = new LedgerJdbcProperties("jdbc:postgresql://127.0.0.1:5434/ledger",
                    "app", "pw", 1, new DriverRegistration(null, null, null, null), 30_000L, 600_000L, 0L, null);
            assertThatThrownBy(() -> DriverDataSources.create(registered, olderProps, "ledger"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_VERSION_TOO_OLD);
                        assertThat(e.args()).containsExactly("17.4", "18");
                    });
            assertThat(mockingDetails(olderConn).getInvocations()).extracting(call -> call.getMethod().getName())
                    .contains("close").doesNotContain("createStatement", "prepareStatement", "prepareCall");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0127")
    @Test
    @DisplayName("driver loader rejects bad constructors, abstract drivers, corrupt bytecode, and tolerates delete failures")
    void driverLoaderRejectsInstantiationAndLinkageFailures(@TempDir Path dir) throws IOException {
        DriverLoader loader = new DriverLoader();
        Path jar = dir.resolve("broken-drivers.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (Class<?> type : List.of(BaseFakeDriver.class, NoDefaultConstructorDriver.class,
                    FailingConstructorDriver.class, AbstractFakeDriver.class)) {
                String entry = type.getName().replace('.', '/') + ".class";
                out.putNextEntry(new JarEntry(entry));
                try (InputStream in = ApplicationAccountDriverBoundaryTest.class.getClassLoader()
                        .getResourceAsStream(entry)) {
                    assertThat(in).as(entry).isNotNull();
                    out.write(in.readAllBytes());
                }
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry("org/veridger/database/fake/CorruptDriver.class"));
            out.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0, 0, 0, 1});
            out.closeEntry();
        }
        String digest = Sha256.ofBytes(Files.readAllBytes(jar)).hex();

        assertThatThrownBy(() -> loader.load(new DriverRegistration(jar, NoDefaultConstructorDriver.class.getName(),
                digest, NOW)).close())
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                    assertThat(e.args().getFirst()).contains("no public no-argument constructor");
                });

        assertThatThrownBy(() -> loader.load(new DriverRegistration(jar, FailingConstructorDriver.class.getName(),
                digest, NOW)).close())
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                    assertThat(e.args().getFirst()).contains("cannot be instantiated");
                });

        assertThatThrownBy(() -> loader.load(new DriverRegistration(jar, AbstractFakeDriver.class.getName(),
                digest, NOW)).close())
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                    assertThat(e.args().getFirst()).contains("cannot be instantiated");
                });

        assertThatThrownBy(() -> loader.load(new DriverRegistration(jar,
                "org.veridger.database.fake.CorruptDriver", digest, NOW)).close())
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                    assertThat(e.args().getFirst()).contains("cannot be instantiated");
                });

        // Non-empty directory causes IOException in Files.deleteIfExists, which deleteCopy logs and suppresses.
        Path nonEmptyDir = Files.createDirectory(dir.resolve("non-empty"));
        Files.writeString(nonEmptyDir.resolve("marker.txt"), "keep", StandardCharsets.UTF_8);
        DriverLoader.deleteCopy(nonEmptyDir);
        assertThat(nonEmptyDir).exists();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0128")
    @Test
    @DisplayName("registered driver sanitizes credentials and refuses null or unreadable urls")
    void registeredDriverHandlesNullAndSqlExceptionUrls(@TempDir Path dir) throws Exception {
        Driver driver = mock(Driver.class);
        when(driver.acceptsURL("jdbc:postgresql://user:secret@host/db?pwd=top"))
                .thenThrow(new SQLException("bad syntax"));

        assertThat(RegisteredDriver.sanitize(null)).isEqualTo("(none)");
        assertThat(RegisteredDriver.sanitize("jdbc:postgresql://user:secret@host/db?password=abc"))
                .isEqualTo("jdbc:postgresql://user:***@host/db?password=***");

        try (RegisteredDriver registered = new RegisteredDriver(driver, new URLClassLoader(new URL[0]),
                dir.resolve("copy-b.jar"))) {
            assertThatThrownBy(() -> registered.requireAccepts(null))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                        assertThat(e.args().getFirst()).contains("(none)");
                    });
            assertThatThrownBy(() -> registered.requireAccepts("jdbc:postgresql://user:secret@host/db?pwd=top"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
                        assertThat(e.args().getFirst()).doesNotContain("secret").doesNotContain("top").contains("***");
                    });
        }
    }
}
