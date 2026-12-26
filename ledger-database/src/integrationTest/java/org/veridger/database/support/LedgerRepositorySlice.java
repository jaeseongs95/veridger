// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.time.Clock;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.jdbc.LedgerJdbcConfiguration;
import org.veridger.database.schema.LedgerSchemaConfiguration;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.ClonedDatabaseConfiguration;
import org.veridger.testplatform.database.SchemaDataSource;

/**
 * The slice of the repository tests of the database module ({@link LedgerDataJdbcTest}, principle 7.2): the ledger's Spring Data
 * JDBC configuration with its repositories, the schema services, a clock, a JDBC client and the JSON mapper of Spring Boot, and the
 * database of the context (a copy of the migrated template, {@link ClonedDatabaseConfiguration}) behind a
 * {@link RecordingDataSource}, which a test can ask which statements a call sent. When the context starts, the migrator of the product checks the copy and finds nothing to apply.
 */
@Configuration(proxyBeanMethods = false)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({LedgerJdbcConfiguration.class, LedgerSchemaConfiguration.class, ClonedDatabaseConfiguration.class})
public class LedgerRepositorySlice {

    @Bean
    RecordingDataSource dataSource(ClonedDatabase ledgerTestDatabase) {
        return new RecordingDataSource(SchemaDataSource.of(ledgerTestDatabase.owner(),
                Objects.requireNonNull(ledgerTestDatabase.schema(), "ledger test database schema")));
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    /** Builds the schema once, when the context starts (DDL is not part of the rolled back test transaction). */
    @Bean
    SmartInitializingSingleton schemaIsMigrated(SchemaMigrator migrator) {
        return migrator::migrate;
    }
}
