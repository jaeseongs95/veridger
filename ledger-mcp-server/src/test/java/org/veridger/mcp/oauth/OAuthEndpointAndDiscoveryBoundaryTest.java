// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.mcp.config.LedgerMcpProperties;

/**
 * Boundary tests for {@link OAuthEndpointPolicy} and {@link OAuthDiscoveryController}: disabled OAuth defaults,
 * runtime OFF/PAUSED/ON narrowing, DCR redirect-host resolution, 5-second setting cache with invalidation,
 * uncached clock-null mode, and discovery 404 gating when OAuth is OFF.
 */
class OAuthEndpointAndDiscoveryBoundaryTest {

    private static final Instant START = Instant.parse("2026-12-10T12:00:00Z");

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    private static <T> ObjectProvider<T> providerOf(T value) {
        ObjectProvider<T> provider = mock();
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private static LedgerMcpProperties props(boolean enabled, boolean dcrEnabled) {
        LedgerMcpProperties.OAuth oauth = enabled
                ? new LedgerMcpProperties.OAuth(true, "https://mcp.example", "https://admin.example", null,
                        dcrEnabled, 50, Duration.ofMinutes(15), Duration.ofDays(30), Duration.ofMinutes(15),
                        Duration.ofDays(7))
                : LedgerMcpProperties.OAuth.disabled();
        return new LedgerMcpProperties("test-token-1234567890", List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofMinutes(30), 1000L,
                Duration.ofSeconds(30), oauth);
    }

    @Test
    @DisplayName("OAuthEndpointPolicy enforces disabled defaults, setting caching, cache invalidation, and registrationEndpoint OFF gating")
    void endpointPolicyDisabledCachingAndRuntimeStateBoundaries() {
        // 1. Disabled OAuth returns OFF / empty / defaults
        OAuthEndpointPolicy disabled = new OAuthEndpointPolicy(props(false, false), providerOf(null));
        assertThat(disabled.effectiveState()).isEqualTo(OAuthOperationalState.OFF);
        assertThat(disabled.dcrEnabled()).isFalse();
        assertThat(disabled.dcrMaxClients()).isZero();
        assertThat(disabled.effectivePruneRetention()).isEqualTo(Duration.ofDays(7));
        assertThat(disabled.effectiveDcrRedirectHosts()).isEmpty();
        assertThat(disabled.registrationEndpoint()).isNull();
        assertThat(disabled.tokenPolicy()).isNull();

        // 2. Enabled OAuth with settingService & mutable clock: caching, expiry, invalidation, OFF hides registrationEndpoint
        OAuthSettingService settingService = mock(OAuthSettingService.class);
        MutableClock clock = new MutableClock(START);
        EffectiveSetting onDcr = new EffectiveSetting(OAuthOperationalState.ON, true, 40, Duration.ofDays(2),
                List.of("app.example"), null, null);
        EffectiveSetting offDcr = new EffectiveSetting(OAuthOperationalState.OFF, true, 40, Duration.ofDays(2),
                List.of(), null, null);
        when(settingService.resolveEffective(any())).thenReturn(onDcr, offDcr);

        OAuthEndpointPolicy cached = new OAuthEndpointPolicy(props(true, true),
                providerOf(new McpServerStreamableHttpProperties()),
                providerOf((OAuthTokenPolicyService) null),
                providerOf((Clock) clock),
                providerOf(settingService));

        assertThat(cached.effectiveState()).isEqualTo(OAuthOperationalState.ON);
        assertThat(cached.effectiveDcrRedirectHosts()).containsExactly("app.example");
        assertThat(cached.effectivePruneRetention()).isEqualTo(Duration.ofDays(2));
        assertThat(cached.registrationEndpoint()).isEqualTo("https://mcp.example/oauth/register");
        // Cache hit within 5s TTL -> only 1 resolveEffective call so far
        verify(settingService, times(1)).resolveEffective(any());

        // Advance past 5s TTL -> refreshes and observes OFF -> registrationEndpoint becomes null
        clock.advance(Duration.ofSeconds(6));
        assertThat(cached.effectiveState()).isEqualTo(OAuthOperationalState.OFF);
        assertThat(cached.registrationEndpoint()).isNull();
        verify(settingService, times(2)).resolveEffective(any());

        // 3. Enabled OAuth with clock=null resolves uncached on every call
        OAuthSettingService uncachedSvc = mock(OAuthSettingService.class);
        when(uncachedSvc.resolveEffective(any())).thenReturn(onDcr);
        OAuthEndpointPolicy uncached = new OAuthEndpointPolicy(props(true, true), providerOf(null),
                providerOf((OAuthTokenPolicyService) null), providerOf((Clock) null), providerOf(uncachedSvc));
        assertThat(uncached.effectiveDcrRedirectHosts()).containsExactly("app.example");
        assertThat(uncached.effectiveState()).isEqualTo(OAuthOperationalState.ON);
        verify(uncachedSvc, times(2)).resolveEffective(any());
    }

    @Test
    @DisplayName("OAuthDiscoveryController returns 404 Not Found for protected-resource, authorization-server, and JWKS when runtime state is OFF")
    void discoveryControllerReturns404WhenOff() {
        OAuthEndpointPolicy disabled = new OAuthEndpointPolicy(props(false, false), providerOf(null));
        OAuthKeyBootstrapService bootstrap = mock(OAuthKeyBootstrapService.class);
        OAuthKeyStore keyStore = mock(OAuthKeyStore.class);
        OAuthDiscoveryController controller = new OAuthDiscoveryController(disabled, bootstrap, keyStore);

        assertThat(controller.protectedResourceMetadata().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.authorizationServerMetadata().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.jwks().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
