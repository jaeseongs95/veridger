// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.ResponseEntity;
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
import org.veridger.mcp.oauth.OAuthRegistrationController.RegistrationRequestBody;
import org.veridger.mcp.oauth.OAuthRegistrationController.RegistrationResponseBody;

/**
 * The registration endpoint passes the configured limit to the service, and answers a registration that lost the last
 * free place to a concurrent one exactly like one refused over the limit; any other conflict is not hidden.
 */
@VeridgerKind("UNIT")
class OAuthRegistrationControllerTest {

    private static final RegistrationRequestBody BODY = new RegistrationRequestBody("Race",
            List.of("http://127.0.0.1:51234/oauth/callback"), null, null, null);

    private static OAuthRegistrationController controller(OAuthAdminService admin) {
        return controller(admin, true);
    }

    private static OAuthRegistrationController controller(OAuthAdminService admin, boolean dcrEnabled) {
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        when(policy.dcrEnabled()).thenReturn(dcrEnabled);
        when(policy.dcrMaxClients()).thenReturn(7);
        return new OAuthRegistrationController(policy, admin);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6741")
    @Test
    @DisplayName("OAS-19: a registration that lost the last free place (CONCURRENT_MODIFICATION) is answered temporarily_unavailable, and another conflict is passed on")
    void lostRaceIsTheLimitAnswer() {
        OAuthAdminService lostRace = mock(OAuthAdminService.class);
        when(lostRace.registerDynamicClient(any(), eq(7))).thenThrow(
                new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("oauth_client", "DCR")));
        assertThatThrownBy(() -> controller(lostRace).register(BODY))
                .isInstanceOfSatisfying(OAuthProtocolException.class,
                        refused -> assertThat(refused.code()).isEqualTo(OAuthErrorCode.TEMPORARILY_UNAVAILABLE));

        OAuthAdminService otherConflict = mock(OAuthAdminService.class);
        ConflictException duplicate = new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("oauth_client"));
        when(otherConflict.registerDynamicClient(any(), eq(7))).thenThrow(duplicate);
        assertThatThrownBy(() -> controller(otherConflict).register(BODY)).isSameAs(duplicate);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6742")
    @Test
    @DisplayName("OAS-28: with dynamic registration off the endpoint is 404 without calling the service, an empty body is invalid_client_metadata, and a confidential client gets its secret with client_secret_expires_at 0 while a public one gets neither")
    void offEmptyAndSecretShapes() {
        OAuthAdminService unused = mock(OAuthAdminService.class);
        assertThat(controller(unused, false).register(BODY).getStatusCode().value()).isEqualTo(404);
        assertThatThrownBy(() -> controller(unused, true).register(null))
                .isInstanceOfSatisfying(OAuthProtocolException.class,
                        refused -> assertThat(refused.code()).isEqualTo(OAuthErrorCode.INVALID_CLIENT_METADATA));
        verifyNoInteractions(unused);

        OAuthAdminService confidential = mock(OAuthAdminService.class);
        when(confidential.registerDynamicClient(any(), eq(7))).thenReturn(new DcrOutcome.Registered(
                new RegisteredClient(client(OAuthClientAuthMethod.CLIENT_SECRET_BASIC), "the-secret")));
        ResponseEntity<RegistrationResponseBody> withSecret = controller(confidential).register(BODY);
        assertThat(withSecret.getStatusCode().value()).isEqualTo(201);
        RegistrationResponseBody withSecretBody = Objects.requireNonNull(withSecret.getBody());
        assertThat(withSecretBody.clientSecret()).isEqualTo("the-secret");
        assertThat(withSecretBody.clientSecretExpiresAt()).isZero();
        assertThat(withSecretBody.clientIdIssuedAt()).isEqualTo(1_700_000_000L);

        OAuthAdminService open = mock(OAuthAdminService.class);
        when(open.registerDynamicClient(any(), eq(7))).thenReturn(new DcrOutcome.Registered(
                new RegisteredClient(client(OAuthClientAuthMethod.NONE), null)));
        RegistrationResponseBody publicClient = Objects.requireNonNull(controller(open).register(BODY).getBody());
        assertThat(publicClient.clientSecret()).isNull();
        assertThat(publicClient.clientSecretExpiresAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6743")
    @Test
    @DisplayName("OAuthRegistrationController returns 404 when OFF and 503 temporarily_unavailable when PAUSED")
    void operationalStateEnforcement() {
        OAuthAdminService unused = mock(OAuthAdminService.class);
        OAuthEndpointPolicy offPolicy = mock(OAuthEndpointPolicy.class);
        when(offPolicy.effectiveState()).thenReturn(OAuthOperationalState.OFF);
        when(offPolicy.dcrEnabled()).thenReturn(true);
        assertThat(new OAuthRegistrationController(offPolicy, unused).register(BODY).getStatusCode().value())
                .isEqualTo(404);

        OAuthEndpointPolicy pausedPolicy = mock(OAuthEndpointPolicy.class);
        when(pausedPolicy.effectiveState()).thenReturn(OAuthOperationalState.PAUSED);
        when(pausedPolicy.dcrEnabled()).thenReturn(true);
        assertThatThrownBy(() -> new OAuthRegistrationController(pausedPolicy, unused).register(BODY))
                .isInstanceOfSatisfying(OAuthProtocolException.class,
                        refused -> assertThat(refused.code()).isEqualTo(OAuthErrorCode.TEMPORARILY_UNAVAILABLE));
        verifyNoInteractions(unused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7899")
    @Test
    @DisplayName("OAS-12: the server has a registration endpoint only when dynamic registration is turned on in its settings, so without the setting POST /oauth/register is no path at all, whatever its body")
    void theEndpointExistsOnlyWhenItIsTurnedOn() {
        ApplicationContextRunner server = new ApplicationContextRunner()
                .withBean(OAuthEndpointPolicy.class, () -> mock(OAuthEndpointPolicy.class))
                .withBean(OAuthAdminService.class, () -> mock(OAuthAdminService.class))
                .withUserConfiguration(OAuthRegistrationController.class)
                .withPropertyValues("ledger.mcp.oauth.enabled=true");

        server.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(OAuthRegistrationController.class));
        server.withPropertyValues("ledger.mcp.oauth.dcr-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(OAuthRegistrationController.class));
    }

    private static OAuthClient client(OAuthClientAuthMethod method) {
        return new OAuthClient("oc_test", null, "Race", List.of("http://127.0.0.1:51234/oauth/callback"),
                OAuthRegistrationKind.DCR, method, Instant.ofEpochSecond(1_700_000_000L), "dcr:anonymous", null, null);
    }
}
