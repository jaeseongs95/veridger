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
 * A test class of the MCP server on a fresh installation: the database is a copy of the migrated template, the common
 * codes of the schema files are there, but no defect category has been added yet. Everything else is as in {@link McpServerTest}; the context
 * is a second one because its configuration differs.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, AttachmentTestInitializer.class})
@SpringBootTest(classes = LedgerMcpServerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {McpTestSettings.QUIET_BANNER, McpTestSettings.QUIET_LOG, McpTestSettings.NO_JMX,
            McpTestSettings.TOKEN_PROPERTY, McpTestSettings.POLL_PROPERTY, McpTestSettings.ORIGIN_PROPERTY})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import(McpTestDatabase.class)
@ExtendWith(McpExtension.class)
public @interface McpFreshInstallationTest {
}
