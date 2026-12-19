// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.CommandLinePropertySource;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.testing.database.CountingDriverJar;
import org.veridger.testing.database.TestDatabaseSettings;

/**
 * The condition of the tool's database beans ({@link DatabaseCondition}) in an {@code ApplicationContextRunner}, with the shape of
 * the tool: the condition on two configuration classes ({@link LedgerConfiguration} and {@link DriverDataSourceConfiguration}),
 * one of which imports the data source of the product. The registered driver is a jar that counts its loads.
 */
class DatabaseConditionTest {

    @Configuration(proxyBeanMethods = false)
    @Conditional(DatabaseCondition.class)
    static class LedgerUnderTheCondition {

        @Bean
        String databaseBean() {
            return "made";
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(DatabaseCondition.class)
    @Import(LedgerDataSourceConfiguration.class)
    static class DataSourceUnderTheCondition {
    }

    @TempDir
    Path directory;

    private static ApplicationContextRunner importing(CountingDriverJar jar) {
        TestDatabaseSettings settings = TestDatabaseSettings.fromSystemProperties();
        return new ApplicationContextRunner().withUserConfiguration(LedgerUnderTheCondition.class, DataSourceUnderTheCondition.class)
                .withPropertyValues(CommandLinePropertySource.DEFAULT_NON_OPTION_ARGS_PROPERTY_NAME + "=import-1x")
                .withPropertyValues(jar.registration())
                .withPropertyValues("ledger.jdbc.url=" + settings.url(), "ledger.jdbc.username=" + settings.user(),
                        "ledger.jdbc.password=" + settings.ownerPassword().orElseThrow(), "ledger.jdbc.pool-size=1");
    }

    @Test
    @DisplayName("import-1x loads the registered driver once: the condition on two classes in both configuration phases and the registeredDriver bean share one load, and closing the context closes it")
    void theDriverIsLoadedOncePerContext() {
        CountingDriverJar jar = CountingDriverJar.loading(directory);

        importing(jar).run(context -> {
            assertThat(context).hasNotFailed().hasBean("databaseBean").hasSingleBean(RegisteredDriver.class);
            assertThat(jar.loads()).as("one load for the whole context").hasSize(1);
        });

        assertThat(jar.loads()).hasSize(1);
        assertThat(jar.loads().getFirst()).as("the context closed the driver").doesNotExist();
    }

    @Test
    @DisplayName("a registered driver whose load fails is tried once per context: no database bean, the context still starts (the command then answers DRIVER_NOT_CONFIGURED)")
    void aFailedLoadIsTriedOncePerContext() {
        CountingDriverJar jar = CountingDriverJar.refusing(directory);

        importing(jar).run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("databaseBean")
                .doesNotHaveBean(RegisteredDriver.class));

        assertThat(jar.loads()).as("the failed load was not tried again").hasSize(1);
    }
}
