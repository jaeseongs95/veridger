// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.veridger.database.driver.ApplicationAccountConfiguration;
import org.veridger.database.driver.ApplicationAccountSettings;
import org.veridger.database.driver.LedgerDataSourceConfiguration;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.servertool.owner.OwnerAccountPropertySource;

/**
 * The database of a deployment: the DataSource of the registered JDBC driver (settings {@code ledger.jdbc.*}; the password
 * arrives through the secret store, a configtree property source). Like {@link CliLedgerConfiguration} it exists only when {@link CliDatabaseCondition}
 * holds, so a machine without a driver never tries to connect. The schema guard of the server applications is not imported:
 * the CLI checks the schema per command ({@link SchemaReadiness}), because {@code migrate} must be able to start on an
 * empty database.
 *
 * <p>The application account: a run of {@code migrate} or {@code setup} connects as the owner account (the DDL account,
 * {@link OwnerAccountPropertySource}), which shadows {@code ledger.jdbc.username} and {@code ledger.jdbc.password}. The check
 * of {@code setup} whether the application account itself can use the schema needs the settings of that account, so they are
 * bound from the property sources without the owner account (the same settings the servers connect with).
 */
@Configuration(proxyBeanMethods = false)
@Conditional(CliDatabaseCondition.class)
@Import({LedgerDataSourceConfiguration.class, ApplicationAccountConfiguration.class})
public class CliDriverDataSourceConfiguration {

    private static final String ATTACHED_VIEW = "configurationProperties";

    /**
     * A {@code @Bean} method because the settings are bound from a filtered view of the environment, which no annotation can say.
     * The check itself is made by {@link ApplicationAccountConfiguration} of the database module from these settings.
     */
    @Bean
    ApplicationAccountSettings applicationAccountSettings(ConfigurableEnvironment environment) {
        MutablePropertySources sources = new MutablePropertySources(environment.getPropertySources());
        sources.remove(OwnerAccountPropertySource.SOURCE_NAME);
        // the attached view of the environment would show the owner account again (Boot names it "configurationProperties",
        // ConfigurationPropertySources.attach, the name itself is not public)
        sources.remove(ATTACHED_VIEW);
        Binder binder = new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources));
        return binder.bind("ledger.jdbc", LedgerJdbcProperties.class).map(ApplicationAccountSettings::new)
                .orElse(ApplicationAccountSettings.NOT_CONFIGURED);
    }
}
