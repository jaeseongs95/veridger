// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.util.Map;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * Names the schema of the copied database of a Spring test context in the product setting {@code ledger.schema.name} before the
 * context reads its settings: {@link TestDatabases#SCHEMA}, the schema of every copy of the migrated template. The copy itself is
 * a bean that the context declares ({@link ClonedDatabaseConfiguration}, imported by {@link ClonedDataSourceConfiguration}).
 */
public final class ClonedDatabaseInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /** The product setting that names the schema of the tables. */
    public static final String SCHEMA_PROPERTY = "ledger.schema.name";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ledger-test-database",
                Map.of(SCHEMA_PROPERTY, TestDatabases.SCHEMA)));
    }
}
