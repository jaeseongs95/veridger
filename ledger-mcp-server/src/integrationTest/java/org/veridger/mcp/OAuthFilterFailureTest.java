// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.mcp.support.McpOAuthContractTest;
import org.veridger.mcp.support.OAuthWire;
import tools.jackson.databind.json.JsonMapper;

/** A failure behind a filter of the OAuth endpoints is answered with the document of the error advice of the server. */
@VeridgerKind("INT")
@McpOAuthContractTest
class OAuthFilterFailureTest {

    @LocalServerPort
    private int port;
    @MockitoSpyBean
    private OAuthTokenService tokens;
    @MockitoSpyBean
    private OAuthKeyBootstrapService keys;
    private final JsonMapper json;

    OAuthFilterFailureTest(JsonMapper json) {
        this.json = json;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWU01")
    @Test
    @DisplayName("An unexpected failure behind the token and revocation filters is the internal error problem")
    void anUnexpectedFailureIsTheInternalErrorProblem() {
        doThrow(new NullPointerException("a defect")).when(tokens).authenticate(any());
        OAuthWire wire = new OAuthWire(port, json);

        for (String path : new String[] {"/oauth/token", "/oauth/revoke"}) {
            OAuthWire.Answer answer = wire.send("POST", path, OAuthWire.FORM,
                    "grant_type=refresh_token&refresh_token=t&token=t&client_id=c");

            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.headers()).containsEntry("content-type", "application/problem+json");
            assertThat(answer.body()).contains("\"code\":\"INTERNAL_ERROR\"", "\"traceId\":",
                    "\"instance\":\"" + path + "\"").doesNotContain("a defect");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWU02")
    @Test
    @DisplayName("A stored public key that cannot be read makes the key set answer the integrity violation")
    void aBrokenPublicKeyIsAnIntegrityViolation() {
        doReturn(List.of(new OAuthSigningKey("broken", "not-a-key", OAuthKeyState.ACTIVE, Instant.EPOCH, null)))
                .when(keys).listVerifyingKeys(any(Duration.class));

        OAuthWire.Answer answer = new OAuthWire(port, json).send("GET", "/.well-known/jwks.json", null, null);

        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.body()).isEqualTo("{\"code\":\"INTEGRITY_VIOLATION\"}");
    }
}
