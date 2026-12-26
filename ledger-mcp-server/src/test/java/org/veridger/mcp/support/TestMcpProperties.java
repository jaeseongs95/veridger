// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.mcp.config.LedgerMcpProperties;

/**
 * Settings of the MCP server for the unit tests, built with the one constructor of {@link LedgerMcpProperties}. Every value a
 * test does not name is the default that binding an empty {@code ledger.mcp} section gives (the {@code @DefaultValue} of the
 * record), so a test reads like the configuration it stands for.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestMcpProperties {

    /** The default of {@code ledger.mcp.session-idle-timeout}. */
    public static final Duration SESSION_IDLE_TIMEOUT = Duration.ofMinutes(30);
    /** The default of {@code ledger.mcp.max-sessions}. */
    public static final long MAX_SESSIONS = 1000L;
    /** The default of {@code ledger.mcp.keep-alive-interval}. */
    public static final Duration KEEP_ALIVE_INTERVAL = Duration.ofSeconds(30);

    /**
     * The settings that binding the given {@code ledger.mcp.*} keys gives (keys without the prefix, as in
     * {@code token}); every key not given takes its {@code @DefaultValue}.
     */
    public static LedgerMcpProperties bound(Map<String, String> settings) {
        Map<String, String> prefixed = new LinkedHashMap<>();
        settings.forEach((key, value) -> prefixed.put("ledger.mcp." + key, value));
        // a converter of this Binder alone (an editor initializer makes one): the shared one of Boot fills its editors
        // lazily without a lock, test classes run concurrently, and a lost race leaves "no converter" (for example
        // String -> Path) cached for the whole JVM
        return new Binder(List.of(new MapConfigurationPropertySource(prefixed)), null, null, ignored -> { })
                .bindOrCreate("ledger.mcp", LedgerMcpProperties.class);
    }

    /** The {@code ledger.mcp.oauth} section that binding no OAuth setting gives: OAuth off. */
    public static LedgerMcpProperties.OAuth oauthOff() {
        return new LedgerMcpProperties.OAuth(false, null, null, null, false,
                LedgerMcpProperties.OAuth.DEFAULT_DCR_MAX_CLIENTS, Duration.ofMinutes(15), Duration.ofDays(30),
                Duration.ofMinutes(15), Duration.ofDays(7));
    }

    /** The settings with the default session settings and OAuth off. */
    public static LedgerMcpProperties of(@Nullable String token, List<String> allowedHosts, List<String> allowedOrigins,
            DataSize maxRequestSize, Duration codePollInterval) {
        return of(token, allowedHosts, allowedOrigins, maxRequestSize, codePollInterval, SESSION_IDLE_TIMEOUT,
                MAX_SESSIONS, KEEP_ALIVE_INTERVAL);
    }

    /** The settings with OAuth off. */
    public static LedgerMcpProperties of(@Nullable String token, List<String> allowedHosts, List<String> allowedOrigins,
            DataSize maxRequestSize, Duration codePollInterval, Duration sessionIdleTimeout, long maxSessions,
            Duration keepAliveInterval) {
        return new LedgerMcpProperties(token, allowedHosts, allowedOrigins, maxRequestSize, codePollInterval,
                sessionIdleTimeout, maxSessions, keepAliveInterval, oauthOff());
    }
}
