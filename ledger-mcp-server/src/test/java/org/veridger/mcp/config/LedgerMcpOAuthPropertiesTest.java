// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.mcp.config.LedgerMcpProperties.OAuth;

/**
 * OAP-18 (MCP settings): with OAuth on, the public URL and the authorization URL are https (plain http for a loopback
 * host only) and the key directory is set; the token, code and pruning durations are positive, a refresh token
 * outlives an access token and the pruning keeps at least a minute. With OAuth off, none of them is checked.
 */
class LedgerMcpOAuthPropertiesTest {

    private static final Path KEYS = Path.of("keys");
    private static final String PUBLIC = "https://mcp.example.test/mcp";
    private static final String AUTHORIZE = "https://admin.example.test/oauth/authorize";
    private static final Duration MINUTE = Duration.ofMinutes(1);

    private static OAuth oauth(String publicUrl, String authorizationUrl, Path keyDirectory, Duration access,
            Duration refresh, Duration code, Duration pruneInterval, Duration retention) {
        return new OAuth(true, publicUrl, authorizationUrl, keyDirectory, true, access, refresh, code, pruneInterval,
                retention);
    }

    private static OAuth usable() {
        return oauth(PUBLIC, AUTHORIZE, KEYS, Duration.ofMinutes(15), Duration.ofDays(30), Duration.ofMinutes(2),
                Duration.ofMinutes(15), Duration.ofDays(7));
    }

    private static LedgerMcpProperties with(OAuth oauth) {
        return new LedgerMcpProperties("token", List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 1000L, Duration.ofSeconds(30), oauth);
    }

    @Test
    @DisplayName("OAP-18: OAuth off, or missing, checks nothing; OAuth on with https URLs, a key directory and coherent durations is usable")
    void usableSettings() {
        for (LedgerMcpProperties off : List.of(with(null), with(OAuth.disabled()))) {
            assertThat(off.oauth().enabled()).isFalse();
            assertThat(off.isOAuthUrlsAndKeyDirectoryUsable()).isTrue();
            assertThat(off.isOAuthDurationsUsable()).isTrue();
        }
        LedgerMcpProperties on = with(usable());
        assertThat(on.isOAuthUrlsAndKeyDirectoryUsable()).isTrue();
        assertThat(on.isOAuthDurationsUsable()).isTrue();
        assertThat(with(oauth("http://127.0.0.1:8765/mcp", "http://localhost:8766/oauth/authorize", KEYS, MINUTE,
                MINUTE.multipliedBy(2), MINUTE, MINUTE, MINUTE)).isOAuthUrlsAndKeyDirectoryUsable()).isTrue();
    }

    @Test
    @DisplayName("OAP-18: OAuth on without a key directory, or with a public or authorization URL that is plain http on another host or malformed, is refused")
    void unusableUrls() {
        for (OAuth refused : List.of(
                oauth(PUBLIC, AUTHORIZE, null, MINUTE, MINUTE.multipliedBy(2), MINUTE, MINUTE, MINUTE),
                oauth("http://mcp.example.test/mcp", AUTHORIZE, KEYS, MINUTE, MINUTE.multipliedBy(2), MINUTE, MINUTE,
                        MINUTE),
                oauth(PUBLIC, "http://admin.example.test/oauth/authorize", KEYS, MINUTE, MINUTE.multipliedBy(2),
                        MINUTE, MINUTE, MINUTE),
                oauth(null, AUTHORIZE, KEYS, MINUTE, MINUTE.multipliedBy(2), MINUTE, MINUTE, MINUTE))) {
            assertThat(with(refused).isOAuthUrlsAndKeyDirectoryUsable()).as(refused.toString()).isFalse();
        }
    }

    @Test
    @DisplayName("OAP-18: OAuth on with a missing, zero or negative duration, a refresh token that does not outlive the access token, or a pruning retention under a minute is refused")
    void unusableDurations() {
        Duration zero = Duration.ZERO;
        Duration negative = Duration.ofSeconds(-1);
        Duration two = MINUTE.multipliedBy(2);
        for (OAuth refused : List.of(
                oauth(PUBLIC, AUTHORIZE, KEYS, null, two, MINUTE, MINUTE, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, zero, two, MINUTE, MINUTE, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, negative, two, MINUTE, MINUTE, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, null, MINUTE, MINUTE, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, MINUTE, MINUTE, MINUTE, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, two, zero, MINUTE, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, two, MINUTE, zero, MINUTE),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, two, MINUTE, MINUTE, null),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, two, MINUTE, MINUTE, Duration.ofSeconds(59)))) {
            assertThat(with(refused).isOAuthDurationsUsable()).as(refused.toString()).isFalse();
        }
    }
}
