// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;

/**
 * The check whether the application account can use the ledger schema ({@link ApplicationAccountAccess}), for the tool that runs
 * as the owner account. It needs the registered driver of {@link LedgerDataSourceConfiguration} and the settings of the
 * application account ({@link ApplicationAccountSettings}, a bean of the tool).
 *
 * <p>The check asks over the connections of the application account, a second data source that is genuinely needed (principle
 * 3.9: the run itself is connected as the owner account, so the ledger data source cannot answer). The data source, its
 * {@code JdbcClient}, its history repository and its verifier are beans that are no default candidates: only an injection that
 * names them gets them, so everything that asks for one of these types still gets the one of the ledger, and Boot's
 * configurations of the missing or single data source do not see them. They are lazy, so none is made when no application
 * account is configured ({@code JdbcClient.create} opens no connection and owns no pool).
 */
@Configuration(proxyBeanMethods = false)
public class ApplicationAccountConfiguration {

    private static final String CONNECTIONS = "applicationAccountDataSource";
    private static final String CLIENT = "applicationAccountJdbcClient";
    private static final String HISTORY = "applicationAccountSchemaHistory";
    private static final String VERIFIER = "applicationAccountSchemaVerifier";

    /** A {@code @Bean} method because the data source is made from settings that the tool binds, over the registered driver. */
    @Bean(name = CONNECTIONS, defaultCandidate = false)
    @Lazy
    DataSource applicationAccountDataSource(RegisteredDriver driver, ApplicationAccountSettings account,
            SchemaProperties schema) {
        return DriverDataSources.applicationAccountDataSource(driver,
                Objects.requireNonNull(account.settings(), "application account"), schema.name());
    }

    /** A {@code @Bean} method because {@code JdbcClient} is a class of Spring. */
    @Bean(name = CLIENT, defaultCandidate = false)
    @Lazy
    JdbcClient applicationAccountJdbcClient(@Qualifier(CONNECTIONS) DataSource connections) {
        return JdbcClient.create(connections);
    }

    /** A {@code @Bean} method because this is a second bean of a component class, over the other data source. */
    @Bean(name = HISTORY, defaultCandidate = false)
    @Lazy
    SchemaHistoryRepository applicationAccountSchemaHistory(@Qualifier(CLIENT) JdbcClient jdbc,
            @Qualifier(CONNECTIONS) DataSource connections) {
        return new SchemaHistoryRepository(jdbc, connections);
    }

    /** A {@code @Bean} method because this is a second bean of a component class, over the other history. */
    @Bean(name = VERIFIER, defaultCandidate = false)
    @Lazy
    SchemaVerifier applicationAccountSchemaVerifier(@Qualifier(HISTORY) SchemaHistoryRepository history,
            ResourcePatternResolver resolver, SchemaProperties schema, GrantTemplate grants) {
        return new SchemaVerifier(history, resolver, schema, grants);
    }

    /** A {@code @Bean} method because the type is made from the settings that the tool binds. */
    @Bean
    ApplicationAccountAccess applicationAccountAccess(ApplicationAccountSettings account,
            @Qualifier(VERIFIER) ObjectProvider<SchemaVerifier> verifier) {
        LedgerJdbcProperties application = account.settings();
        return application == null ? ApplicationAccountAccess.notConfigured()
                : new ApplicationAccountAccess(application.username(), verifier.getObject());
    }
}
