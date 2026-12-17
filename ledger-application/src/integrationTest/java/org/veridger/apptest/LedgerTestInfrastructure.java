// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.time.Clock;
import java.util.List;
import javax.sql.DataSource;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestDataSourceConfiguration;
import org.veridger.testing.database.TestSchemaInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

/**
 * The infrastructure of a context on a schema of its own that the real files migrate when the context starts: the import tool of
 * ledger-migrate-1x and the upgrade tests, which start from an empty or an older schema. It adds the schema migration to the beans
 * of {@link LedgerTestBeans}. The database is the PostgreSQL of the test PC: {@link TestDataSourceConfiguration} supplies the
 * {@link DataSource} (every connection in the schema of the context), and the schema is the one that {@code TestSchemaInitializer}
 * named with the product setting {@code ledger.schema.name}; the real migrator creates it and the tables in it.
 *
 * <p>This class lives outside {@code org.veridger.application} on purpose: the application scans its own package
 * for components, and a test configuration that it found by itself would be part of every context.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({TestDataSourceConfiguration.class, LedgerTestBeans.class})
public class LedgerTestInfrastructure {

    /** The versions that the migration applied to the database of the context. */
    public record SchemaMigrated(List<Integer> versions) {
    }

    @Bean
    SchemaMigrated schemaMigrated(DataSource dataSource, Clock clock, Environment environment) {
        return new SchemaMigrated(TestSchemaServices.migrator(dataSource,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                        environment.getRequiredProperty(TestSchemaInitializer.SCHEMA_PROPERTY)), clock).migrate());
    }
}
