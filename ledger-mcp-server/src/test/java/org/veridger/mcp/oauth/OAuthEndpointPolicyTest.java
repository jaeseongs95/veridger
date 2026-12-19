// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.util.unit.DataSize;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.support.TestMcpProperties;

/**
 * The OAuth endpoint addresses and limits the server derives from its settings: nothing when OAuth is off, the
 * registration endpoint and its limit only when dynamic registration is on, and the resource and authorization
 * addresses completed from bare origins.
 */
class OAuthEndpointPolicyTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

    /** The token lifetimes of the settings: the database holds no override. */
    private static OAuthTokenPolicyService configuredLifetimes() {
        OAuthTokenPolicyService service = mock(OAuthTokenPolicyService.class);
        when(service.resolveEffective(any(), any())).thenAnswer(call -> new EffectiveTokenPolicy(
                call.getArgument(0), call.getArgument(1), false, null, null));
        return service;
    }

    /**
     * The runtime settings of the database in the given operational state that narrow nothing else of the ceiling of
     * the configuration (an OAuth that the configuration turns off is off, as the application service reads it).
     */
    private static OAuthSettingService runtimeState(OAuthOperationalState state) {
        OAuthSettingService service = mock(OAuthSettingService.class);
        when(service.resolveEffective(any())).thenAnswer(call -> {
            YamlCeiling ceiling = call.getArgument(0);
            return new EffectiveSetting(ceiling.enabled() ? state : OAuthOperationalState.OFF,
                    ceiling.enabled() && ceiling.dcrEnabled(), ceiling.dcrMaxClients(), ceiling.pruneRetention(),
                    List.of(), null, null);
        });
        return service;
    }

    private static OAuthEndpointPolicy policy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamable) {
        return new OAuthEndpointPolicy(properties, streamable, configuredLifetimes(), CLOCK,
                runtimeState(OAuthOperationalState.ON));
    }

    private static LedgerMcpProperties properties(LedgerMcpProperties.OAuth oauth) {
        return new LedgerMcpProperties("secret-bearer-token-0123456789", List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30),
                oauth);
    }

    private static LedgerMcpProperties.OAuth on(String publicUrl, String authorizationUrl, boolean dcr, int limit) {
        LedgerMcpProperties.OAuth d = TestMcpProperties.oauthOff();
        return new LedgerMcpProperties.OAuth(true, publicUrl, authorizationUrl, Path.of("keys"), dcr, limit,
                d.accessTokenTtl(), d.refreshTokenTtl(), d.pruneInterval(), d.pruneRetention());
    }

    /**
     * A provider holding the given streamable settings, or an empty provider for {@code null}. A real bean factory backs
     * it, so no unchecked generic mock is needed.
     */
    private static ObjectProvider<McpServerStreamableHttpProperties> provider(
            McpServerStreamableHttpProperties streamable) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        if (streamable != null) {
            factory.addBean("streamable", streamable);
        }
        return factory.getBeanProvider(McpServerStreamableHttpProperties.class);
    }

    /**
     * Streamable settings whose endpoint reads as the given value. The settings class refuses a blank endpoint in its
     * setter, so a stub stands in for the blank and missing values the policy still has to handle.
     */
    private static ObjectProvider<McpServerStreamableHttpProperties> endpoint(String mcpEndpoint) {
        if (mcpEndpoint == null) {
            return provider(null);
        }
        McpServerStreamableHttpProperties streamable = mock(McpServerStreamableHttpProperties.class);
        when(streamable.getMcpEndpoint()).thenReturn(mcpEndpoint);
        return provider(streamable);
    }

    @Test
    @DisplayName("OAS-23: with OAuth off there are no endpoints, no registration and a limit of 0; with OAuth on the registration endpoint and the dcr-max-clients limit exist only when dynamic registration is on")
    void registrationFollowsTheSettings() {
        OAuthEndpointPolicy off = policy(properties(TestMcpProperties.oauthOff()),
                endpoint(null));
        assertThat(off.enabled()).isFalse();
        assertThat(off.dcrEnabled()).isFalse();
        assertThat(off.dcrMaxClients()).isZero();
        assertThat(off.registrationEndpoint()).isNull();
        assertThat(off.tokenPolicy()).isNull();
        assertThat(off.issuer()).isEmpty();

        OAuthEndpointPolicy noDcr = policy(
                properties(on("https://ledger.example/mcp", "https://ledger.example/oauth/authorize", false, 7)),
                endpoint(null));
        assertThat(noDcr.enabled()).isTrue();
        assertThat(noDcr.dcrEnabled()).isFalse();
        assertThat(noDcr.registrationEndpoint()).isNull();

        OAuthEndpointPolicy dcr = policy(
                properties(on("https://ledger.example/mcp", "https://ledger.example/oauth/authorize", true, 7)),
                endpoint(null));
        assertThat(dcr.dcrEnabled()).isTrue();
        assertThat(dcr.dcrMaxClients()).isEqualTo(7);
        assertThat(dcr.issuer()).isEqualTo("https://ledger.example");
        assertThat(dcr.resourceUri()).isEqualTo("https://ledger.example/mcp");
        assertThat(dcr.authorizationEndpoint()).isEqualTo("https://ledger.example/oauth/authorize");
        assertThat(dcr.registrationEndpoint()).isEqualTo("https://ledger.example/oauth/register");
        assertThat(dcr.tokenEndpoint()).isEqualTo("https://ledger.example/oauth/token");
        assertThat(dcr.revocationEndpoint()).isEqualTo("https://ledger.example/oauth/revoke");
        assertThat(dcr.jwksUri()).isEqualTo("https://ledger.example/.well-known/jwks.json");
        assertThat(dcr.protectedResourceMetadataUrl())
                .isEqualTo("https://ledger.example/.well-known/oauth-protected-resource");
        assertThat(dcr.tokenPolicy().issuer()).isEqualTo("https://ledger.example");
    }

    @Test
    @DisplayName("OAS-24: a bare public origin gets the MCP endpoint path (default /mcp, or the configured one with a leading slash added), a bare authorization origin gets /oauth/authorize, and an unusable URL is refused")
    void bareOriginsAreCompleted() {
        for (String mcpEndpoint : new String[] {null, "", "  "}) {
            OAuthEndpointPolicy policy = policy(
                    properties(on("https://ledger.example", "https://auth.example", false, 7)), endpoint(mcpEndpoint));
            assertThat(policy.resourceUri()).as("endpoint [%s]", mcpEndpoint).isEqualTo("https://ledger.example/mcp");
            assertThat(policy.authorizationEndpoint()).isEqualTo("https://auth.example/oauth/authorize");
        }
        ObjectProvider<McpServerStreamableHttpProperties> unset = provider(
                mock(McpServerStreamableHttpProperties.class));
        assertThat(policy(properties(on("https://ledger.example", "https://auth.example", false, 7)),
                unset).resourceUri()).isEqualTo("https://ledger.example/mcp");
        assertThat(policy(properties(on("https://ledger.example/", "https://auth.example/", false, 7)),
                endpoint("custom")).resourceUri()).isEqualTo("https://ledger.example/custom");
        assertThat(policy(properties(on("https://ledger.example", "https://auth.example", false, 7)),
                endpoint("/stream")).resourceUri()).isEqualTo("https://ledger.example/stream");

        assertThatThrownBy(() -> policy(
                properties(on("ftp://ledger.example", "https://auth.example", false, 7)), endpoint(null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("public-url");
        assertThatThrownBy(() -> policy(
                properties(on("https://ledger.example", "not a url", false, 7)), endpoint(null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("authorization-url");
    }

    @Test
    @DisplayName("OAS-26: with OAuth on in the configuration but OFF in the runtime settings, the state is OFF and no registration endpoint is advertised, even with dynamic registration on")
    void runtimeOffClosesTheEndpoints() {
        OAuthEndpointPolicy off = new OAuthEndpointPolicy(
                properties(on("https://ledger.example/mcp", "https://ledger.example/oauth/authorize", true, 7)),
                endpoint(null), configuredLifetimes(), CLOCK, runtimeState(OAuthOperationalState.OFF));

        assertThat(off.enabled()).isTrue();
        assertThat(off.effectiveState()).isEqualTo(OAuthOperationalState.OFF);
        assertThat(off.registrationEndpoint()).isNull();
    }

    @Test
    @DisplayName("OAS-27: the policy refuses a missing collaborator instead of running without it")
    void refusesAMissingCollaborator() {
        LedgerMcpProperties properties = properties(
                on("https://ledger.example/mcp", "https://ledger.example/oauth/authorize", true, 7));
        ObjectProvider<McpServerStreamableHttpProperties> streamable = endpoint(null);
        OAuthTokenPolicyService lifetimes = configuredLifetimes();
        OAuthSettingService settings = runtimeState(OAuthOperationalState.ON);

        assertThatThrownBy(() -> new OAuthEndpointPolicy(null, streamable, lifetimes, CLOCK, settings))
                .isInstanceOf(NullPointerException.class).hasMessage("properties");
        assertThatThrownBy(() -> new OAuthEndpointPolicy(properties, null, lifetimes, CLOCK, settings))
                .isInstanceOf(NullPointerException.class).hasMessage("streamableProperties");
        assertThatThrownBy(() -> new OAuthEndpointPolicy(properties, streamable, null, CLOCK, settings))
                .isInstanceOf(NullPointerException.class).hasMessage("tokenPolicyService");
        assertThatThrownBy(() -> new OAuthEndpointPolicy(properties, streamable, lifetimes, null, settings))
                .isInstanceOf(NullPointerException.class).hasMessage("clock");
        assertThatThrownBy(() -> new OAuthEndpointPolicy(properties, streamable, lifetimes, CLOCK, null))
                .isInstanceOf(NullPointerException.class).hasMessage("settingService");
    }

    @Test
    @DisplayName("OAS-25: every protocol error of the application maps to the OAuth error code of the same wire value")
    void everyProtocolErrorHasItsCode() {
        for (OAuthProtocolError error : OAuthProtocolError.values()) {
            assertThat(OAuthErrorCode.fromProtocolError(error).wireValue()).as(error.name())
                    .isEqualTo(error.wireCode());
        }
        assertThat(OAuthErrorCode.fromProtocolError(OAuthProtocolError.TEMPORARILY_UNAVAILABLE))
                .isEqualTo(OAuthErrorCode.TEMPORARILY_UNAVAILABLE);
    }
}
