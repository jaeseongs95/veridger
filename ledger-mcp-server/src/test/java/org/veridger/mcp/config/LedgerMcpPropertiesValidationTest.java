// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

/**
 * Exhaustive boundary and null-safety unit tests for {@link LedgerMcpProperties} validation predicates,
 * default values, defensive list copying, and secret redaction in {@code toString()}.
 */
class LedgerMcpPropertiesValidationTest {

    private static final String TOKEN = "secret-bearer-token-0123456789";

    @Test
    @DisplayName("convenience five argument constructor populates session defaults, defensively copies lists, and hides token in toString")
    void defaultsDefensiveCopyAndToStringRedaction() {
        List<String> hosts = new ArrayList<>(List.of("127.0.0.1", "localhost"));
        List<String> origins = new ArrayList<>(List.of("http://localhost:3000"));

        LedgerMcpProperties props = new LedgerMcpProperties(TOKEN, hosts, origins,
                DataSize.ofMegabytes(1), Duration.ofSeconds(5));

        hosts.add("evil.example");
        origins.add("https://evil.example");

        assertThat(props.allowedHosts()).containsExactly("127.0.0.1", "localhost");
        assertThat(props.allowedOrigins()).containsExactly("http://localhost:3000");
        assertThatThrownBy(() -> props.allowedHosts().add("mutated"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> props.allowedOrigins().add("mutated"))
                .isInstanceOf(UnsupportedOperationException.class);

        assertThat(props.sessionIdleTimeout()).isEqualTo(LedgerMcpProperties.DEFAULT_SESSION_IDLE_TIMEOUT);
        assertThat(props.maxSessions()).isEqualTo(LedgerMcpProperties.DEFAULT_MAX_SESSIONS);
        assertThat(props.keepAliveInterval()).isEqualTo(LedgerMcpProperties.DEFAULT_KEEP_ALIVE_INTERVAL);

        String rendered = props.toString();
        assertThat(rendered)
                .contains("token=<hidden>")
                .contains("allowedHosts=[127.0.0.1, localhost]")
                .contains("allowedOrigins=[http://localhost:3000]")
                .contains("maxSessions=1000")
                .doesNotContain(TOKEN);
    }

    @Test
    @DisplayName("isMaxRequestSizeUsable checks null, lower bound 1B, and upper bound Integer.MAX_VALUE - 1")
    void maxRequestSizeBoundaries() {
        assertThat(withMaxRequestSize(null).isMaxRequestSizeUsable()).isFalse();
        assertThat(withMaxRequestSize(DataSize.ofBytes(-1L)).isMaxRequestSizeUsable()).isFalse();
        assertThat(withMaxRequestSize(DataSize.ofBytes(0L)).isMaxRequestSizeUsable()).isFalse();
        assertThat(withMaxRequestSize(DataSize.ofBytes(1L)).isMaxRequestSizeUsable()).isTrue();
        assertThat(withMaxRequestSize(DataSize.ofBytes(Integer.MAX_VALUE - 1L)).isMaxRequestSizeUsable()).isTrue();
        assertThat(withMaxRequestSize(DataSize.ofBytes(Integer.MAX_VALUE)).isMaxRequestSizeUsable()).isFalse();
    }

    @Test
    @DisplayName("isCodePollIntervalUsable requires a strictly positive non-null duration")
    void codePollIntervalBoundaries() {
        assertThat(withCodePollInterval(null).isCodePollIntervalUsable()).isFalse();
        assertThat(withCodePollInterval(Duration.ofMillis(-1)).isCodePollIntervalUsable()).isFalse();
        assertThat(withCodePollInterval(Duration.ZERO).isCodePollIntervalUsable()).isFalse();
        assertThat(withCodePollInterval(Duration.ofMillis(1)).isCodePollIntervalUsable()).isTrue();
    }

    @Test
    @DisplayName("isSessionIdleTimeoutUsable requires a strictly positive non-null duration")
    void sessionIdleTimeoutBoundaries() {
        assertThat(withSessionSettings(null, 10L, Duration.ZERO).isSessionIdleTimeoutUsable()).isFalse();
        assertThat(withSessionSettings(Duration.ofSeconds(-1), 10L, Duration.ZERO).isSessionIdleTimeoutUsable())
                .isFalse();
        assertThat(withSessionSettings(Duration.ZERO, 10L, Duration.ZERO).isSessionIdleTimeoutUsable()).isFalse();
        assertThat(withSessionSettings(Duration.ofMillis(1), 10L, Duration.ZERO).isSessionIdleTimeoutUsable())
                .isTrue();
    }

    @Test
    @DisplayName("isMaxSessionsUsable enforces inclusive range 1 to 100000")
    void maxSessionsBoundaries() {
        assertThat(withSessionSettings(Duration.ofMinutes(5), -1L, Duration.ZERO).isMaxSessionsUsable()).isFalse();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 0L, Duration.ZERO).isMaxSessionsUsable()).isFalse();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 1L, Duration.ZERO).isMaxSessionsUsable()).isTrue();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 100_000L, Duration.ZERO).isMaxSessionsUsable()).isTrue();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 100_001L, Duration.ZERO).isMaxSessionsUsable()).isFalse();
    }

    @Test
    @DisplayName("isKeepAliveIntervalUsable allows zero or positive and rejects null or negative")
    void keepAliveIntervalBoundaries() {
        assertThat(withSessionSettings(Duration.ofMinutes(5), 10L, null).isKeepAliveIntervalUsable()).isFalse();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 10L, Duration.ofMillis(-1)).isKeepAliveIntervalUsable())
                .isFalse();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 10L, Duration.ZERO).isKeepAliveIntervalUsable()).isTrue();
        assertThat(withSessionSettings(Duration.ofMinutes(5), 10L, Duration.ofMillis(1)).isKeepAliveIntervalUsable())
                .isTrue();
    }

    @Test
    @DisplayName("isSessionIdleTimeoutLongerThanKeepAlive handles nulls, zero opt-out, equal, shorter, and longer durations")
    void sessionIdleTimeoutVersusKeepAliveBoundaries() {
        assertThat(withSessionSettings(null, 10L, Duration.ofSeconds(10)).isSessionIdleTimeoutLongerThanKeepAlive())
                .isFalse();
        assertThat(withSessionSettings(Duration.ofSeconds(30), 10L, null).isSessionIdleTimeoutLongerThanKeepAlive())
                .isFalse();
        assertThat(withSessionSettings(Duration.ofMillis(1), 10L, Duration.ZERO)
                .isSessionIdleTimeoutLongerThanKeepAlive()).isTrue();
        assertThat(withSessionSettings(Duration.ofSeconds(11), 10L, Duration.ofSeconds(10))
                .isSessionIdleTimeoutLongerThanKeepAlive()).isTrue();
        assertThat(withSessionSettings(Duration.ofSeconds(10), 10L, Duration.ofSeconds(10))
                .isSessionIdleTimeoutLongerThanKeepAlive()).isFalse();
        assertThat(withSessionSettings(Duration.ofSeconds(9), 10L, Duration.ofSeconds(10))
                .isSessionIdleTimeoutLongerThanKeepAlive()).isFalse();
    }

    @Test
    @DisplayName("OAS-14: dynamic registration is off by default and dcr-max-clients is checked from 1 to 10000 when OAuth is on, and not at all when it is off")
    void dcrDefaultsAndLimitBoundaries() {
        LedgerMcpProperties.OAuth disabled = LedgerMcpProperties.OAuth.disabled();
        assertThat(disabled.dcrEnabled()).isFalse();
        assertThat(disabled.dcrMaxClients()).isEqualTo(100);
        assertThat(new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5)).oauth()).isEqualTo(disabled);

        assertThat(withOAuth(true, 0).isOAuthDcrMaxClientsUsable()).isFalse();
        assertThat(withOAuth(true, 1).isOAuthDcrMaxClientsUsable()).isTrue();
        assertThat(withOAuth(true, 10_000).isOAuthDcrMaxClientsUsable()).isTrue();
        assertThat(withOAuth(true, 10_001).isOAuthDcrMaxClientsUsable()).isFalse();
        assertThat(withOAuth(false, 0).isOAuthDcrMaxClientsUsable()).isTrue();
    }

    private static LedgerMcpProperties withOAuth(boolean enabled, int dcrMaxClients) {
        LedgerMcpProperties.OAuth defaults = LedgerMcpProperties.OAuth.disabled();
        LedgerMcpProperties.OAuth oauth = new LedgerMcpProperties.OAuth(enabled, "http://127.0.0.1:8765/mcp",
                "http://127.0.0.1:8766/oauth/authorize", Path.of("keys"), true, dcrMaxClients,
                defaults.accessTokenTtl(), defaults.refreshTokenTtl(), defaults.authCodeTtl(), defaults.pruneInterval(),
                defaults.pruneRetention());
        return new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30), oauth);
    }

    private static LedgerMcpProperties withMaxRequestSize(DataSize maxRequestSize) {
        return new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), maxRequestSize,
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30));
    }

    private static LedgerMcpProperties withCodePollInterval(Duration pollInterval) {
        return new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                pollInterval, Duration.ofMinutes(30), 100L, Duration.ofSeconds(30));
    }

    private static LedgerMcpProperties withSessionSettings(Duration idleTimeout, long maxSessions,
            Duration keepAlive) {
        return new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), idleTimeout, maxSessions, keepAlive);
    }
}
