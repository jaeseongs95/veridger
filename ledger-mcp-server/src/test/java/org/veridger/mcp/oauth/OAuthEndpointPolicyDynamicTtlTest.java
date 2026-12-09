// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.util.unit.DataSize;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;

class OAuthEndpointPolicyDynamicTtlTest {

    private static <T> ObjectProvider<T> providerOf(T value) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) throws BeansException {
                return value;
            }

            @Override
            public T getIfAvailable() throws BeansException {
                return value;
            }

            @Override
            public T getIfUnique() throws BeansException {
                return value;
            }

            @Override
            public T getObject() throws BeansException {
                return value;
            }
        };
    }

    @Test
    @DisplayName("OAuthEndpointPolicy.tokenPolicy() reflects live database overrides immediately without restart")
    void tokenPolicyReflectsLiveDatabaseOverrideWithoutRestart() {
        LedgerMcpProperties properties = new LedgerMcpProperties(
                "0123456789abcdef",
                List.of("127.0.0.1"),
                List.of(),
                DataSize.ofMegabytes(1),
                Duration.ofSeconds(5),
                Duration.ofMinutes(30),
                1000L,
                Duration.ofSeconds(30),
                new LedgerMcpProperties.OAuth(
                        true,
                        "https://mcp.example.com/mcp",
                        "https://admin.example.com",
                        Path.of("keys"),
                        false,
                        100,
                        Duration.ofMinutes(15),
                        Duration.ofDays(30),
                        Duration.ofMinutes(15),
                        Duration.ofDays(7)));

        OAuthTokenPolicyService policyService = mock(OAuthTokenPolicyService.class);
        ObjectProvider<OAuthTokenPolicyService> provider = providerOf(policyService);
        ObjectProvider<McpServerStreamableHttpProperties> streamable = providerOf(null);

        OAuthEndpointPolicy endpointPolicy = new OAuthEndpointPolicy(properties, streamable, provider);

        // 1. Unset in DB -> uses local.yaml defaults (15m / 30d).
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofMinutes(15), Duration.ofDays(30), false, null, null));
        TokenPolicy initial = endpointPolicy.tokenPolicy();
        assertThat(initial.accessTokenTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(initial.refreshTokenTtl()).isEqualTo(Duration.ofDays(30));

        // 2. Owner saves 2h / 60d in admin web -> immediately visible on same OAuthEndpointPolicy instance.
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofHours(2), Duration.ofDays(60), true,
                        "passkey:owner", Instant.parse("2026-12-09T12:00:00Z")));
        TokenPolicy updated = endpointPolicy.tokenPolicy();
        assertThat(updated.accessTokenTtl()).isEqualTo(Duration.ofHours(2));
        assertThat(updated.refreshTokenTtl()).isEqualTo(Duration.ofDays(60));
    }
}
