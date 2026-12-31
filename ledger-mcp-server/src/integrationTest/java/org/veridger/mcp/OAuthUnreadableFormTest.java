// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpOAuthContractTest;
import org.veridger.mcp.support.OAuthWire;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("INT")
@McpOAuthContractTest
class OAuthUnreadableFormTest {

    @LocalServerPort
    private int port;
    private final JsonMapper json;

    OAuthUnreadableFormTest(JsonMapper json) {
        this.json = json;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10741")
    @Test
    @DisplayName("A form that the container cannot read is answered by the error advice of the server")
    void anUnreadableFormIsAnsweredByTheErrorAdvice() {
        OAuthWire wire = new OAuthWire(port, json);

        for (String path : new String[] {"/oauth/token", "/oauth/revoke"}) {
            OAuthWire.Answer answer = wire.send("POST", path, OAuthWire.FORM, "a=%zz");

            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.body()).contains("INTERNAL_ERROR");
        }
    }
}
