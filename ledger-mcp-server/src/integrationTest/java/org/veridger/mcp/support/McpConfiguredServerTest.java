// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.test.context.TestPropertySource;

/**
 * A test class of the server that an owner has configured: an address for the transfer of files, {@code artifact_chunk} not allowed,
 * requests of 4 KB at the most, and a {@code server.address} that would open it to the network. Everything else is as in
 * {@link McpServerTest}. The classes with this annotation share one server.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@McpServerTest
@TestPropertySource(properties = {"server.address=0.0.0.0", "ledger.mcp.max-request-size=4KB",
    McpTestSettings.ATTACHMENTS_TRANSFER_URL + "=" + McpConfiguredServerTest.TRANSFER_URL,
    McpTestSettings.ATTACHMENTS_MCP_CHUNKS + "=false"})
@ResourceLock(SharedResources.SERVER_START)
public @interface McpConfiguredServerTest {

    String TRANSFER_URL = "https://ledger.example.org";
}
