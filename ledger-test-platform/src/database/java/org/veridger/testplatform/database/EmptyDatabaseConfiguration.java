// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * The database of a Spring test context that starts without the schema of the product: an empty database of its own
 * ({@link TestDatabases#newEmptyDatabase()}), made when the context creates its beans and dropped when the context destroys them
 * (the inferred destroy method is {@link ClonedDatabase#close()}), and the owner account's connections in the schema
 * {@link TestDatabases#SCHEMA}, which {@link ClonedDatabaseInitializer} names in {@code ledger.schema.name}. The schema does not exist
 * until the context migrates it with the real schema files: for the tests of an upgrade and of the import tool.
 */
@Configuration(proxyBeanMethods = false)
public class EmptyDatabaseConfiguration {

    @Bean
    ClonedDatabase ledgerTestDatabase() {
        return TestDatabases.shared().newEmptyDatabase();
    }

    /** {@code @Primary}, as the ledger data source of the product is: a test that adds a second data source keeps this one the default. */
    @Bean
    @Primary
    DataSource dataSource(ClonedDatabase ledgerTestDatabase) {
        return new SchemaDataSource(ledgerTestDatabase.owner(), TestDatabases.SCHEMA);
    }

    /** The statements of the tests themselves. */
    @Bean
    TestSql testSql(DataSource dataSource) {
        return new TestSql(TestSql.client(dataSource));
    }
}
