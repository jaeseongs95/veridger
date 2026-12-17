// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.util.Map;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.MapPropertySource;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.TestDatabases;

/**
 * Gives a Spring test context a migrated database of its own, copied from the template of the test platform: the copy is a bean
 * ({@link ClonedDatabase}) that the data source of the context reaches, the product setting {@code ledger.schema.name} names its
 * schema, and the copy is dropped when the context closes. The context cache of Spring keeps one context, and so one copy, per
 * configuration.
 */
public final class ClonedDatabaseInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /** The product setting that names the schema of the tables. */
    public static final String SCHEMA_PROPERTY = "ledger.schema.name";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        ClonedDatabase copy = TestDatabases.shared().newDatabase();
        context.getBeanFactory().registerSingleton("ledgerTestDatabase", copy);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ledger-test-database",
                Map.of(SCHEMA_PROPERTY, copy.schema())));
        context.addApplicationListener(event -> {
            if (event instanceof ContextClosedEvent closed && closed.getApplicationContext() == context) {
                copy.close();
            }
        });
    }
}
