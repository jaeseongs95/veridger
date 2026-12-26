// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaFileApplier;
import org.veridger.database.schema.LedgerSchemaConfiguration;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.SchemaGuard;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;
import org.veridger.database.support.Databases;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/**
 * SCH-031: the schema services are components found by the scan of their configuration (not {@code @Bean} methods), and
 * the startup guard exists only for an application that imports it: the command line tool imports the services and checks
 * on demand, the web applications import the guard and refuse to start on a schema that is not up to date. Tested with the
 * Spring Boot {@code ApplicationContextRunner} on the PostgreSQL of the test PC (a schema of its own per test).
 */
@VeridgerKind("INT")
class SchemaWiringTest {

    private static ApplicationContextRunner runner(DataSource pool, Class<?> configuration) {
        String schema = TestSql.client(pool).sql("SELECT current_schema()").query(String.class).single();
        return new ApplicationContextRunner().withUserConfiguration(configuration)
                // the pool belongs to the test, which runs several contexts on it: a context must not close it with itself
                .withBean(DataSource.class, () -> pool, definition -> definition.setDestroyMethodName(""))
                // the JdbcClient, the JdbcTemplate and the transaction manager are the ones Spring Boot makes for an application
                .withBean(JdbcClient.class, () -> JdbcClient.create(pool))
                .withBean(JdbcTemplate.class, () -> new JdbcTemplate(pool))
                .withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class,
                        TransactionAutoConfiguration.class, JacksonAutoConfiguration.class))
                .withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues("ledger.schema.name=" + schema, "ledger.schema.require-utc=false");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0110")
    @Test
    @DisplayName("SCH-031 / TXD-011 / RUN-029 the schema configuration makes the four services and no guard")
    void theServicesAreComponentsAndThereIsNoGuard() {
        try (Databases databases = new Databases()) {
            DataSource pool = databases.newDataSource();
            runner(pool, LedgerSchemaConfiguration.class).run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(SchemaMigrator.class)
                        .hasSingleBean(GrantApplier.class).hasSingleBean(SchemaVerifier.class)
                        .hasSingleBean(UtcSessionCheck.class).doesNotHaveBean(SchemaGuard.class)
                        .hasSingleBean(SchemaFileApplier.class).hasSingleBean(SchemaHistoryRepository.class)
                        .hasSingleBean(SessionClockRepository.class).hasSingleBean(DatabaseEncodingRepository.class);
                // the service that applies one file runs in the transaction of the container (the proxy of @Transactional)
                assertThat(AopUtils.isAopProxy(context.getBean(SchemaFileApplier.class))).isTrue();
                // so does the grant step (TXF-005): several GRANT statements are one transaction, a service method
                assertThat(AopUtils.isAopProxy(context.getBean(GrantApplier.class))).isTrue();
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0111")
    @Test
    @DisplayName("SCH-031 the guard configuration adds the guard: it stops the start on a database that was never migrated (SCHEMA_HISTORY_MISSING) and lets an up-to-date schema start")
    void theGuardStopsOrLetsTheApplicationStart() {
        try (Databases databases = new Databases()) {
            DataSource pool = databases.newDataSource();
            runner(pool, LedgerSchemaGuardConfiguration.class).run(context -> assertThat(context).hasFailed()
                    .getFailure().hasStackTraceContaining("SCHEMA_HISTORY_MISSING"));

            DataSource migrated = Databases.tablesOf(databases.newDatabase());
            runner(migrated, LedgerSchemaGuardConfiguration.class).run(context -> assertThat(context).hasNotFailed()
                    .hasSingleBean(SchemaGuard.class).hasSingleBean(SchemaVerifier.class));
        }
    }
}
