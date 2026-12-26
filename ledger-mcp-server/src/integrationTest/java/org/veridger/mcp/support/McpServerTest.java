// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.mcp.LedgerMcpServerApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * A test class of the MCP server: the real server in a Spring Boot context on a random port (Streamable HTTP at
 * {@code /mcp}), on the PostgreSQL of the test PC in a database of its own, copied from the template that the real schema files have
 * built. The
 * tests talk to it with the MCP Java SDK client ({@link McpSession}); nothing is mocked. Spring's test context cache
 * shares the one context (and its database) between the test classes that use the same annotations; every test works in
 * a project of its own ({@link Scenario}), so they do not collide, also when classes run at the same time; tests that write
 * nothing share one seeded project ({@link SharedSeed}). A class that looks at more than its project says so
 * ({@link SharedResources}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, AttachmentTestInitializer.class})
@SpringBootTest(classes = LedgerMcpServerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {McpTestSettings.QUIET_BANNER, McpTestSettings.QUIET_LOG, McpTestSettings.NO_JMX,
            McpTestSettings.TOKEN_PROPERTY, McpTestSettings.POLL_PROPERTY, McpTestSettings.ORIGIN_PROPERTY})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import(McpTestInfrastructure.class)
@ExtendWith(McpExtension.class)
public @interface McpServerTest {
}
