// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.config.McpTransportConfiguration;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;

/**
 * Verifies bounded Streamable HTTP session retention, capacity enforcement, automatic idle session eviction, and
 * keep-alive override validation configured by {@link McpTransportConfiguration}.
 */
@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=session-eviction",
    "ledger.mcp.session-idle-timeout=400ms",
    "ledger.mcp.max-sessions=3",
    "ledger.mcp.keep-alive-interval=100ms"
})
@Import(SessionEvictionTest.StoppedClock.class)
class SessionEvictionTest {

    /**
     * The clock of the context: it stands still until a test moves it. How long a session was idle is then what the test
     * says, not what a loaded machine took between two requests, and the sweep of the transport evicts nothing by itself.
     */
    static final class FrozenClock extends Clock {

        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-08T10:00:00Z"));

        void advance(Duration by) {
            now.updateAndGet(instant -> instant.plus(by));
        }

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
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StoppedClock {

        @Bean
        @Primary
        FrozenClock frozenClock() {
            return new FrozenClock();
        }
    }

    private static final Header BEARER = Header.bearer(McpTestSettings.TOKEN);

    @Autowired
    private LedgerMcpProperties properties;

    @Autowired
    private FrozenClock clock;

    @Autowired
    private BoundedStreamableServerTransportProvider transport;

    @Test
    @DisplayName("PERF-MCP-01 / WCL-08: abandoned Streamable HTTP sessions are evicted by the sweep once they were idle longer than sessionIdleTimeout, and not before")
    void idleSessionIsEvictedAutomatically(RawHttp http) {
        assertThat(properties.sessionIdleTimeout()).isEqualTo(Duration.ofMillis(400));
        assertThat(properties.maxSessions()).isEqualTo(3L);
        assertThat(properties.keepAliveInterval()).isEqualTo(Duration.ofMillis(100));

        String session = http.openSession(BEARER);
        assertThat(http.listTools(session, BEARER).status()).isEqualTo(200);

        // idle for exactly the timeout: kept (each request refreshes the time of the last activity)
        clock.advance(Duration.ofMillis(400));
        transport.evictIdleSessions();
        assertThat(http.listTools(session, BEARER).status()).as("a session idle for the timeout, no longer, is kept")
                .isEqualTo(200);

        clock.advance(Duration.ofMillis(401));
        transport.evictIdleSessions();
        Reply after = http.listTools(session, BEARER);
        assertThat(after.status()).as("idle MCP session must be evicted and return 404").isEqualTo(404);
    }

    /** The settings that binding a {@code ledger.mcp} section with only the token gives: every other value its default. */
    private static LedgerMcpProperties boundDefaults() {
        return new Binder(new MapConfigurationPropertySource(Map.of("ledger.mcp.token", "test-token-0123456789")))
                .bind("ledger.mcp", LedgerMcpProperties.class).get();
    }

    /** The OAuth section that binding no OAuth setting gives: OAuth off. */
    private static LedgerMcpProperties.OAuth oauthOff() {
        return boundDefaults().oauth();
    }

    @Test
    @DisplayName("PERF-MCP-02: LedgerMcpProperties defaults bound sessions, idle timeout, and keep-alive interval (with 0s opt-out)")
    void defaultsAndValidationHold() {
        LedgerMcpProperties defaults = boundDefaults();

        assertThat(defaults.sessionIdleTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(defaults.maxSessions()).isEqualTo(1000L);
        assertThat(defaults.keepAliveInterval()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.isSessionIdleTimeoutUsable()).isTrue();
        assertThat(defaults.isMaxSessionsUsable()).isTrue();
        assertThat(defaults.isKeepAliveIntervalUsable()).isTrue();
        assertThat(defaults.isSessionIdleTimeoutLongerThanKeepAlive()).isTrue();

        LedgerMcpProperties disabledKeepAlive = new LedgerMcpProperties("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofMinutes(30), 1000L,
                Duration.ZERO, oauthOff());
        assertThat(disabledKeepAlive.isKeepAliveIntervalUsable()).isTrue();
        assertThat(disabledKeepAlive.isSessionIdleTimeoutLongerThanKeepAlive()).isTrue();

        LedgerMcpProperties bad = new LedgerMcpProperties("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ZERO, 0L, Duration.ofSeconds(-1),
                oauthOff());
        assertThat(bad.isSessionIdleTimeoutUsable()).isFalse();
        assertThat(bad.isMaxSessionsUsable()).isFalse();
        assertThat(bad.isKeepAliveIntervalUsable()).isFalse();

        LedgerMcpProperties inverted = new LedgerMcpProperties("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofSeconds(10), 100L,
                Duration.ofSeconds(10), oauthOff());
        assertThat(inverted.isSessionIdleTimeoutLongerThanKeepAlive()).isFalse();
    }

    @Test
    @DisplayName("PERF-MCP-03 / WCL-09: maxSessions cap rejects sessions above the limit with 503, however long the requests took, and recovers after idle eviction")
    void maxSessionsRejectsOverflowAndRecoversAfterEviction(RawHttp http) {
        String s1 = http.openSession(BEARER);
        String s2 = http.openSession(BEARER);
        String s3 = http.openSession(BEARER);
        assertThat(List.of(s1, s2, s3)).doesNotContainNull();

        Reply overflow = http.initialize(BEARER);
        assertThat(overflow.status()).as("4th session above max-sessions=3 must be rejected with 503").isEqualTo(503);

        // the 3 sessions go idle past the timeout and are evicted: capacity recovers cleanly
        clock.advance(Duration.ofMillis(401));
        transport.evictIdleSessions();
        String recovered = http.openSession(BEARER);
        try {
            assertThat(http.listTools(recovered, BEARER).status()).isEqualTo(200);
        } finally {
            http.delete("/mcp", BEARER, Header.session(recovered));
        }
    }

    @Test
    @DisplayName("PERF-MCP-04: McpTransportConfiguration validates Spring AI keep-alive overrides and supports 0s opt-out")
    void resolveKeepAliveValidatesOverridesAndSupportsDisable() {
        LedgerMcpProperties defaults = boundDefaults();
        assertThat(McpTransportConfiguration.resolveKeepAlive(null, defaults)).isEqualTo(Duration.ofSeconds(30));
        assertThat(McpTransportConfiguration.resolveKeepAlive(Duration.ofSeconds(15), defaults))
                .isEqualTo(Duration.ofSeconds(15));

        LedgerMcpProperties disabled = new LedgerMcpProperties("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofMinutes(30), 1000L,
                Duration.ZERO, oauthOff());
        assertThat(McpTransportConfiguration.resolveKeepAlive(null, disabled)).isNull();

        assertThatThrownBy(() -> McpTransportConfiguration.resolveKeepAlive(Duration.ZERO, defaults))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("keep-alive-interval");
        assertThatThrownBy(() -> McpTransportConfiguration.resolveKeepAlive(Duration.ofSeconds(-5), defaults))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("keep-alive-interval");
        assertThatThrownBy(() -> McpTransportConfiguration.resolveKeepAlive(Duration.ofMinutes(45), defaults))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("session-idle-timeout");
    }
}
