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
 * A test class of the server with OAuth and dynamic client registration on, requests of 4 KB at the most and no keep-alive pings.
 * Everything else is as in {@link McpServerTest}. The classes with this annotation share one server, one after another, so a
 * class may change its OAuth settings as long as it puts them back.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@McpServerTest
@TestPropertySource(properties = {"ledger.mcp.oauth.enabled=true", "ledger.mcp.oauth.dcr-enabled=true",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize",
    "ledger.mcp.oauth.key-directory=${" + AttachmentTestInitializer.OAUTH_KEY_DIRECTORY + "}",
    "ledger.mcp.max-request-size=4KB", "ledger.mcp.keep-alive-interval=0s"})
@ResourceLock(SharedResources.SERVER_START)
public @interface McpOAuthServerTest {
}
