// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.EOFException;
import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import tools.jackson.databind.json.JsonMapper;

/**
 * The registration endpoint passes the configured limit to the service, and answers a registration that lost the last
 * free place to a concurrent one exactly like one refused over the limit; any other conflict is not hidden.
 */
@VeridgerKind("UNIT")
class OAuthRegistrationEndpointTest {

    private static final String BODY =
            "{\"client_name\":\"Race\",\"redirect_uris\":[\"http://127.0.0.1:51234/oauth/callback\"]}";

    private final JsonMapper json = JsonMapper.builder().build();

    private static OAuthEndpointPolicy policy(boolean dcrEnabled) {
        OAuthEndpointPolicy policy = OAuthEndpoints.policy();
        when(policy.dcrEnabled()).thenReturn(dcrEnabled);
        when(policy.dcrMaxClients()).thenReturn(7);
        return policy;
    }

    private static MockHttpServletResponse register(OAuthEndpointPolicy policy, OAuthAdminService admin,
            @Nullable String body) throws Exception {
        try (OAuthEndpoints endpoints = OAuthEndpoints.registering(policy, admin, true)) {
            return endpoints.register(body);
        }
    }

    private static void refused(MockHttpServletResponse answer, int status, OAuthErrorCode code) throws Exception {
        assertThat(answer.getStatus()).isEqualTo(status);
        assertThat(answer.getContentAsString()).isEqualTo("{\"error\":\"" + code.wireValue() + "\"}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6741")
    @Test
    @DisplayName("OAS-19: a registration that lost the last free place (CONCURRENT_MODIFICATION) is answered "
            + "temporarily_unavailable, and another conflict is passed on")
    void lostRaceIsTheLimitAnswer() throws Exception {
        OAuthAdminService lostRace = mock(OAuthAdminService.class);
        when(lostRace.registerDynamicClient(any(), eq(7))).thenThrow(
                new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("oauth_client", "DCR")));
        refused(register(policy(true), lostRace, BODY), 503, OAuthErrorCode.TEMPORARILY_UNAVAILABLE);

        OAuthAdminService otherConflict = mock(OAuthAdminService.class);
        ConflictException duplicate = new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("oauth_client"));
        when(otherConflict.registerDynamicClient(any(), eq(7))).thenThrow(duplicate);
        MockHttpServletResponse passedOn = register(policy(true), otherConflict, BODY);
        // the error advice answers it as the ledger conflict that it is, not as a refusal of the protocol
        assertThat(passedOn.getStatus()).isEqualTo(409);
        assertThat(passedOn.getContentAsString()).contains(ConflictCode.DUPLICATE_KEY.name());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6742")
    @Test
    @DisplayName("OAS-28: with dynamic registration off the endpoint is 404 without calling the service, an "
            + "empty body is invalid_client_metadata, and a confidential client gets its secret with "
            + "client_secret_expires_at 0 while a public one gets neither")
    void offEmptyAndSecretShapes() throws Exception {
        OAuthAdminService unused = mock(OAuthAdminService.class);
        assertThat(register(policy(false), unused, BODY).getStatus()).isEqualTo(404);
        refused(register(policy(true), unused, null), 400, OAuthErrorCode.INVALID_CLIENT_METADATA);
        verifyNoInteractions(unused);

        OAuthAdminService confidential = mock(OAuthAdminService.class);
        when(confidential.registerDynamicClient(any(), eq(7))).thenReturn(new DcrOutcome.Registered(
                new RegisteredClient(client(OAuthClientAuthMethod.CLIENT_SECRET_BASIC), "the-secret")));
        MockHttpServletResponse withSecret = register(policy(true), confidential, BODY);
        assertThat(withSecret.getStatus()).isEqualTo(201);
        RegistrationResponseBody withSecretBody =
                json.readValue(withSecret.getContentAsString(), RegistrationResponseBody.class);
        assertThat(withSecretBody.clientSecret()).isEqualTo("the-secret");
        assertThat(withSecretBody.clientSecretExpiresAt()).isZero();
        assertThat(withSecretBody.clientIdIssuedAt()).isEqualTo(1_700_000_000L);

        OAuthAdminService open = mock(OAuthAdminService.class);
        when(open.registerDynamicClient(any(), eq(7))).thenReturn(new DcrOutcome.Registered(
                new RegisteredClient(client(OAuthClientAuthMethod.NONE), null)));
        RegistrationResponseBody publicClient = json.readValue(
                register(policy(true), open, BODY).getContentAsString(), RegistrationResponseBody.class);
        assertThat(publicClient.clientSecret()).isNull();
        assertThat(publicClient.clientSecretExpiresAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6743")
    @Test
    @DisplayName("The registration endpoint returns 404 when OFF or when registration is turned off at run time "
            + "and 503 temporarily_unavailable when PAUSED, whatever the body is")
    void operationalStateEnforcement() throws Exception {
        OAuthAdminService unused = mock(OAuthAdminService.class);
        OAuthEndpointPolicy offPolicy = policy(true);
        when(offPolicy.effectiveState()).thenReturn(OAuthOperationalState.OFF);
        OAuthEndpointPolicy pausedPolicy = policy(true);
        when(pausedPolicy.effectiveState()).thenReturn(OAuthOperationalState.PAUSED);

        for (String body : Arrays.asList(BODY, "{", "[]", null)) {
            for (OAuthEndpointPolicy gone : List.of(offPolicy, policy(false))) {
                MockHttpServletResponse answer = register(gone, unused, body);
                assertThat(answer.getStatus()).as(body).isEqualTo(404);
                assertThat(answer.getContentAsString()).as(body).isEmpty();
            }
            refused(register(pausedPolicy, unused, body), 503, OAuthErrorCode.TEMPORARILY_UNAVAILABLE);
        }
        verifyNoInteractions(unused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWG01")
    @Test
    @DisplayName("A body that cannot be read is a failure of the server and no refusal of the protocol, and a "
            + "client that went away is not reported as one")
    void aBodyThatCannotBeRead() throws Exception {
        OAuthAdminService unused = mock(OAuthAdminService.class);
        try (OAuthEndpoints endpoints = OAuthEndpoints.registering(policy(true), unused, true)) {
            assertThatThrownBy(() -> endpoints.registerLosing(new IOException("the disk of the body failed")))
                    .hasRootCauseInstanceOf(IOException.class);

            MockHttpServletResponse gone = endpoints.registerLosing(new EOFException());
            assertThat(gone.getStatus()).isEqualTo(500);
            assertThat(gone.getContentAsString()).isEmpty();
        }
        verifyNoInteractions(unused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7899")
    @Test
    @DisplayName("OAS-12: the server has a registration endpoint only when dynamic registration is turned on "
            + "in its settings, so without the setting POST /oauth/register is no path at all, whatever its "
            + "body")
    void theEndpointExistsOnlyWhenItIsTurnedOn() throws Exception {
        OAuthAdminService unused = mock(OAuthAdminService.class);
        try (OAuthEndpoints server = OAuthEndpoints.registering(policy(true), unused, false)) {
            for (String body : Arrays.asList(BODY, "{", null)) {
                assertThat(server.register(body).getStatus()).as(body).isEqualTo(404);
            }
        }
        verifyNoInteractions(unused);

        OAuthAdminService asked = mock(OAuthAdminService.class);
        when(asked.registerDynamicClient(any(), eq(7))).thenReturn(new DcrOutcome.Registered(
                new RegisteredClient(client(OAuthClientAuthMethod.NONE), null)));
        assertThat(register(policy(true), asked, BODY).getStatus()).isEqualTo(201);
    }

    private static OAuthClient client(OAuthClientAuthMethod method) {
        return new OAuthClient("oc_test", null, "Race", List.of("http://127.0.0.1:51234/oauth/callback"),
                OAuthRegistrationKind.DCR, method, Instant.ofEpochSecond(1_700_000_000L), "dcr:anonymous", null, null);
    }
}
