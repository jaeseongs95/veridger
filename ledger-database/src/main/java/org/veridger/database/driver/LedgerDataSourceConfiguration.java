// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.veridger.database.schema.SchemaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * The application's DataSource from the registered driver. Without a registration the context fails to start with
 * DRIVER_NOT_CONFIGURED; the bean order closes the pool before the driver's class loader.
 *
 * <p>The two beans are {@code @Bean} methods, and not components, for one reason: neither can be made by the container
 * from its class. The driver is created at run time from a jar that the user registered ({@link DriverLoader}, in a class
 * loader of its own), and the pool is built around that driver instance, which Spring Boot's {@code DataSource}
 * auto-configuration cannot do (it loads a driver class by name from the application class path, see
 * {@link DriverDataSources}).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({LedgerJdbcProperties.class, SchemaProperties.class})
@Import(DriverLoader.class)
public class LedgerDataSourceConfiguration {

    /**
     * The driver of the registered jar (the instance comes out of a run-time class loader): the one load of the context
     * ({@link LoadedDriver}). Where {@link DriverRegisteredCondition} let this configuration in, the condition has loaded it
     * already and this returns that driver; in a program without the condition (the MCP server) this makes the one load.
     * The {@link LoadedDriver} owns the driver and closes it when the context closes, so this bean has no destroy method;
     * it is registered as a dependent of that owner, so the pool built on it is closed first.
     */
    @Bean(destroyMethod = "")
    RegisteredDriver registeredDriver(ConfigurableListableBeanFactory beanFactory, DriverLoader loader,
            LedgerJdbcProperties properties) {
        RegisteredDriver driver = LoadedDriver.of(beanFactory, () -> loader.load(properties.driver())).require();
        beanFactory.registerDependentBean(LoadedDriver.BEAN_NAME, "registeredDriver");
        return driver;
    }

    /**
     * A pool around the registered driver: an external type (Hikari) whose driver is not on the class path of Boot. It is the
     * primary {@link DataSource}: the command line tool of another program may have a second data source, and every
     * injection point that does not name that one, and the auto-configuration of Spring Boot (the {@code JdbcClient}, the
     * transaction manager), take this one.
     */
    @Bean(destroyMethod = "close")
    @Primary
    HikariDataSource dataSource(RegisteredDriver registeredDriver, LedgerJdbcProperties properties,
            SchemaProperties schema) {
        return DriverDataSources.create(registeredDriver, properties, schema.name());
    }
}
