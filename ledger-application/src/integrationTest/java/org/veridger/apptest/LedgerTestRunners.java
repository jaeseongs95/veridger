// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.function.Consumer;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.TestApplication;
import org.veridger.testplatform.database.ClonedDataSourceConfiguration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The application contexts that differ from the shared context of {@code @LedgerServiceTest}: another time zone of
 * the database session, a fresh installation without categories, and a restart of the application on the schema of
 * a running one. Each is a combination of configurations and properties of Spring Boot's
 * {@link ApplicationContextRunner}; the context is closed when the test body returns, and a context that got a database
 * of its own (a copy of the migrated template, a bean of {@link ClonedDataSourceConfiguration} whose schema
 * {@link ClonedDatabaseInitializer} names) drops it then.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LedgerTestRunners {

    private static ApplicationContextRunner application(String... properties) {
        return new ApplicationContextRunner().withUserConfiguration(TestApplication.class)
                .withPropertyValues(LedgerTestSettings.QUIET_BANNER, LedgerTestSettings.QUIET_LOG,
                        LedgerTestSettings.NO_JMX)
                .withPropertyValues(properties);
    }

    /** A context on a database of its own: the runner of a fresh installation. */
    private static ApplicationContextRunner freshDatabase(String... properties) {
        return application(properties).withInitializer(new ClonedDatabaseInitializer());
    }

    private static void run(ApplicationContextRunner runner, ThrowingConsumer<LedgerAppContext> test) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            test.accept(new LedgerAppContext(context));
        });
    }

    /** A new migrated database with the categories, whose sessions run in {@code zone}. */
    public static void inZone(String zone, Consumer<LedgerAppContext> test) {
        run(freshDatabase(ClonedDataSourceConfiguration.ZONE_PROPERTY + "=" + zone)
                .withUserConfiguration(ClonedLedgerInfrastructure.class, LedgerTestCategories.class), test::accept);
    }

    /** A fresh installation: a new migrated database whose category list is still empty. */
    public static void withoutCategories(ThrowingConsumer<LedgerAppContext> test) {
        run(freshDatabase().withUserConfiguration(ClonedLedgerInfrastructure.class), test);
    }

    /**
     * One more application on the data source, the schema and the clock of {@code running} (a restart of the server). The
     * schema is the one of the running context ({@code ledger.schema.name}); the restart gets no schema of its own, and
     * the schema is dropped with the running context.
     */
    public static void restartOf(LedgerAppContext running, Consumer<ApplicationContext> test) {
        String schema = running.bean(Environment.class)
                .getRequiredProperty(ClonedDatabaseInitializer.SCHEMA_PROPERTY);
        application(ClonedDatabaseInitializer.SCHEMA_PROPERTY + "=" + schema)
                // the data source belongs to the running context: the restart must not close it with itself
                .withBean("dataSource", DataSource.class, () -> running.bean(DataSource.class),
                        definition -> definition.setDestroyMethodName(""))
                .withBean("clock", Clock.class, running::clock)
                // the host key pair of the running context: its key is registered in the schema, so it signs for the restart
                .withBean(TestKeyRing.class, running::keys)
                .withInitializer(LedgerTestRunners::signingAsTheRunningContext)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    test.accept(context);
                });
    }

    /**
     * The stand-in of the hook for the restart: the signing verifier, as the running context has it, with the host key pair and
     * the clock of the running context (beans of the restart above), so the host key that is registered in the schema already
     * signs for the restarted application too. Like in the running context it is the primary verifier, and the real one stays a
     * bean of its own type. Each dependency is named here, from the restart's own beans: the real verifier and the host key
     * service of the ledger services, and the transaction manager that Spring Boot makes for the data source.
     */
    private static void signingAsTheRunningContext(ConfigurableApplicationContext restart) {
        if (!(restart instanceof GenericApplicationContext registry)) {
            throw new IllegalStateException("the restart context cannot register beans: " + restart.getClass().getName());
        }
        registry.registerBean(SigningAttestationVerifier.class,
                () -> new SigningAttestationVerifier(restart.getBean(SignedAttestationVerifier.class),
                        restart.getBean(TestKeyRing.class), restart.getBean(Clock.class), restart.getBean(HostKeyService.class),
                        restart.getBean(PlatformTransactionManager.class)),
                definition -> definition.setPrimary(true));
    }
}
