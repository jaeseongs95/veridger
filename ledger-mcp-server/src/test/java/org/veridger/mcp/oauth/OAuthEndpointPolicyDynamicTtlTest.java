// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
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

    private static Clock mutableClock(AtomicReference<Instant> now) {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
    }

    @Test
    @DisplayName("OAuthEndpointPolicy.tokenPolicy() caches reads within TTL, refreshes without restart, and preserves retired-key retention window")
    void tokenPolicyCachesRefreshesAndPreservesRetentionWindow() {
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

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T12:00:00Z"));
        OAuthTokenPolicyService policyService = mock(OAuthTokenPolicyService.class);
        OAuthEndpointPolicy endpointPolicy = new OAuthEndpointPolicy(
                properties, providerOf(null), providerOf(policyService), providerOf(mutableClock(now)));

        // 1. Unset in DB -> uses local.yaml defaults (15m / 30d); repeated calls within 5s hit DB once.
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofMinutes(15), Duration.ofDays(30), false, null, null));
        TokenPolicy initial = endpointPolicy.tokenPolicy();
        TokenPolicy cached = endpointPolicy.tokenPolicy();
        assertThat(initial.accessTokenTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(initial.refreshTokenTtl()).isEqualTo(Duration.ofDays(30));
        assertThat(cached).isSameAs(initial);
        verify(policyService, times(1)).resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));

        // 2. Owner shortens TTL to 1m / 5m -> after cache TTL expires, new tokens use 1m/5m while retiredKeyLifetime
        //    and existingTokenRetentionWindow remain >= MAX_ACCESS_TTL (24h) so existing connections are never cut short.
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofMinutes(1), Duration.ofMinutes(5), true,
                        "passkey:owner", Instant.parse("2026-12-09T12:00:06Z")));
        now.set(Instant.parse("2026-12-09T12:00:06Z"));
        TokenPolicy updated = endpointPolicy.tokenPolicy();
        assertThat(updated.accessTokenTtl()).isEqualTo(Duration.ofMinutes(1));
        assertThat(updated.refreshTokenTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(updated.retiredKeyLifetime()).isGreaterThanOrEqualTo(OAuthTokenPolicyService.MAX_ACCESS_TTL);
        assertThat(endpointPolicy.existingTokenRetentionWindow())
                .isGreaterThanOrEqualTo(OAuthTokenPolicyService.MAX_ACCESS_TTL);
        verify(policyService, times(2)).resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));
    }
}
