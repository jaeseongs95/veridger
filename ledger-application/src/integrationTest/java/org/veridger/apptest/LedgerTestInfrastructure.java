// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.time.Clock;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.veridger.testplatform.database.EmptyDatabaseConfiguration;
import org.veridger.testplatform.database.SchemaServices;

/**
 * The infrastructure of a context whose schema the real files migrate when the context starts: the upgrade tests, which start from
 * an empty or an older schema. It adds the schema migration to the beans of {@link LedgerTestBeans}. The database is an empty
 * database of the context on the PostgreSQL of the test PC ({@link EmptyDatabaseConfiguration}: its {@link DataSource} has every
 * connection in the schema that {@link ClonedDatabaseInitializer} names with the product setting {@code ledger.schema.name}, which
 * the context names as its initializer); the real migrator creates the schema and the tables in it. A test that starts from an older
 * schema declares a {@link SchemaPrepared} bean that builds it first.
 *
 * <p>This class lives outside {@code org.veridger.application} on purpose: the application scans its own package
 * for components, and a test configuration that it found by itself would be part of every context.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({EmptyDatabaseConfiguration.class, LedgerTestBeans.class})
public class LedgerTestInfrastructure {

    /** The versions that the migration applied to the database of the context. */
    public record SchemaMigrated(List<Integer> versions) {
    }

    /** Present once a test built the older schema that the migration of the context starts from. */
    public record SchemaPrepared() {
    }

    @Bean
    SchemaMigrated schemaMigrated(DataSource dataSource, Clock clock, Environment environment,
            ObjectProvider<SchemaPrepared> prepared) {
        // a test that starts from an older schema builds it before the migration of the context runs
        prepared.getIfAvailable();
        return new SchemaMigrated(SchemaServices.migrator(dataSource,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                        environment.getRequiredProperty(ClonedDatabaseInitializer.SCHEMA_PROPERTY)), clock).migrate());
    }
}
