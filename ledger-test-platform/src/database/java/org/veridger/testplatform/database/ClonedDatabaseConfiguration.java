// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The database of a Spring test context: a copy of the migrated template of the test platform ({@link TestDatabases#newDatabase()}),
 * made when the context creates its beans and dropped when the context destroys them (the inferred destroy method of a bean is
 * {@link ClonedDatabase#close()}), also when the context fails to start. Its schema is {@link TestDatabases#SCHEMA}, the one that
 * {@link ClonedDatabaseInitializer} names in {@code ledger.schema.name}. The context cache of Spring keeps one context, and so one
 * copy, per configuration.
 */
@Configuration(proxyBeanMethods = false)
public class ClonedDatabaseConfiguration {

    @Bean
    ClonedDatabase ledgerTestDatabase() {
        return TestDatabases.shared().newDatabase();
    }
}
