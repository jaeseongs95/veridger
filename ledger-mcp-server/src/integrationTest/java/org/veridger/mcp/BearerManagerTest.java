// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.ApplicationContext;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.SharedResources;

/** The manager of the bearer tokens belongs to the chain of the MCP endpoint alone. */
@VeridgerKind("INT")
@McpServerTest
@ResourceLock(SharedResources.SERVER_START)
class BearerManagerTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWQ06")
    @Test
    @DisplayName("the server has no global authentication manager, so the manager of the bearer tokens is the parent of no other chain")
    void theBearerManagerIsNoParentOfOtherChains(ApplicationContext context) {
        assertThat(context.getBeanNamesForType(AuthenticationManager.class)).isEmpty();
        assertThat(context.getBean(AuthenticationConfiguration.class).getAuthenticationManager()).isNull();
    }
}
