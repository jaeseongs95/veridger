// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;

/**
 * The data source of a Spring test context on its copied database ({@link ClonedDatabaseInitializer}): the owner account's
 * connections in the schema of the tables, sessions in UTC.
 */
@Configuration(proxyBeanMethods = false)
public class ClonedDataSourceConfiguration {

    /** {@code @Primary}, as the ledger data source of the product is: a test that adds a second data source keeps this one the default. */
    @Bean
    @Primary
    DataSource dataSource(ClonedDatabase ledgerTestDatabase) {
        return new SchemaDataSource(ledgerTestDatabase.owner(), ledgerTestDatabase.schema());
    }
}
