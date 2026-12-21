// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.util.unit.DataSize;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.mcp.support.TestMcpProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds {@link BoundedStreamableServerTransportProvider} with its one constructor from the settings a test names, and
 * stands in for the OAuth collaborators: the token service answers whether a family is live with the check the test
 * gives for that transport ({@link #liveFamilies}; every family is live until it gives one), and the OAuth policy is
 * {@code ON} with an existing-token lifetime of {@link #RETENTION_WINDOW}.
 */
final class TransportFixture {

    /** The static agent token of the settings, which the key of the recoverable session IDs is derived from. */
    static final String SECRET = "test-session-recovery-secret-0123456789";
    /** The lifetime of existing tokens that the OAuth policy of the fixture answers. */
    static final Duration RETENTION_WINDOW = Duration.ofHours(24);

    private final JsonMapper mapper;
    private final Map<BoundedStreamableServerTransportProvider, AtomicReference<Predicate<String>>> checks =
            new ConcurrentHashMap<>();

    TransportFixture(JsonMapper mapper) {
        this.mapper = mapper;
    }

    /** A transport at {@code mcpEndpoint} whose session IDs are signed with the key of {@link #SECRET}. */
    BoundedStreamableServerTransportProvider create(String mcpEndpoint, boolean disallowDelete, @Nullable Duration keepAlive,
            Duration sessionIdleTimeout, long maxSessions, Clock clock) {
        return create(mcpEndpoint, disallowDelete, keepAlive, sessionIdleTimeout, maxSessions, SECRET, clock);
    }

    /**
     * A transport whose session IDs are signed with the key of {@code secret} (the static agent token; {@code null}
     * for a server without one). {@code keepAlive} {@code null} turns the keep-alive pings off.
     */
    BoundedStreamableServerTransportProvider create(String mcpEndpoint, boolean disallowDelete, @Nullable Duration keepAlive,
            Duration sessionIdleTimeout, long maxSessions, @Nullable String secret, Clock clock) {
        AtomicReference<Predicate<String>> check = new AtomicReference<>(family -> true);
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.isFamilyLive(anyString(), any())).thenAnswer(call -> check.get().test(call.getArgument(0)));
        BoundedStreamableServerTransportProvider transport = new BoundedStreamableServerTransportProvider(mapper,
                streamable(mcpEndpoint, disallowDelete, keepAlive), settings(secret, sessionIdleTimeout, maxSessions),
                clock, tokens, oauthOn());
        checks.put(transport, check);
        return transport;
    }

    /** From now on the token service of the transport answers {@code check} for whether a family is live. */
    void liveFamilies(BoundedStreamableServerTransportProvider transport, Predicate<String> check) {
        checks.get(transport).set(check);
    }

    /** The streamable HTTP settings; {@code keepAlive} {@code null} leaves the override unset. */
    static McpServerStreamableHttpProperties streamable(String mcpEndpoint, boolean disallowDelete,
            @Nullable Duration keepAlive) {
        McpServerStreamableHttpProperties streamable = new McpServerStreamableHttpProperties();
        streamable.setMcpEndpoint(mcpEndpoint);
        streamable.setDisallowDelete(disallowDelete);
        if (keepAlive != null) {
            streamable.setKeepAliveInterval(keepAlive);
        }
        return streamable;
    }

    /** The MCP settings with the keep-alive of {@code ledger.mcp} off (the streamable override alone turns it on). */
    static LedgerMcpProperties settings(@Nullable String token, Duration sessionIdleTimeout, long maxSessions) {
        return TestMcpProperties.of(token, List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), sessionIdleTimeout, maxSessions, Duration.ZERO);
    }

    /** An OAuth policy that is {@code ON} with an existing-token lifetime of {@link #RETENTION_WINDOW}. */
    static OAuthEndpointPolicy oauthOn() {
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        when(policy.enabled()).thenReturn(true);
        when(policy.effectiveState()).thenReturn(OAuthOperationalState.ON);
        when(policy.existingTokenRetentionWindow()).thenReturn(RETENTION_WINDOW);
        return policy;
    }
}
