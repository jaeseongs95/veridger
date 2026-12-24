// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.time.Clock;
import org.veridger.application.admin.HostKeyService;
import org.veridger.testplatform.database.ClonedDataSourceConfiguration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The database of an MCP test context and what the tests reach it with. The database is a copy of the migrated template of the
 * test platform, a bean of the context that {@link ClonedDataSourceConfiguration} imports (the real {@code db/V*.sql} files built
 * the template, so the schema is there before the server registers its tools; {@link ClonedDatabaseInitializer} names its schema);
 * the {@code DataSource} is the copy's ({@link ClonedDataSourceConfiguration}). The defect categories of an installation that has been set up are not part of it
 * ({@link McpTestInfrastructure}), so a context can start the way a fresh installation does.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(ClonedDataSourceConfiguration.class)
public class McpTestDatabase {

    @Bean
    ProjectNumbers projectNumbers() {
        return new ProjectNumbers();
    }

    @Bean
    GrantTurns grantTurns() {
        return new GrantTurns();
    }

    /** The host key pair of the test PC (the hook and the owner of the tests, see {@link KeyRing}). */
    @Bean
    KeyRing keyRing(HostKeyService owner, Clock clock) {
        return new KeyRing(owner, clock);
    }
}
