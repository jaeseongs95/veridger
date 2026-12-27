// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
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
 * {@code ON} with an existing-token lifetime of {@link #RETENTION_WINDOW}. Registered as an extension of the test, it
 * closes every transport of the test after it.
 */
@RequiredArgsConstructor
final class TransportFixture implements AfterEachCallback {

    /** The static agent token of the settings, which the key of the recoverable session IDs is derived from. */
    static final String SECRET = "test-session-recovery-secret-0123456789";
    /** The lifetime of existing tokens that the OAuth policy of the fixture answers. */
    static final Duration RETENTION_WINDOW = Duration.ofHours(24);
    /** The path of every transport of the tests. */
    private static final String MCP_ENDPOINT = "/mcp";

    private final JsonMapper mapper;
    private final Map<BoundedStreamableServerTransportProvider, AtomicReference<Predicate<String>>> checks =
            new ConcurrentHashMap<>();
    private final List<BoundedStreamableServerTransportProvider> opened = new ArrayList<>();

    /** Creates a transport whose session IDs are signed with the key of {@link #SECRET}. */
    BoundedStreamableServerTransportProvider create(boolean disallowDelete, @Nullable Duration keepAlive,
            Duration sessionIdleTimeout, long maxSessions, Clock clock) {
        return create(disallowDelete, keepAlive, sessionIdleTimeout, maxSessions, SECRET, clock);
    }

    /**
     * Creates a transport whose session IDs are signed with the key of {@code secret} (the static agent token;
     * {@code null} for a server without one). {@code keepAlive} {@code null} turns the keep-alive pings off.
     */
    BoundedStreamableServerTransportProvider create(boolean disallowDelete, @Nullable Duration keepAlive,
            Duration sessionIdleTimeout, long maxSessions, @Nullable String secret, Clock clock) {
        AtomicReference<Predicate<String>> check = new AtomicReference<>(_ -> true);
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.isFamilyLive(anyString(), any())).thenAnswer(call -> check.get().test(call.getArgument(0)));
        when(tokens.liveFamilies(any(), any())).thenAnswer(call -> call.<Collection<String>>getArgument(0).stream()
                .filter(check.get()).collect(Collectors.toSet()));
        BoundedStreamableServerTransportProvider transport = closedAfterTest(transport(mapper,
                streamable(disallowDelete, keepAlive), settings(secret, sessionIdleTimeout, maxSessions), clock, tokens, oauthOn()));
        checks.put(transport, check);
        return transport;
    }

    /** A transport with its one constructor and its own session store and session IDs, as the server wires it. */
    static BoundedStreamableServerTransportProvider transport(JsonMapper mapper, McpServerStreamableHttpProperties streamable,
            LedgerMcpProperties settings, Clock clock, OAuthTokenService tokens, OAuthEndpointPolicy policy) {
        return new BoundedStreamableServerTransportProvider(mapper, streamable, settings, tokens, policy,
                new McpSessions(settings, clock), new RecoverableSessionIds(settings, new SecureRandom()));
    }

    /** Has a transport that the test made itself closed after the test, as those of the fixture are. */
    BoundedStreamableServerTransportProvider closedAfterTest(BoundedStreamableServerTransportProvider transport) {
        opened.add(transport);
        return transport;
    }

    @Override
    public void afterEach(ExtensionContext context) {
        opened.forEach(transport -> transport.closeGracefully().block());
    }

    /** From now on the token service of the transport answers {@code check} for whether a family is live. */
    void liveFamilies(BoundedStreamableServerTransportProvider transport, Predicate<String> check) {
        checks.get(transport).set(check);
    }

    /** The streamable HTTP settings; {@code keepAlive} {@code null} leaves the override unset. */
    static McpServerStreamableHttpProperties streamable(boolean disallowDelete, @Nullable Duration keepAlive) {
        McpServerStreamableHttpProperties streamable = new McpServerStreamableHttpProperties();
        streamable.setMcpEndpoint(MCP_ENDPOINT);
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
