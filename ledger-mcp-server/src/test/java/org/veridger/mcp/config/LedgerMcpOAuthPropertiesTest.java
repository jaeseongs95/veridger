// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthPruneService;
import org.veridger.mcp.config.LedgerMcpProperties.OAuth;
import org.veridger.mcp.support.TestMcpProperties;

/**
 * OAP-18 (MCP settings): with OAuth on, the public URL and the authorization URL are https (plain http for a loopback
 * host only) and the key directory is set; the token and pruning durations are positive, a refresh token outlives an
 * access token and the pruning keeps at least {@link OAuthPruneService#MIN_RETENTION}. With OAuth off, none of them is
 * checked. The code lifetime is fixed and no setting.
 */
@VeridgerKind("UNIT")
class LedgerMcpOAuthPropertiesTest {

    private static final Path KEYS = Path.of("keys");
    private static final String PUBLIC = "https://mcp.example.test/mcp";
    private static final String AUTHORIZE = "https://admin.example.test/oauth/authorize";
    private static final Duration MINUTE = Duration.ofMinutes(1);
    /** The shortest retention the settings accept: every case that is not about the retention keeps it valid. */
    private static final Duration KEEP = OAuthPruneService.MIN_RETENTION;

    private static OAuth oauth(@Nullable String publicUrl, @Nullable String authorizationUrl, @Nullable Path keyDirectory,
            Duration access, Duration refresh, Duration pruneInterval, Duration retention) {
        return new OAuth(true, publicUrl, authorizationUrl, keyDirectory, true, OAuth.DEFAULT_DCR_MAX_CLIENTS, access,
                refresh, pruneInterval, retention);
    }

    private static OAuth usable() {
        return oauth(PUBLIC, AUTHORIZE, KEYS, Duration.ofMinutes(15), Duration.ofDays(30), Duration.ofMinutes(15),
                Duration.ofDays(7));
    }

    private static LedgerMcpProperties with(OAuth oauth) {
        return new LedgerMcpProperties("token", List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 1000L, Duration.ofSeconds(30), oauth);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6718")
    @Test
    @DisplayName("OAP-18: OAuth off, or missing, checks nothing; OAuth on with https URLs, a key directory and coherent durations is usable")
    void usableSettings() {
        for (LedgerMcpProperties off : List.of(TestMcpProperties.bound(Map.of()),
                with(TestMcpProperties.oauthOff()))) {
            assertThat(off.oauth().enabled()).isFalse();
            assertThat(off.isOAuthUrlsAndKeyDirectoryUsable()).isTrue();
            assertThat(off.isOAuthDurationsUsable()).isTrue();
        }
        LedgerMcpProperties on = with(usable());
        assertThat(on.isOAuthUrlsAndKeyDirectoryUsable()).isTrue();
        assertThat(on.isOAuthDurationsUsable()).isTrue();
        assertThat(with(oauth("http://127.0.0.1:8765/mcp", "http://localhost:8766/oauth/authorize", KEYS, MINUTE,
                MINUTE.multipliedBy(2), MINUTE, KEEP)).isOAuthUrlsAndKeyDirectoryUsable()).isTrue();
        assertThat(with(oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, MINUTE.plusNanos(1), MINUTE, KEEP))
                .isOAuthDurationsUsable()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6719")
    @Test
    @DisplayName("OAP-18: OAuth on without a key directory, or with a public or authorization URL that is plain http on another host or malformed, is refused")
    void unusableUrls() {
        for (OAuth refused : List.of(
                oauth(PUBLIC, AUTHORIZE, null, MINUTE, MINUTE.multipliedBy(2), MINUTE, KEEP),
                oauth("http://mcp.example.test/mcp", AUTHORIZE, KEYS, MINUTE, MINUTE.multipliedBy(2), MINUTE, KEEP),
                oauth(PUBLIC, "http://admin.example.test/oauth/authorize", KEYS, MINUTE, MINUTE.multipliedBy(2),
                        MINUTE, KEEP),
                oauth("not a url", AUTHORIZE, KEYS, MINUTE, MINUTE.multipliedBy(2), MINUTE, KEEP),
                oauth(PUBLIC, null, KEYS, MINUTE, MINUTE.multipliedBy(2), MINUTE, KEEP),
                oauth(null, AUTHORIZE, KEYS, MINUTE, MINUTE.multipliedBy(2), MINUTE, KEEP))) {
            assertThat(with(refused).isOAuthUrlsAndKeyDirectoryUsable()).as(refused.toString()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6720")
    @Test
    @DisplayName("OAP-18: OAuth on with a zero or negative duration, a refresh token that does not outlive the access token, or a pruning retention under its minimum is refused")
    void unusableDurations() {
        Duration zero = Duration.ZERO;
        Duration negative = Duration.ofSeconds(-1);
        Duration two = MINUTE.multipliedBy(2);
        for (OAuth refused : List.of(
                oauth(PUBLIC, AUTHORIZE, KEYS, zero, two, MINUTE, KEEP),
                oauth(PUBLIC, AUTHORIZE, KEYS, negative, two, MINUTE, KEEP),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, MINUTE, MINUTE, KEEP),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, two, zero, KEEP),
                oauth(PUBLIC, AUTHORIZE, KEYS, MINUTE, two, MINUTE, KEEP.minusSeconds(1)))) {
            assertThat(with(refused).isOAuthDurationsUsable()).as(refused.toString()).isFalse();
        }
    }
}
