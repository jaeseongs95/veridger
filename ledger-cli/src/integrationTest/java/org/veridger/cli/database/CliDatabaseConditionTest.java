// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.support.PostgresDriverJar;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.CountingDriverJar;
import org.veridger.testing.database.TestDatabaseSettings;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.CommandLinePropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * CLI-PRN-08 (plan 5): the condition that gives the CLI its database beans, in an {@code ApplicationContextRunner} with a bean
 * under the condition (the three configurations of the tool that hold database beans carry the same annotation). The
 * registration is a real one: the PostgreSQL driver jar of the test database, checked by the registrar of the product.
 * The first operand is what Boot's command line property source calls {@code nonOptionArgs}.
 */
@VeridgerKind("INT")
class CliDatabaseConditionTest {

    @Configuration(proxyBeanMethods = false)
    @Conditional(CliDatabaseCondition.class)
    static class UnderTheCondition {

        @Bean
        DatabaseBean databaseBean() {
            return new DatabaseBean();
        }
    }

    /** A bean that is there or not: what it is does not matter. */
    static final class DatabaseBean {
    }

    /** The data source of the product behind the condition, as the configuration of the tool's data source has it. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(CliDatabaseCondition.class)
    @Import(LedgerDataSourceConfiguration.class)
    static class DataSourceUnderTheCondition {
    }

    @TempDir
    Path directory;

    private Path jar;
    private DriverRegistration registration;

    @BeforeEach
    void register() throws Exception {
        Path drivers = OwnerOnlyFiles.restrict(Files.createDirectories(directory.toRealPath().resolve("drivers"))).toRealPath();
        jar = OwnerOnlyFiles.copy(PostgresDriverJar.path(), drivers.resolve("postgresql.jar")).toRealPath();
        registration = new DriverRegistrar(new DriverLoader(), TestDatabaseSettings.fromSystemProperties().url(), drivers)
                .check(jar.toString(), PostgresDriverJar.DRIVER_CLASS, Instant.now());
    }

    private ApplicationContextRunner runner(String command) {
        return new ApplicationContextRunner().withUserConfiguration(UnderTheCondition.class)
                .withPropertyValues(CommandLinePropertySource.DEFAULT_NON_OPTION_ARGS_PROPERTY_NAME + "=" + command);
    }

    private ApplicationContextRunner registered(String command) {
        return runner(command).withPropertyValues("ledger.jdbc.driver.jar=" + Objects.requireNonNull(registration.jar()).toString().replace('\\', '/'),
                "ledger.jdbc.driver.class-name=" + registration.className(), "ledger.jdbc.driver.sha256=" + registration.sha256(),
                "ledger.jdbc.driver.registered-at=" + registration.registeredAt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9123")
    @Test
    @DisplayName("CLI-PRN-08 no driver registered: no database bean, whichever command is run")
    void noDriver() {
        runner("migrate").run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("databaseBean"));
        runner("project-add").run(context -> assertThat(context).doesNotHaveBean("databaseBean"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9124")
    @Test
    @DisplayName("CLI-PRN-08 a usable registration and a command that uses the database: the bean exists")
    void registeredAndDatabaseCommand() {
        registered("migrate").run(context -> assertThat(context).hasNotFailed().hasBean("databaseBean"));
        registered("grant").run(context -> assertThat(context).hasBean("databaseBean"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9125")
    @Test
    @DisplayName("an operand that holds ${...} as text (the name of a code) does not stop the condition: the command is still a database command and the bean exists")
    void anOperandWithAPlaceholderIsText() {
        registered("code-set,ISSUE_CATEGORY,QUOTE,say ${x} @CODES:ISSUE_CATEGORY@")
                .run(context -> assertThat(context).hasNotFailed().hasBean("databaseBean"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9126")
    @Test
    @DisplayName("CLI-PRN-08 a usable registration and a command that does not use the database (secret-set, token-generate, render-deploy ...): no bean, so such a command runs when the database is down")
    void registeredAndCommandWithoutDatabase() {
        registered("secret-set").run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("databaseBean"));
        registered("token-generate").run(context -> assertThat(context).doesNotHaveBean("databaseBean"));
        registered("render-deploy").run(context -> assertThat(context).doesNotHaveBean("databaseBean"));
        registered("prepare-host").run(context -> assertThat(context).doesNotHaveBean("databaseBean"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9711")
    @Test
    @DisplayName("the step of tests-migrate decides: export and renumber have the bean, plan, apply, a word that is no step and no step at all do not")
    void theStepOfTestsMigrateDecides() {
        for (String command : List.of("tests-migrate,export", "tests-migrate,renumber,a,b.json")) {
            registered(command).run(context -> assertThat(context).as(command).hasBean("databaseBean"));
        }
        for (String command : List.of("tests-migrate,plan,export", "tests-migrate,apply,plan.json", "tests-migrate,import", "tests-migrate")) {
            registered(command).run(context -> assertThat(context).as(command).hasNotFailed().doesNotHaveBean("databaseBean"));
        }
    }

    /** A command that uses the database, the registration of {@code jar}, and the test database to connect to. */
    private ApplicationContextRunner counted(CountingDriverJar jar) {
        TestDatabaseSettings settings = TestDatabaseSettings.fromSystemProperties();
        return runner("migrate").withUserConfiguration(DataSourceUnderTheCondition.class)
                .withPropertyValues(jar.registration())
                .withPropertyValues("ledger.jdbc.url=" + settings.url(), "ledger.jdbc.username=" + settings.user(),
                        "ledger.jdbc.password=" + settings.ownerPassword().orElseThrow(), "ledger.jdbc.pool-size=1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9712")
    @Test
    @DisplayName("a command that uses the database loads the registered driver once: the condition on two classes in both configuration phases and the registeredDriver bean share one load, and closing the context closes it")
    void theDriverIsLoadedOncePerContext() {
        CountingDriverJar jar = CountingDriverJar.loading(directory);

        counted(jar).run(context -> {
            assertThat(context).hasNotFailed().hasBean("databaseBean").hasSingleBean(RegisteredDriver.class);
            assertThat(jar.loads()).as("one load for the whole context").hasSize(1);
        });

        assertThat(jar.loads()).hasSize(1);
        assertThat(jar.loads().getFirst()).as("the context closed the driver").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9713")
    @Test
    @DisplayName("CLI-PRN-08 with one attempt: a registered driver whose load fails is tried once per context, no bean is made and the context still starts")
    void aFailedLoadIsTriedOncePerContext() {
        CountingDriverJar jar = CountingDriverJar.refusing(directory);

        counted(jar).run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("databaseBean")
                .doesNotHaveBean(RegisteredDriver.class));

        assertThat(jar.loads()).as("the failed load was not tried again").hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9127")
    @Test
    @DisplayName("CLI-PRN-08 a registered jar that was changed after the registration (another digest): no bean and the context still starts (the warning names the problem)")
    void changedJar() throws Exception {
        Files.write(jar, new byte[] {0}, StandardOpenOption.APPEND);

        registered("migrate").run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("databaseBean"));
    }
}
