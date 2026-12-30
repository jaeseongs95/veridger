// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * A test class of the OAuth HTTP contract: the server of {@link McpOAuthServerTest} with no allowed origin, a clock
 * that stands still and the keys, rows and tokens that release 18.3.0 left ({@link OAuthContractInfrastructure}). The
 * classes share one server and change its settings and its clock, so they run one after another.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@McpOAuthServerTest
@Import(OAuthContractInfrastructure.class)
@TestPropertySource(properties = "ledger.mcp.allowed-origins=")
@ResourceLock(OAuthContractInfrastructure.SERVER)
public @interface McpOAuthContractTest {
}
