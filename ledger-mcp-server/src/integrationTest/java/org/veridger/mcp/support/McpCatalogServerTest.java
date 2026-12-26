// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.annotation.Import;

/**
 * A test class that changes what the server lists: the common codes of its database, the tools of {@link ProbeTools} and the
 * version marker of one of them ({@link CatalogServer}). Everything else is as in {@link McpServerTest}. The classes with this
 * annotation share one server, one after another.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@McpServerTest
@Import(CatalogServer.class)
@ResourceLock(SharedResources.SERVER_START)
public @interface McpCatalogServerTest {
}
