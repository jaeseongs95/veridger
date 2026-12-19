// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthPruneService;
import org.veridger.mcp.support.TestMcpProperties;

/**
 * Exhaustive boundary and null-safety unit tests for {@link LedgerMcpProperties} validation predicates,
 * default values, defensive list copying, and secret redaction in {@code toString()}.
 */
class LedgerMcpPropertiesValidationTest {

    private static final String TOKEN = "secret-bearer-token-0123456789";

    @Test
    @DisplayName("binding only the token gives the documented session defaults and OAuth off, the test settings use the same defaults, and a missing OAuth section is refused when the record is built directly")
    void bindingGivesTheDefaults() {
        LedgerMcpProperties bound = TestMcpProperties.bound(Map.of("token", TOKEN));

        assertThat(bound.allowedHosts()).containsExactly("127.0.0.1", "localhost");
        assertThat(bound.allowedOrigins()).isEmpty();
        assertThat(bound.maxRequestSize()).isEqualTo(DataSize.ofMegabytes(1));
        assertThat(bound.codePollInterval()).isEqualTo(Duration.ofSeconds(5));
        assertThat(bound.sessionIdleTimeout()).isEqualTo(TestMcpProperties.SESSION_IDLE_TIMEOUT);
        assertThat(bound.maxSessions()).isEqualTo(TestMcpProperties.MAX_SESSIONS);
        assertThat(bound.keepAliveInterval()).isEqualTo(TestMcpProperties.KEEP_ALIVE_INTERVAL);
        assertThat(bound.oauth()).isEqualTo(TestMcpProperties.oauthOff());

        assertThatThrownBy(() -> new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30),
                null)).isInstanceOf(NullPointerException.class).hasMessage("oauth");
    }

    @Test
    @DisplayName("the settings defensively copy lists and hide the token in toString")
    void defensiveCopyAndToStringRedaction() {
        List<String> hosts = new ArrayList<>(List.of("127.0.0.1", "localhost"));
        List<String> origins = new ArrayList<>(List.of("http://localhost:3000"));

        LedgerMcpProperties props = TestMcpProperties.of(TOKEN, hosts, origins,
                DataSize.ofMegabytes(1), Duration.ofSeconds(5));

        hosts.add("evil.example");
        origins.add("https://evil.example");

        assertThat(props.allowedHosts()).containsExactly("127.0.0.1", "localhost");
        assertThat(props.allowedOrigins()).containsExactly("http://localhost:3000");
        assertThatThrownBy(() -> props.allowedHosts().add("mutated"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> props.allowedOrigins().add("mutated"))
                .isInstanceOf(UnsupportedOperationException.class);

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
        LedgerMcpProperties.OAuth disabled = TestMcpProperties.oauthOff();
        assertThat(disabled.dcrEnabled()).isFalse();
        assertThat(disabled.dcrMaxClients()).isEqualTo(100);
        assertThat(TestMcpProperties.bound(Map.of("token", TOKEN)).oauth()).isEqualTo(disabled);

        assertThat(withOAuth(true, 0).isOAuthDcrMaxClientsUsable()).isFalse();
        assertThat(withOAuth(true, 1).isOAuthDcrMaxClientsUsable()).isTrue();
        assertThat(withOAuth(true, 10_000).isOAuthDcrMaxClientsUsable()).isTrue();
        assertThat(withOAuth(true, 10_001).isOAuthDcrMaxClientsUsable()).isFalse();
        assertThat(withOAuth(false, 0).isOAuthDcrMaxClientsUsable()).isTrue();
    }

    @Test
    @DisplayName("OAS-15: prune-retention is accepted from the 15 minutes the cleanup runs with, refused just below and at the former 1 minute bound, and not checked with OAuth off")
    void pruneRetentionLowerBoundIsTheCleanupBound() {
        assertThat(OAuthPruneService.MIN_RETENTION).isEqualTo(Duration.ofMinutes(15));
        assertThat(withRetention(true, Duration.ofMinutes(15)).isOAuthDurationsUsable()).isTrue();
        assertThat(withRetention(true, Duration.ofDays(7)).isOAuthDurationsUsable()).isTrue();
        assertThat(withRetention(true, Duration.ofMinutes(15).minusNanos(1)).isOAuthDurationsUsable()).isFalse();
        assertThat(withRetention(true, Duration.ofMinutes(14).plusSeconds(59)).isOAuthDurationsUsable()).isFalse();
        assertThat(withRetention(true, Duration.ofMinutes(1)).isOAuthDurationsUsable()).isFalse();
        assertThat(withRetention(true, null).isOAuthDurationsUsable()).isFalse();
        assertThat(withRetention(false, Duration.ofMinutes(1)).isOAuthDurationsUsable()).isTrue();
    }

    @Test
    @DisplayName("OAS-16: the OAuth settings have no authorization code lifetime, which is fixed at 120 seconds in the consent service")
    void authorizationCodeLifetimeIsNotASetting() {
        assertThat(Arrays.stream(LedgerMcpProperties.OAuth.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactly("enabled", "publicUrl", "authorizationUrl", "keyDirectory", "dcrEnabled",
                        "dcrMaxClients", "accessTokenTtl", "refreshTokenTtl", "pruneInterval", "pruneRetention");
        assertThat(OAuthConsentService.AUTH_CODE_TTL).isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    @DisplayName("OAS-22: no OAuth section means OAuth off; with OAuth on, the URLs and key directory are required and must be usable, and the token lifetimes and cleanup interval must be positive with the refresh lifetime longer than the access lifetime")
    void oauthSectionChecks() {
        LedgerMcpProperties.OAuth defaults = TestMcpProperties.oauthOff();
        assertThat(TestMcpProperties.bound(Map.of("token", TOKEN)).oauth()).isEqualTo(defaults);
        assertThat(defaults.enabled()).isFalse();

        assertThat(with(oauth(PUBLIC_URL, AUTHORIZATION_URL, Path.of("keys"))).isOAuthUrlsAndKeyDirectoryUsable())
                .isTrue();
        assertThat(with(oauth(PUBLIC_URL, AUTHORIZATION_URL, null)).isOAuthUrlsAndKeyDirectoryUsable()).isFalse();
        assertThat(with(oauth("not a url", AUTHORIZATION_URL, Path.of("keys"))).isOAuthUrlsAndKeyDirectoryUsable())
                .isFalse();
        assertThat(with(oauth(PUBLIC_URL, null, Path.of("keys"))).isOAuthUrlsAndKeyDirectoryUsable()).isFalse();
        assertThat(with(defaults).isOAuthUrlsAndKeyDirectoryUsable()).isTrue();

        Duration access = defaults.accessTokenTtl();
        Duration refresh = defaults.refreshTokenTtl();
        Duration interval = defaults.pruneInterval();
        assertThat(with(durations(access, refresh, interval)).isOAuthDurationsUsable()).isTrue();
        assertThat(with(durations(null, refresh, interval)).isOAuthDurationsUsable()).isFalse();
        assertThat(with(durations(Duration.ZERO, refresh, interval)).isOAuthDurationsUsable()).isFalse();
        assertThat(with(durations(Duration.ofSeconds(-1), refresh, interval)).isOAuthDurationsUsable()).isFalse();
        assertThat(with(durations(access, null, interval)).isOAuthDurationsUsable()).isFalse();
        assertThat(with(durations(access, access, interval)).isOAuthDurationsUsable()).isFalse();
        assertThat(with(durations(access, access.plusNanos(1), interval)).isOAuthDurationsUsable()).isTrue();
        assertThat(with(durations(access, refresh, Duration.ZERO)).isOAuthDurationsUsable()).isFalse();
    }

    private static final String PUBLIC_URL = "http://127.0.0.1:8765/mcp";
    private static final String AUTHORIZATION_URL = "http://127.0.0.1:8766/oauth/authorize";

    private static LedgerMcpProperties.OAuth oauth(String publicUrl, String authorizationUrl, Path keyDirectory) {
        LedgerMcpProperties.OAuth d = TestMcpProperties.oauthOff();
        return new LedgerMcpProperties.OAuth(true, publicUrl, authorizationUrl, keyDirectory, false,
                d.dcrMaxClients(), d.accessTokenTtl(), d.refreshTokenTtl(), d.pruneInterval(), d.pruneRetention());
    }

    private static LedgerMcpProperties.OAuth durations(Duration access, Duration refresh, Duration interval) {
        LedgerMcpProperties.OAuth d = TestMcpProperties.oauthOff();
        return new LedgerMcpProperties.OAuth(true, PUBLIC_URL, AUTHORIZATION_URL, Path.of("keys"), false,
                d.dcrMaxClients(), access, refresh, interval, d.pruneRetention());
    }

    private static LedgerMcpProperties with(LedgerMcpProperties.OAuth oauth) {
        return new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30), oauth);
    }

    private static LedgerMcpProperties withOAuth(boolean enabled, int dcrMaxClients) {
        return withOAuth(enabled, dcrMaxClients, TestMcpProperties.oauthOff().pruneRetention());
    }

    private static LedgerMcpProperties withRetention(boolean enabled, Duration pruneRetention) {
        return withOAuth(enabled, LedgerMcpProperties.OAuth.DEFAULT_DCR_MAX_CLIENTS, pruneRetention);
    }

    private static LedgerMcpProperties withOAuth(boolean enabled, int dcrMaxClients, Duration pruneRetention) {
        LedgerMcpProperties.OAuth defaults = TestMcpProperties.oauthOff();
        LedgerMcpProperties.OAuth oauth = new LedgerMcpProperties.OAuth(enabled, "http://127.0.0.1:8765/mcp",
                "http://127.0.0.1:8766/oauth/authorize", Path.of("keys"), true, dcrMaxClients,
                defaults.accessTokenTtl(), defaults.refreshTokenTtl(), defaults.pruneInterval(), pruneRetention);
        return new LedgerMcpProperties(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30), oauth);
    }

    private static LedgerMcpProperties withMaxRequestSize(DataSize maxRequestSize) {
        return TestMcpProperties.of(TOKEN, List.of("127.0.0.1"), List.of(), maxRequestSize,
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30));
    }

    private static LedgerMcpProperties withCodePollInterval(Duration pollInterval) {
        return TestMcpProperties.of(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                pollInterval, Duration.ofMinutes(30), 100L, Duration.ofSeconds(30));
    }

    private static LedgerMcpProperties withSessionSettings(Duration idleTimeout, long maxSessions,
            Duration keepAlive) {
        return TestMcpProperties.of(TOKEN, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), idleTimeout, maxSessions, keepAlive);
    }
}
