// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.security.authentication.AuthenticationManager;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;

/** The manager of the bearer tokens is no bean, which Spring Security would make the global manager of every chain. */
@VeridgerKind("INT")
@AdminTest
class BearerManagerTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWQ07")
    @Test
    @DisplayName("no bean is an authentication manager: the manager of the bearer tokens stays in the chain that reads them")
    void theBearerManagerIsNoBean(ApplicationContext context) {
        assertThat(context.getBeanNamesForType(AuthenticationManager.class)).isEmpty();
    }
}
