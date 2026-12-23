// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.PostgresDriver;
import org.veridger.testing.database.TestDatabaseSettings;
import org.veridger.testing.database.TestSchemaServices;

/**
 * DRV-010 and DRV-011: a driver that is registered while the application runs is applied by the next start, and each start
 * uses the driver that is registered. The application is the Spring context of {@link LedgerDataSourceConfiguration}, which
 * reads the registration file at its start like the three programs do; the driver of a start is told apart by a build mark
 * that the test writes into its own copy of the PostgreSQL driver jar.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class DriverRegistrationRestartTest {

    /** The entry that tells one build of the driver jar from another; the driver reads it through its own class loader. */
    private static final String MARK_ENTRY = "META-INF/veridger-test-build";

    /** A copy of the PostgreSQL driver jar that carries {@code mark} as its build mark, in a new owner-only directory. */
    private static Path markedJar(Path directory, String mark) throws IOException {
        Path jar = OwnerOnlyFiles.restrict(Files.createDirectory(directory.resolve("build-" + mark)))
                .resolve("postgresql.jar");
        try (ZipFile source = new ZipFile(PostgresDriver.jar().toFile());
                JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (ZipEntry entry : Collections.list(source.entries())) {
                out.putNextEntry(new JarEntry(entry.getName()));
                try (InputStream in = source.getInputStream(entry)) {
                    in.transferTo(out);
                }
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry(MARK_ENTRY));
            out.write(mark.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return OwnerOnlyFiles.restrict(jar);
    }

    private static String sha(Path file) throws IOException {
        return Sha256.ofBytes(Files.readAllBytes(file)).hex();
    }

    /** The registration file of the three programs for {@code jar}: what {@code driver-register} writes. */
    private static void register(Path yaml, Path jar) throws IOException {
        Files.writeString(yaml, "ledger:\n  jdbc:\n    url: " + TestDatabaseSettings.fromSystemProperties().url()
                + "\n    driver:\n      jar: '" + jar + "'\n      class-name: " + PostgresDriver.CLASS_NAME
                + "\n      sha256: " + sha(jar) + "\n      registered-at: 2026-11-05T10:00:00Z\n");
    }

    /** Starts the application from the registration file, in {@code schema} (the account of the test database). */
    private static ConfigurableApplicationContext start(Path yaml, String schema) {
        TestDatabaseSettings settings = TestDatabaseSettings.fromSystemProperties();
        List<String> properties = new ArrayList<>(List.of("spring.config.import=file:" + yaml.toUri().getPath(),
                "spring.main.banner-mode=off", "logging.level.root=WARN", "ledger.jdbc.username=" + settings.user(),
                "ledger.jdbc.pool-size=1", "ledger.schema.name=" + schema));
        settings.ownerPassword().ifPresent(password -> properties.add("ledger.jdbc.password=" + password));
        return new SpringApplicationBuilder(LedgerDataSourceConfiguration.class).web(WebApplicationType.NONE)
                .properties(properties.toArray(String[]::new)).run();
    }

    private static Driver driverOf(ConfigurableApplicationContext context) {
        DataSource pool = context.getBean(DataSource.class);
        assertThat(((HikariDataSource) pool).getDataSource()).isInstanceOf(SimpleDriverDataSource.class);
        Driver driver = ((SimpleDriverDataSource) ((HikariDataSource) pool).getDataSource()).getDriver();
        assertThat(driver).as("the pool runs on the driver that the context loaded")
                .isSameAs(context.getBean(RegisteredDriver.class).driver());
        return Objects.requireNonNull(driver, "driver");
    }

    /** The build mark that the class loader of the driver reads from its jar. */
    private static String markOf(Driver driver) throws IOException {
        try (InputStream in = driver.getClass().getClassLoader().getResourceAsStream(MARK_ENTRY)) {
            assertThat(in).as("the jar of the driver carries a build mark").isNotNull();
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            in.transferTo(text);
            return text.toString(StandardCharsets.UTF_8);
        }
    }

    private static void assertConnects(ConfigurableApplicationContext context) throws Exception {
        try (Connection connection = context.getBean(DataSource.class).getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT 1")) {
            assertThat(rows.next()).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0176")
    @Test
    @DisplayName("DRV-010: a driver registered while the application runs leaves the running pool as it is and is used from the next start")
    void drv010_aNewRegistrationIsAppliedAfterTheRestart(Databases databases, @TempDir Path directory)
            throws Exception {
        String schema = databases.reserveSchemaName();
        Path first = markedJar(directory, "first");
        Path second = markedJar(directory, "second");
        Path yaml = directory.resolve("jdbc-driver.yaml");
        register(yaml, first);

        DataSource runningPool;
        Driver runningDriver;
        try (ConfigurableApplicationContext running = start(yaml, schema)) {
            runningPool = running.getBean(DataSource.class);
            runningDriver = driverOf(running);
            assertThat(markOf(runningDriver)).isEqualTo("first");
            assertThat(running.getBean(LedgerJdbcProperties.class).driver().jar()).isEqualTo(first);

            register(yaml, second);

            assertThat(running.getBean(DataSource.class)).as("the running pool is the same one").isSameAs(runningPool);
            assertThat(driverOf(running)).as("it still runs on the driver of the first registration")
                    .isSameAs(runningDriver);
            assertThat(markOf(runningDriver)).isEqualTo("first");
            assertThat(running.getBean(LedgerJdbcProperties.class).driver().jar()).isEqualTo(first);
            assertConnects(running);
        }

        try (ConfigurableApplicationContext restarted = start(yaml, schema)) {
            Driver restartedDriver = driverOf(restarted);
            assertThat(restartedDriver).isNotSameAs(runningDriver);
            assertThat(restartedDriver.getClass().getClassLoader()).isInstanceOf(URLClassLoader.class)
                    .isNotSameAs(runningDriver.getClass().getClassLoader());
            assertThat(markOf(restartedDriver)).as("after the restart the new driver is used").isEqualTo("second");
            assertThat(restarted.getBean(LedgerJdbcProperties.class).driver().jar()).isEqualTo(second);
            assertConnects(restarted);
        }
    }

    /** Applies the schema (a no-op from the second start on) and runs the smoke: a code is written and read back. */
    private static void smoke(ConfigurableApplicationContext context, String schema, String code) {
        DataSource pool = context.getBean(DataSource.class);
        SchemaProperties named = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema);
        TestSchemaServices.migrator(pool, named, Clock.systemUTC()).migrate();
        TestSchemaServices.verifier(pool, named).verify();
        CommonCodeRepository codes = new CommonCodeRepository(JdbcClient.create(pool));
        codes.insert(new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of(code), "시험", "Smoke", null, null, 25,
                CodeState.ACTIVE, null, AuthorId.OWNER));
        assertThat(codes.findVersioned(CodeGroup.ISSUE_CATEGORY, CodeValue.of(code))).hasValueSatisfying(
                found -> assertThat(found.code().nameEn()).isEqualTo("Smoke"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0177")
    @Test
    @DisplayName("DRV-011: the PostgreSQL driver registered, then registered again from a second copy of the jar: each start uses the registered driver and both pass the smoke of a write and a read")
    void drv011_eachStartUsesTheRegisteredDriver(Databases databases, @TempDir Path directory) throws Exception {
        String schema = databases.reserveSchemaName();
        Path firstCopy = OwnerOnlyFiles.copyToNewDirectory(PostgresDriver.jar());
        Path secondCopy = OwnerOnlyFiles.copyToNewDirectory(PostgresDriver.jar());
        assertThat(secondCopy).as("the second copy is another file").isNotEqualTo(firstCopy);
        Path yaml = directory.resolve("jdbc-driver.yaml");

        register(yaml, firstCopy);
        Driver firstDriver;
        try (ConfigurableApplicationContext start = start(yaml, schema)) {
            firstDriver = driverOf(start);
            assertThat(firstDriver.getClass().getName()).isEqualTo(PostgresDriver.CLASS_NAME);
            assertThat(firstDriver.getClass().getClassLoader()).isInstanceOf(URLClassLoader.class);
            assertThat(start.getBean(LedgerJdbcProperties.class).driver().jar()).isEqualTo(firstCopy);
            smoke(start, schema, "DRV11_A");
        }

        register(yaml, secondCopy);
        try (ConfigurableApplicationContext restart = start(yaml, schema)) {
            Driver secondDriver = driverOf(restart);
            assertThat(secondDriver).isNotSameAs(firstDriver);
            assertThat(secondDriver.getClass().getName()).isEqualTo(PostgresDriver.CLASS_NAME);
            assertThat(secondDriver.getClass().getClassLoader()).isInstanceOf(URLClassLoader.class)
                    .isNotSameAs(firstDriver.getClass().getClassLoader());
            assertThat(restart.getBean(LedgerJdbcProperties.class).driver().jar()).isEqualTo(secondCopy);
            smoke(restart, schema, "DRV11_B");
            assertThat(new CommonCodeRepository(JdbcClient.create(restart.getBean(DataSource.class)))
                    .findVersioned(CodeGroup.ISSUE_CATEGORY, CodeValue.of("DRV11_A")))
                    .as("the data of the first start is there after the restart").isPresent();
        }
    }
}
