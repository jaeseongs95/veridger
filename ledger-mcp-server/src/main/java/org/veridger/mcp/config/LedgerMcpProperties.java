// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;
import org.veridger.application.oauth.OAuthPruneService;
import org.veridger.application.oauth.OAuthUriPolicy;

/**
 * Settings of the MCP server ({@code ledger.mcp.*}). The token is not part of any configuration file: in a
 * deployment it arrives through the secret store (a configtree property source), so its value is never printed.
 *
 * @param token              the bearer token the agents present (at least 16 characters). It is not checked by Bean
 *                           Validation: Boot prints the rejected value of a binding violation, and this one is a secret;
 *                           {@code AgentTokenProvider} checks it and names only the key
 * @param allowedHosts       host names a request may carry in its Host header (case does not matter)
 * @param allowedOrigins     origins a browser request may carry; a request without an Origin header is not a browser request
 * @param maxRequestSize     the largest request body
 * @param codePollInterval   how often the common-code revision is read to notice changes made by another process
 * @param sessionIdleTimeout how long an inactive Streamable HTTP MCP session may stay in memory before eviction
 * @param maxSessions        maximum number of concurrent Streamable HTTP MCP sessions held in memory
 * @param keepAliveInterval  interval for Streamable HTTP SSE keep-alive pings to detect dead client connections
 * @param oauth              optional standard OAuth 2.1 authorization server settings ({@code ledger.mcp.oauth.*})
 */
@Validated
@ConfigurationProperties(prefix = "ledger.mcp")
public record LedgerMcpProperties(String token,
        @DefaultValue({"127.0.0.1", "localhost"}) @NotEmpty List<String> allowedHosts,
        @DefaultValue List<String> allowedOrigins, @DefaultValue("1MB") @NotNull DataSize maxRequestSize,
        @DefaultValue("5s") @NotNull Duration codePollInterval,
        @DefaultValue("30m") @NotNull Duration sessionIdleTimeout,
        @DefaultValue("1000") long maxSessions,
        @DefaultValue("30s") @NotNull Duration keepAliveInterval,
        @DefaultValue OAuth oauth) {

    public static final Duration DEFAULT_SESSION_IDLE_TIMEOUT = Duration.ofMinutes(30);
    public static final long DEFAULT_MAX_SESSIONS = 1000L;
    public static final Duration DEFAULT_KEEP_ALIVE_INTERVAL = Duration.ofSeconds(30);

    /**
     * Standard OAuth 2.1 settings ({@code ledger.mcp.oauth.*}).
     *
     * @param dcrEnabled     whether anyone who reaches the server may register a client (RFC 7591 dynamic client
     *                       registration, {@code POST /oauth/register}); off unless the operator turns it on, as the
     *                       owner can always register clients in the admin web or with {@code ledger-cli}
     * @param dcrMaxClients  the most dynamically registered clients that may be live (not revoked) at once, 1 to
     *                       {@value #MAX_DCR_CLIENTS}; a registration over it is refused until the retention cleanup
     *                       removes unused ones (registered before the retention cutoff and with no code or token
     *                       family left) or the owner revokes some. The default, {@value #DEFAULT_DCR_MAX_CLIENTS},
     *                       leaves room for the MCP clients of one owner, each of which registers once per installation
     * @param pruneRetention how long expired or revoked codes and token families (and unused dynamically registered
     *                       clients) are kept before the cleanup deletes them; at least the 15 minutes the cleanup
     *                       itself requires ({@code OAuthPruneService.MIN_RETENTION}). The lifetime of an authorization
     *                       code is not a setting: it is fixed at 120 seconds ({@code OAuthConsentService.AUTH_CODE_TTL})
     */
    public record OAuth(
            @DefaultValue("false") boolean enabled,
            String publicUrl,
            String authorizationUrl,
            Path keyDirectory,
            @DefaultValue("false") boolean dcrEnabled,
            @DefaultValue("" + DEFAULT_DCR_MAX_CLIENTS) int dcrMaxClients,
            @DefaultValue("15m") @NotNull Duration accessTokenTtl,
            @DefaultValue("30d") @NotNull Duration refreshTokenTtl,
            @DefaultValue("15m") @NotNull Duration pruneInterval,
            @DefaultValue("7d") @NotNull Duration pruneRetention) {

        /** The default of {@code ledger.mcp.oauth.dcr-max-clients}. */
        public static final int DEFAULT_DCR_MAX_CLIENTS = 100;
        /** The highest {@code ledger.mcp.oauth.dcr-max-clients}: the clients are listed in full on the owner's screens. */
        public static final int MAX_DCR_CLIENTS = 10_000;

        public static OAuth disabled() {
            return new OAuth(false, null, null, null, false, DEFAULT_DCR_MAX_CLIENTS, Duration.ofMinutes(15),
                    Duration.ofDays(30), Duration.ofMinutes(15), Duration.ofDays(7));
        }
    }

    @ConstructorBinding
    public LedgerMcpProperties {
        allowedHosts = List.copyOf(allowedHosts);
        allowedOrigins = List.copyOf(allowedOrigins);
        oauth = oauth == null ? OAuth.disabled() : oauth;
    }

    public LedgerMcpProperties(String token, List<String> allowedHosts, List<String> allowedOrigins,
            DataSize maxRequestSize, Duration codePollInterval) {
        this(token, allowedHosts, allowedOrigins, maxRequestSize, codePollInterval, DEFAULT_SESSION_IDLE_TIMEOUT,
                DEFAULT_MAX_SESSIONS, DEFAULT_KEEP_ALIVE_INTERVAL, OAuth.disabled());
    }

    public LedgerMcpProperties(String token, List<String> allowedHosts, List<String> allowedOrigins,
            DataSize maxRequestSize, Duration codePollInterval, Duration sessionIdleTimeout, long maxSessions,
            Duration keepAliveInterval) {
        this(token, allowedHosts, allowedOrigins, maxRequestSize, codePollInterval, sessionIdleTimeout, maxSessions,
                keepAliveInterval, OAuth.disabled());
    }

    /** The maximum request size must be at least 1 byte and fit in an in-memory buffer check ({@code maxBytes + 1}). */
    @AssertTrue(message = "ledger.mcp.max-request-size must be between 1B and 2147483646B")
    public boolean isMaxRequestSizeUsable() {
        return maxRequestSize != null && maxRequestSize.toBytes() >= 1L
                && maxRequestSize.toBytes() < Integer.MAX_VALUE;
    }

    /** The common-code poll interval must be strictly positive. */
    @AssertTrue(message = "ledger.mcp.code-poll-interval must be positive")
    public boolean isCodePollIntervalUsable() {
        return codePollInterval != null && !codePollInterval.isNegative() && !codePollInterval.isZero();
    }

    /** The Streamable HTTP session idle timeout must be strictly positive so abandoned sessions are evicted. */
    @AssertTrue(message = "ledger.mcp.session-idle-timeout must be positive")
    public boolean isSessionIdleTimeoutUsable() {
        return sessionIdleTimeout != null && !sessionIdleTimeout.isNegative() && !sessionIdleTimeout.isZero();
    }

    /** The Streamable HTTP session cap must be at least 1 and bounded to prevent unbounded heap retention. */
    @AssertTrue(message = "ledger.mcp.max-sessions must be between 1 and 100000")
    public boolean isMaxSessionsUsable() {
        return maxSessions >= 1L && maxSessions <= 100_000L;
    }

    /** The Streamable HTTP keep-alive interval must be zero (disabled) or strictly positive. */
    @AssertTrue(message = "ledger.mcp.keep-alive-interval must be zero (disabled) or positive")
    public boolean isKeepAliveIntervalUsable() {
        return keepAliveInterval != null && !keepAliveInterval.isNegative();
    }

    /**
     * When keep-alive is enabled ({@code > 0}), the idle timeout must strictly exceed the keep-alive interval so
     * connected clients are not evicted before answering a keep-alive ping.
     */
    @AssertTrue(message = "ledger.mcp.session-idle-timeout must be greater than ledger.mcp.keep-alive-interval")
    public boolean isSessionIdleTimeoutLongerThanKeepAlive() {
        return sessionIdleTimeout != null && keepAliveInterval != null
                && (keepAliveInterval.isZero() || sessionIdleTimeout.compareTo(keepAliveInterval) > 0);
    }

    /** When OAuth 2.1 is enabled, public URL, authorization URL, and key directory must all be configured and valid. */
    @AssertTrue(message = "ledger.mcp.oauth.public-url, authorization-url, and key-directory are required when OAuth is enabled;"
            + " the URLs use https (plain http for a loopback host only)")
    public boolean isOAuthUrlsAndKeyDirectoryUsable() {
        if (!oauth.enabled()) {
            return true;
        }
        return oauth.keyDirectory() != null
                && OAuthUriPolicy.canonicalHttpUri(oauth.publicUrl()).isPresent()
                && OAuthUriPolicy.canonicalHttpUri(oauth.authorizationUrl()).isPresent();
    }

    /** When OAuth 2.1 is enabled, the limit of dynamically registered clients is between 1 and its maximum. */
    @AssertTrue(message = "ledger.mcp.oauth.dcr-max-clients must be between 1 and 10000")
    public boolean isOAuthDcrMaxClientsUsable() {
        if (!oauth.enabled()) {
            return true;
        }
        return oauth.dcrMaxClients() >= 1 && oauth.dcrMaxClients() <= OAuth.MAX_DCR_CLIENTS;
    }

    /**
     * When OAuth 2.1 is enabled, token and pruning durations must be positive and coherent, and the retention at least the
     * shortest one the cleanup runs with (a shorter one would make every cleanup run fail).
     */
    @AssertTrue(message = "ledger.mcp.oauth durations must be positive, refresh-token-ttl must exceed access-token-ttl, "
            + "and prune-retention must be at least 15m")
    public boolean isOAuthDurationsUsable() {
        if (!oauth.enabled()) {
            return true;
        }
        return isPositive(oauth.accessTokenTtl())
                && isPositive(oauth.refreshTokenTtl())
                && oauth.refreshTokenTtl().compareTo(oauth.accessTokenTtl()) > 0
                && isPositive(oauth.pruneInterval())
                && oauth.pruneRetention() != null
                && oauth.pruneRetention().compareTo(OAuthPruneService.MIN_RETENTION) >= 0;
    }

    private static boolean isPositive(Duration value) {
        return value != null && !value.isNegative() && !value.isZero();
    }

    /** The token is a secret: it never appears in a log line or a failure text made from this record. */
    @Override
    public String toString() {
        return "LedgerMcpProperties[token=<hidden>, allowedHosts=" + allowedHosts + ", allowedOrigins="
                + allowedOrigins + ", maxRequestSize=" + maxRequestSize + ", codePollInterval=" + codePollInterval
                + ", sessionIdleTimeout=" + sessionIdleTimeout + ", maxSessions=" + maxSessions
                + ", keepAliveInterval=" + keepAliveInterval + ", oauthEnabled=" + oauth.enabled() + "]";
    }
}
