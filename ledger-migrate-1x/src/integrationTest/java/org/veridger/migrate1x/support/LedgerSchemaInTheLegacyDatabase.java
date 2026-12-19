// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.support;

import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.veridger.apptest.LedgerTestBeans;
import org.veridger.apptest.LedgerTestInfrastructure.SchemaMigrated;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.veridger.testplatform.database.SchemaServices;

/**
 * The ledger of an import context in the database of the 1.x ledger ({@link TestDatabase}, where {@code LegacyLedger} keeps its
 * schemas): the owner account's connections in the schema that the runner reserved there and names with the product setting
 * {@code ledger.schema.name} ({@link ImportRunners#importingInTheLegacyDatabase}), migrated by the real schema files when the context
 * starts, with the beans of {@link LedgerTestBeans}. The runner drops the schema when the context has closed.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(LedgerTestBeans.class)
public class LedgerSchemaInTheLegacyDatabase {

    /**
     * {@code @Primary}, as the ledger data source of the product is: the 1.x data source of the context stays a bean of its own name.
     * The shared pool of the test database is never closed by the context (the destroy method of the scoped data source closes only a
     * pool of its own, and it has none).
     */
    @Bean
    @Primary
    DataSource dataSource(Environment environment) {
        return TestDatabase.scoped(TestDatabase.shared().pool(),
                environment.getRequiredProperty(ClonedDatabaseInitializer.SCHEMA_PROPERTY));
    }

    @Bean
    SchemaMigrated schemaMigrated(DataSource dataSource, Clock clock, Environment environment) {
        return new SchemaMigrated(SchemaServices.migrator(dataSource,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                        environment.getRequiredProperty(ClonedDatabaseInitializer.SCHEMA_PROPERTY)), clock).migrate());
    }
}
