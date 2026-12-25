// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

/**
 * The data source of a Spring test context on its copied database ({@link ClonedDatabaseConfiguration}): the owner account's
 * connections in the schema of the tables, sessions in UTC. A context whose sessions must run in another time zone
 * ({@value #ZONE_PROPERTY}) gets a pool of its own in that zone, closed with the copy when the context closes.
 */
@Configuration(proxyBeanMethods = false)
@Import(ClonedDatabaseConfiguration.class)
public class ClonedDataSourceConfiguration {

    /** The time zone of the database sessions of a context; UTC when absent. */
    public static final String ZONE_PROPERTY = "ledger.test.session-zone";

    /** {@code @Primary}, as the ledger data source of the product is: a test that adds a second data source keeps this one the default. */
    @Bean
    @Primary
    DataSource dataSource(ClonedDatabase ledgerTestDatabase, Environment environment) {
        String zone = environment.getProperty(ZONE_PROPERTY, "UTC");
        String schema = Objects.requireNonNull(ledgerTestDatabase.schema(), "schema");
        if ("UTC".equals(zone)) {
            return new SchemaDataSource(ledgerTestDatabase.owner(), schema);
        }
        return new SchemaDataSource(ledgerTestDatabase.newOwnerPool(zone), schema);
    }

    /** The statements of the tests themselves. */
    @Bean
    TestSql testSql(DataSource dataSource) {
        return new TestSql(TestSql.client(dataSource));
    }
}
