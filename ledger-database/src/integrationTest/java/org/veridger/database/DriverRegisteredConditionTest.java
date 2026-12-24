// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.database.driver.DriverRegisteredCondition;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.CountingDriver;
import org.veridger.testing.database.CountingDriverJar;
import org.veridger.testing.database.PostgresDriver;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * DRV-050 to DRV-054: the one condition of the admin web and the command line tool, tested with the Spring Boot
 * {@code ApplicationContextRunner} (principle 7.2: the condition of a bean is tested with the runner): a bean behind it
 * exists only with a registered driver that the loader accepts, and the driver is loaded once per context.
 */
@VeridgerKind("INT")
class DriverRegisteredConditionTest {

    /** What a configuration behind the condition makes: there exactly when the condition holds. */
    static final class Marker {
    }

    /** The marker of the database: the bean that exists only when the condition holds. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(DriverRegisteredCondition.class)
    static class Guarded {
        @Bean
        Marker database() {
            return new Marker();
        }
    }

    /**
     * The data source of the product behind the condition, as the console of the admin web has it (its configuration carries
     * the condition and imports the configuration of the data source); with {@link Guarded} the condition is on two classes.
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(DriverRegisteredCondition.class)
    @Import(LedgerDataSourceConfiguration.class)
    static class GuardedDataSource {
    }

    /** The condition of a program that uses the database only for some commands: the hook of the subclass. */
    static final class NeverNeedsTheDatabase extends DriverRegisteredCondition {
        @Override
        protected boolean needsDatabase(ConditionContext context) {
            return false;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(NeverNeedsTheDatabase.class)
    static class GuardedByAProgramThatDoesNotNeedIt {
        @Bean
        Marker database() {
            return new Marker();
        }
    }

    private static final Path DRIVER_JAR = OwnerOnlyFiles.copyToNewDirectory(PostgresDriver.jar());

    private static String sha() {
        try {
            return Sha256.ofBytes(Files.readAllBytes(DRIVER_JAR)).hex();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String slashed(Path path) {
        return path.toString().replace('\\', '/');
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Guarded.class);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0304")
    @Test
    @DisplayName("DRV-050 nothing registered: the database is not made (a new installation is a normal state)")
    void nothingRegistered() {
        runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0305")
    @Test
    @DisplayName("DRV-052 a registered driver that the loader accepts: the database is made")
    void aUsableRegistration() {
        runner.withPropertyValues("ledger.jdbc.driver.jar=" + slashed(DRIVER_JAR),
                "ledger.jdbc.driver.class-name=" + PostgresDriver.CLASS_NAME, "ledger.jdbc.driver.sha256=" + sha())
                .run(context -> assertThat(context).hasNotFailed().hasBean("database"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0301")
    @Test
    @DisplayName("DRV-053 a registration the loader refuses (the jar is not the one registered, or is missing, or the class is not in it): the database is not made, and the context still starts")
    void anUnusableRegistration() {
        runner.withPropertyValues("ledger.jdbc.driver.jar=" + slashed(DRIVER_JAR),
                "ledger.jdbc.driver.class-name=" + PostgresDriver.CLASS_NAME, "ledger.jdbc.driver.sha256=" + "0".repeat(64))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
        runner.withPropertyValues("ledger.jdbc.driver.jar=" + slashed(DRIVER_JAR.resolveSibling("missing.jar")),
                "ledger.jdbc.driver.class-name=" + PostgresDriver.CLASS_NAME, "ledger.jdbc.driver.sha256=" + sha())
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
        runner.withPropertyValues("ledger.jdbc.driver.jar=" + slashed(DRIVER_JAR),
                "ledger.jdbc.driver.class-name=org.NoSuch", "ledger.jdbc.driver.sha256=" + sha())
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
    }

    @TempDir
    Path temp;

    /** The connection of the data source: the test database. */
    private static String[] connection() {
        TestDatabaseSettings settings = TestDatabase.shared().settings();
        return new String[] {"ledger.jdbc.url=" + settings.url(), "ledger.jdbc.username=" + settings.user(),
                "ledger.jdbc.password=" + settings.ownerPassword().orElseThrow(), "ledger.jdbc.pool-size=1"};
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9535")
    @Test
    @DisplayName("the registered driver is loaded once per context: the evaluations of the condition on two classes in both configuration phases and the registeredDriver bean share one load, the data source uses that driver, and closing the context closes it")
    void theDriverIsLoadedOncePerContext() {
        CountingDriverJar jar = CountingDriverJar.loading(temp);

        new ApplicationContextRunner().withUserConfiguration(Guarded.class, GuardedDataSource.class)
                .withPropertyValues(jar.registration()).withPropertyValues(connection())
                .run(context -> {
                    assertThat(context).hasNotFailed().hasBean("database").hasSingleBean(RegisteredDriver.class);
                    assertThat(jar.loads()).as("one load for the whole context").hasSize(1);
                    assertThat(context.getBean(RegisteredDriver.class).driver().getClass().getName())
                            .isEqualTo(CountingDriver.class.getName());
                    assertThat(jar.loads().getFirst()).as("the driver is open while the context runs").exists();
                });

        assertThat(jar.loads()).as("closing loads nothing").hasSize(1);
        assertThat(jar.loads().getFirst()).as("the context closed the driver, which deleted its private copy")
                .doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9536")
    @Test
    @DisplayName("DRV-053 with one attempt: a registered driver whose load fails after the jar was read is tried once per context, the database is not made and the context still starts")
    void aFailedLoadIsTriedOncePerContext() {
        CountingDriverJar jar = CountingDriverJar.refusing(temp);

        new ApplicationContextRunner().withUserConfiguration(Guarded.class, GuardedDataSource.class)
                .withPropertyValues(jar.registration()).withPropertyValues(connection())
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database")
                        .doesNotHaveBean(RegisteredDriver.class));

        assertThat(jar.loads()).as("the failed load was not tried again").hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0302")
    @Test
    @DisplayName("the embedded profile is gone: with that profile active and nothing registered the database is not made, and no case of this class is left over from the profile")
    void theEmbeddedProfileIsGone() {
        runner.withInitializer(context -> context.getEnvironment().addActiveProfile("embedded"))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
        new ApplicationContextRunner().withUserConfiguration(GuardedByAProgramThatDoesNotNeedIt.class)
                .withInitializer(context -> context.getEnvironment().addActiveProfile("embedded"))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
        String removedCase = "DRV-0" + "51";
        for (Method method : DriverRegisteredConditionTest.class.getDeclaredMethods()) {
            DisplayName name = method.getAnnotation(DisplayName.class);
            if (name != null) {
                assertThat(name.value()).as(method.getName()).doesNotContain(removedCase);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0303")
    @Test
    @DisplayName("DRV-054 a program that does not need the database for what it runs gets none, even with a usable registration")
    void theProgramMayNotNeedTheDatabase() {
        ApplicationContextRunner program = new ApplicationContextRunner()
                .withUserConfiguration(GuardedByAProgramThatDoesNotNeedIt.class);
        program.withPropertyValues("ledger.jdbc.driver.jar=" + slashed(DRIVER_JAR),
                "ledger.jdbc.driver.class-name=" + PostgresDriver.CLASS_NAME, "ledger.jdbc.driver.sha256=" + sha())
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("database"));
    }
}
