// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.TestApplication;
import org.veridger.apptest.ClonedLedgerInfrastructure;
import org.veridger.apptest.LedgerTestSettings;
import org.veridger.migrate1x.database.LegacySourceConfiguration;
import org.veridger.migrate1x.database.LegacySourceWiring;
import org.veridger.migrate1x.database.LegacyTargetRepository;
import org.veridger.migrate1x.fixture.LegacyLedger;
import org.veridger.migrate1x.service.ImportServices;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

/**
 * The application context of the import tests: a fresh installation of 2.0 (a database of its own copied from the migrated template,
 * no categories: the state the import needs) in the real application context of the services, with the services of the tool
 * ({@link ImportServices} and the write side {@link LegacyTargetRepository}) added, whose 1.x source is read through {@code source}
 * (the read-only account of {@code legacy}, or a wrapper of it) in the schema of {@code legacy}. The context is closed when the test body returns, and the
 * database of the context, a bean of it, is dropped then (its schema named by {@link ClonedDatabaseInitializer}). The 1.x data source
 * is the bean of {@link LegacySource}.
 */
public final class ImportRunners {

    /** The 1.x data source of the context that is starting: what {@link LegacySource} declares as the bean. */
    private static final ScopedValue<DataSource> SOURCE = ScopedValue.newInstance();

    private ImportRunners() {
    }

    /**
     * The 1.x data source of an import context under the name of the production pool ({@link LegacySourceConfiguration#DATA_SOURCE},
     * which the production wiring {@link LegacySourceWiring} takes by name): the data source the test hands to the runner (the
     * read-only account of the legacy ledger, or a wrapper of it). The test owns it, so the context does not close it. The production
     * {@link LegacySourceConfiguration}, which would open a pool of its own under that name, is not part of the context.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class LegacySource {

        @Bean(name = LegacySourceConfiguration.DATA_SOURCE, destroyMethod = "")
        DataSource legacySourceDataSource() {
            return SOURCE.get();
        }
    }

    /**
     * @param configurations extra configurations replace beans of the context (a test that injects a failure into the write side
     *                       of the import)
     */
    public static void importing(LegacyLedger legacy, DataSource source, Consumer<LedgerAppContext> test,
            Class<?>... configurations) {
        run(runner -> runner.withInitializer(new ClonedDatabaseInitializer())
                .withUserConfiguration(ClonedLedgerInfrastructure.class), legacy, source, test, configurations);
    }

    /**
     * Like {@link #importing}, with the new schema in the database of the 1.x ledger (a schema of its own there, migrated by the
     * schema files when the context starts, and dropped with it): the arrangement of an installation that keeps both ledgers in
     * one PostgreSQL database, for the test that checks that arrangement ({@link LedgerSchemaInTheLegacyDatabase}).
     */
    public static void importingInTheLegacyDatabase(LegacyLedger legacy, DataSource source, Consumer<LedgerAppContext> test) {
        TestDatabase database = TestDatabase.shared();
        String schema = database.reserveSchemaName();
        try {
            run(runner -> runner.withPropertyValues(ClonedDatabaseInitializer.SCHEMA_PROPERTY + "=" + schema)
                    .withUserConfiguration(LedgerSchemaInTheLegacyDatabase.class), legacy, source, test);
        } finally {
            database.drop(schema);
        }
    }

    private static void run(UnaryOperator<ApplicationContextRunner> database, LegacyLedger legacy, DataSource source,
            Consumer<LedgerAppContext> test, Class<?>... configurations) {
        ApplicationContextRunner runner = database.apply(new ApplicationContextRunner()
                .withUserConfiguration(TestApplication.class)
                .withPropertyValues(LedgerTestSettings.QUIET_BANNER, LedgerTestSettings.QUIET_LOG,
                        LedgerTestSettings.NO_JMX))
                .withUserConfiguration(ImportServices.class, LegacyTargetRepository.class)
                .withUserConfiguration(configurations)
                // the settings the wiring reads; the connection is the bean of LegacySource, so the url is never opened
                .withPropertyValues("ledger.import.source.url=jdbc:unused:test",
                        "ledger.import.source.schema=" + legacy.schema())
                // the 1.x data source is a bean of the context, as the pool is in production (LegacySourceConfiguration). The
                // 1.x JdbcClient, its transaction manager and the repository are the production ones (LegacySourceWiring).
                .withUserConfiguration(LegacySource.class, LegacySourceWiring.class);
        ScopedValue.where(SOURCE, source).run(() -> runner.run(context -> {
            assertThat(context).hasNotFailed();
            test.accept(new LedgerAppContext(context));
        }));
    }
}
