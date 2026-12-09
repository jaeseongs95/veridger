// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSession;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.McpStreamableServerTransport;
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.ProtocolVersions;
import io.modelcontextprotocol.util.KeepAliveScheduler;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerStdioDisabledCondition;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Veridger-owned Streamable HTTP MCP transport provider replacing Spring AI's final
 * {@code WebMvcStreamableServerTransportProvider} to enforce transport hardening and per-principal session isolation:
 * <ul>
 * <li>Atomic {@code maxSessions} admission under a single lock so concurrent {@code initialize} floods can never
 * overshoot session capacity.</li>
 * <li>Idle session eviction and earlier reclamation of disconnected sessions when admission reaches capacity.
 * In-flight requests are protected from eviction.</li>
 * <li>SSE-only keep-alive probing that skips POST-only sessions (eliminating false {@code Stream unavailable} errors)
 * and releases dead listening streams via {@code onPingFailure}.</li>
 * <li>Per-principal session binding ({@code static:agent} vs {@code oauth:<authorId>}) so one authenticated caller can
 * never attach to, post to, or delete another caller's {@code mcp-session-id}, plus {@link McpTransportContext}
 * propagation of OAuth {@link AuthorId} into {@code ToolCatalog}.</li>
 * <li>A {@code list_changed} notification that a session could not receive, because its listening stream was not open
 * yet or was gone, is kept for the session and sent when it opens its listening stream next, so its lists never stay
 * stale until a later change.</li>
 * </ul>
 */
@Component
@Conditional({McpServerStdioDisabledCondition.class, McpServerAutoConfiguration.EnabledStreamableServerCondition.class})
public final class BoundedStreamableServerTransportProvider implements McpStreamableServerTransportProvider {

    public static final String MESSAGE_EVENT_TYPE = "message";

    private static final String STATIC_AGENT_PRINCIPAL = "static:agent";
    private static final String SESSION_MAC_ALGORITHM = "HmacSHA256";
    private static final String SESSION_MAC_DOMAIN = "veridger:mcp-session-recovery:v1:";
    private static final int SESSION_MAC_TAG_BYTES = 16;
    private static final long DEFAULT_MAX_SESSIONS_PER_PRINCIPAL = 16L;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
    private static final Logger LOG = LoggerFactory.getLogger(BoundedStreamableServerTransportProvider.class);
    private static final Duration MIN_SWEEP_INTERVAL = Duration.ofMillis(50);
    private static final Duration MAX_SWEEP_INTERVAL = Duration.ofMinutes(1);
    private static final Duration CAPACITY_IDLE_GRACE = Duration.ofMinutes(1);
    /**
     * The notifications that say a list of the server changed. Each is a state (the list is no longer what the client
     * listed), not an event, so one that a session missed is kept, at most once per method, and sent on its next
     * listening stream.
     */
    private static final Set<String> LIST_CHANGED_METHODS = Set.of(McpSchema.METHOD_NOTIFICATION_TOOLS_LIST_CHANGED,
            McpSchema.METHOD_NOTIFICATION_RESOURCES_LIST_CHANGED, McpSchema.METHOD_NOTIFICATION_PROMPTS_LIST_CHANGED);

    private record PrincipalBinding(String sessionKey, AuthorId oauthAuthor, String oauthFamily) {
    }

    private final McpJsonMapper jsonMapper;
    private final String mcpEndpoint;
    private final boolean disallowDelete;
    private final Duration sessionIdleTimeout;
    private final long maxSessions;
    private final long maxSessionsPerPrincipal;
    private final SecretKeySpec sessionMacKey;
    private final Clock clock;
    private final RouterFunction<ServerResponse> routerFunction;
    private final ConcurrentHashMap<String, SessionEntry> sessions = new ConcurrentHashMap<>();
    private final Object admissionLock = new Object();
    private long pendingAdmissions;
    private final Map<String, Long> pendingByPrincipal = new HashMap<>();
    private final Map<String, CompletableFuture<SessionEntry>> inFlightRecoveries = new HashMap<>();
    private volatile McpStreamableServerSession.Factory sessionFactory;
    private volatile boolean closing;
    private final KeepAliveScheduler keepAliveScheduler;
    private final Disposable idleSweepSubscription;
    private final ReentrantLock keepAliveTickLock = new ReentrantLock();
    private final Condition keepAliveTicked = keepAliveTickLock.newCondition();
    private long keepAliveTicks;
    private volatile Predicate<String> liveFamilies = familyId -> true;

    @Autowired
    public BoundedStreamableServerTransportProvider(@Qualifier("mcpServerJsonMapper") JsonMapper jsonMapper,
            McpServerStreamableHttpProperties streamableProperties, LedgerMcpProperties mcpProperties, Clock clock) {
        this(new JacksonMcpJsonMapper(jsonMapper), streamableProperties.getMcpEndpoint(),
                streamableProperties.isDisallowDelete(),
                McpTransportConfiguration.resolveKeepAlive(streamableProperties.getKeepAliveInterval(), mcpProperties),
                mcpProperties.sessionIdleTimeout(), mcpProperties.maxSessions(),
                computePerPrincipalCap(mcpProperties.maxSessions()),
                deriveSessionMacKey(mcpProperties.token()), clock);
    }

    BoundedStreamableServerTransportProvider(McpJsonMapper jsonMapper, String mcpEndpoint, boolean disallowDelete,
            Duration keepAliveInterval, Duration sessionIdleTimeout, long maxSessions, Clock clock) {
        this(jsonMapper, mcpEndpoint, disallowDelete, keepAliveInterval, sessionIdleTimeout, maxSessions,
                computePerPrincipalCap(maxSessions), deriveSessionMacKey("test-session-recovery-key"), clock);
    }

    BoundedStreamableServerTransportProvider(McpJsonMapper jsonMapper, String mcpEndpoint, boolean disallowDelete,
            Duration keepAliveInterval, Duration sessionIdleTimeout, long maxSessions, long maxSessionsPerPrincipal,
            String sessionSecret, Clock clock) {
        this(jsonMapper, mcpEndpoint, disallowDelete, keepAliveInterval, sessionIdleTimeout, maxSessions,
                maxSessionsPerPrincipal, deriveSessionMacKey(sessionSecret), clock);
    }

    private BoundedStreamableServerTransportProvider(McpJsonMapper jsonMapper, String mcpEndpoint,
            boolean disallowDelete, Duration keepAliveInterval, Duration sessionIdleTimeout, long maxSessions,
            long maxSessionsPerPrincipal, SecretKeySpec sessionMacKey, Clock clock) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper must not be null");
        this.mcpEndpoint = Objects.requireNonNull(mcpEndpoint, "mcpEndpoint must not be null");
        this.disallowDelete = disallowDelete;
        this.sessionIdleTimeout = Objects.requireNonNull(sessionIdleTimeout, "sessionIdleTimeout must not be null");
        if (maxSessions < 1L) {
            throw new IllegalArgumentException("maxSessions must be positive");
        }
        if (maxSessionsPerPrincipal < 1L || maxSessionsPerPrincipal > maxSessions) {
            throw new IllegalArgumentException("maxSessionsPerPrincipal must be between 1 and maxSessions");
        }
        this.maxSessions = maxSessions;
        this.maxSessionsPerPrincipal = maxSessionsPerPrincipal;
        this.sessionMacKey = Objects.requireNonNull(sessionMacKey, "sessionMacKey must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.routerFunction = RouterFunctions.route()
                .GET(this.mcpEndpoint, this::handleGet)
                .POST(this.mcpEndpoint, this::handlePost)
                .DELETE(this.mcpEndpoint, this::handleDelete)
                .build();
        if (keepAliveInterval != null) {
            this.keepAliveScheduler = KeepAliveScheduler
                    .builder(() -> {
                        recordKeepAliveTick();
                        return closing ? Flux.empty()
                                : Flux.fromIterable(sessions.values())
                                        .filter(entry -> entry.session.hasListeningStream()
                                                && !releaseIfRevoked(entry))
                                        .map(entry -> entry.session)
                                        .cast(McpSession.class);
                    })
                    .initialDelay(keepAliveInterval)
                    .interval(keepAliveInterval)
                    .onPingFailure(failed -> {
                        if (failed instanceof McpStreamableServerSession session) {
                            LOG.debug("keep-alive ping failed for SSE stream of session {}; releasing stream",
                                    redactSessionId(session.getId()));
                            session.releaseListeningStream();
                        }
                    })
                    .build();
            this.keepAliveScheduler.start();
        } else {
            this.keepAliveScheduler = null;
        }
        Duration sweepInterval = computeSweepInterval(sessionIdleTimeout);
        this.idleSweepSubscription = Flux.interval(sweepInterval, sweepInterval)
                .subscribe(tick -> runIdleSweep(),
                        err -> LOG.warn("idle MCP session sweep stream terminated unexpectedly: {}",
                                err.getMessage(), err));
    }

    private void recordKeepAliveTick() {
        keepAliveTickLock.lock();
        try {
            keepAliveTicks++;
            keepAliveTicked.signalAll();
        } finally {
            keepAliveTickLock.unlock();
        }
    }

    /** Current number of keep-alive scheduler ticks observed since startup. */
    public long keepAliveTickCount() {
        keepAliveTickLock.lock();
        try {
            return keepAliveTicks;
        } finally {
            keepAliveTickLock.unlock();
        }
    }

    /** Waits deterministically until the keep-alive scheduler has reached {@code targetTickCount} or {@code timeout} elapses. */
    public boolean awaitKeepAliveTicks(long targetTickCount, Duration timeout) throws InterruptedException {
        long remainingNanos = timeout.toNanos();
        keepAliveTickLock.lock();
        try {
            while (keepAliveTicks < targetTickCount) {
                if (remainingNanos <= 0L) {
                    return false;
                }
                remainingNanos = keepAliveTicked.awaitNanos(remainingNanos);
            }
            return true;
        } finally {
            keepAliveTickLock.unlock();
        }
    }

    private void runIdleSweep() {
        try {
            evictIdleSessions();
        } catch (RuntimeException failure) {
            LOG.warn("idle MCP session sweep failed: {}", failure.getMessage(), failure);
        }
    }

    static Duration computeSweepInterval(Duration idleTimeout) {
        Duration quarter = idleTimeout.dividedBy(4);
        if (quarter.compareTo(MIN_SWEEP_INTERVAL) < 0) {
            return MIN_SWEEP_INTERVAL;
        }
        if (quarter.compareTo(MAX_SWEEP_INTERVAL) > 0) {
            return MAX_SWEEP_INTERVAL;
        }
        return quarter;
    }

    /**
     * Checks the OAuth token family of a listening stream with the database before the stream is sent to (a
     * notification or a keep-alive ping), so a stream opened with a token whose family was revoked, expired or whose
     * client was revoked since, or whose connection has no unused refresh token and its last access token expired
     * ({@code ledger.mcp.oauth.access-token-ttl}), is closed instead of receiving more. Without this bean every stream
     * counts as live.
     */
    void useOAuthTokens(OAuthTokenService oauthTokens, LedgerMcpProperties properties) {
        useOAuthTokens(oauthTokens, properties, null);
    }

    @Autowired(required = false)
    void useOAuthTokens(OAuthTokenService oauthTokens, LedgerMcpProperties properties,
            org.springframework.beans.factory.ObjectProvider<org.veridger.mcp.oauth.OAuthEndpointPolicy> endpointPolicy) {
        useLiveFamilies(familyId -> {
            org.veridger.mcp.oauth.OAuthEndpointPolicy policy = endpointPolicy == null ? null
                    : endpointPolicy.getIfAvailable();
            Duration accessTokenTtl = (policy != null && policy.enabled())
                    ? policy.existingTokenRetentionWindow()
                    : properties.oauth().accessTokenTtl();
            return oauthTokens.isFamilyLive(familyId, accessTokenTtl);
        });
    }

    /** The check of the token family of a listening stream (tests give their own). */
    void useLiveFamilies(Predicate<String> check) {
        this.liveFamilies = Objects.requireNonNull(check, "check must not be null");
    }

    @Override
    public List<String> protocolVersions() {
        return List.of(ProtocolVersions.MCP_2024_11_05, ProtocolVersions.MCP_2025_03_26,
                ProtocolVersions.MCP_2025_06_18, ProtocolVersions.MCP_2025_11_25);
    }

    @Override
    public void setSessionFactory(McpStreamableServerSession.Factory sessionFactory) {
        this.sessionFactory = sessionFactory;
    }

    public RouterFunction<ServerResponse> getRouterFunction() {
        return routerFunction;
    }

    public int activeSessionCount() {
        return sessions.size();
    }

    /**
     * Whether the session has a listening stream ({@code GET /mcp}). A client opens it after its {@code initialize},
     * on its own; until it is open, {@link #notifyClients} sends nothing to the session, and only a {@code list_changed}
     * notification sent then reaches it later, when the stream opens.
     */
    public boolean hasListeningStream(String sessionId) {
        SessionEntry entry = sessionId == null ? null : sessions.get(sessionId);
        return entry != null && entry.session.hasListeningStream();
    }

    @Override
    public Mono<Void> notifyClients(String method, Object params) {
        if (sessions.isEmpty()) {
            return Mono.empty();
        }
        boolean keep = LIST_CHANGED_METHODS.contains(method);
        return Mono.fromRunnable(() -> {
            for (SessionEntry entry : sessions.values()) {
                if (entry.session.hasListeningStream()) {
                    // a stream of a family that is no longer live is released here, so it is not sent to below
                    releaseIfRevoked(entry);
                }
                // the check of the stream and the send (or keeping the notification) are one step against the opening
                // of a listening stream, which sends what is kept: a notification is either sent or kept for it
                entry.streamLock.lock();
                try {
                    if (!entry.session.hasListeningStream() || !send(entry, method, params)) {
                        if (keep) {
                            entry.missedChanges.put(method, params);
                        }
                    }
                } finally {
                    entry.streamLock.unlock();
                }
            }
        });
    }

    /** Sends the notification to the listening stream of the session and answers whether it was sent. */
    private static boolean send(SessionEntry entry, String method, Object params) {
        try {
            entry.session.sendNotification(method, params).block();
            return true;
        } catch (IllegalStateException | McpError failure) {
            LOG.debug("failed to notify session {}: {}", redactSessionId(entry.session.getId()), failure.getMessage());
            return false;
        }
    }

    /**
     * Sends the {@code list_changed} notifications that the session missed to the listening stream that was just
     * opened. Called while holding the stream lock of the session, right after the stream became the listening one; a
     * notification that cannot be sent stays kept for the next stream.
     */
    private static void sendMissedChanges(SessionEntry entry) {
        if (entry.missedChanges.isEmpty()) {
            return;
        }
        Map<String, Object> missed = new LinkedHashMap<>(entry.missedChanges);
        entry.missedChanges.clear();
        for (Map.Entry<String, Object> change : missed.entrySet()) {
            if (!send(entry, change.getKey(), change.getValue())) {
                entry.missedChanges.put(change.getKey(), change.getValue());
            }
        }
    }

    @Override
    public Mono<Void> closeGracefully() {
        return Mono.fromRunnable(() -> {
            List<SessionEntry> snapshot;
            synchronized (admissionLock) {
                closing = true;
                snapshot = new ArrayList<>(sessions.values());
                sessions.clear();
            }
            if (keepAliveScheduler != null) {
                keepAliveScheduler.shutdown();
            }
            idleSweepSubscription.dispose();
            for (SessionEntry entry : snapshot) {
                McpStreamableServerSession session = entry.session;
                try {
                    session.closeGracefully().block();
                } catch (IllegalStateException | McpError failure) {
                    LOG.debug("failed to close session {} during shutdown: {}", redactSessionId(session.getId()), failure.getMessage());
                }
            }
        });
    }

    /** Evicts expired sessions after their in-flight requests have finished. */
    public void evictIdleSessions() {
        Instant cutoff = clock.instant().minus(sessionIdleTimeout);
        List<SessionEntry> expired = new ArrayList<>();
        synchronized (admissionLock) {
            sessions.values().removeIf(entry -> {
                if (entry.inFlight == 0 && entry.lastActivity.isBefore(cutoff)) {
                    expired.add(entry);
                    return true;
                }
                return false;
            });
        }
        expired.forEach(this::closeEvictedSession);
    }

    private static PrincipalBinding resolvePrincipal(ServerRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof OAuthCallerAuthentication oauthAuth) {
            return new PrincipalBinding(oauthAuth.sessionKey(), oauthAuth.authorId(), oauthAuth.familyId());
        }
        Principal servletPrincipal = request.servletRequest().getUserPrincipal();
        if (servletPrincipal instanceof OAuthCallerAuthentication oauthPrincipal) {
            return new PrincipalBinding(oauthPrincipal.sessionKey(), oauthPrincipal.authorId(),
                    oauthPrincipal.familyId());
        }
        return new PrincipalBinding(STATIC_AGENT_PRINCIPAL, null, null);
    }

    /**
     * Closes the listening stream of the session when the OAuth token family that opened it is no longer live, and
     * answers whether it did. A stream opened with the static token has no family and stays. A failure of the check
     * closes the stream too (the client opens it again with a token that the filter checks).
     */
    private boolean releaseIfRevoked(SessionEntry entry) {
        ListeningOpening checked = entry.listening;
        if (checked == null || checked.family == null) {
            return false;
        }
        boolean live;
        try {
            live = liveFamilies.test(checked.family);
        } catch (RuntimeException failure) {
            LOG.debug("token family check failed for SSE stream of session {}: {}", redactSessionId(entry.session.getId()),
                    failure.getMessage());
            live = false;
        }
        if (live) {
            return false;
        }
        entry.streamLock.lock();
        try {
            if (entry.listening != checked) {
                // the client opened another stream meanwhile, authenticated when it opened: that one has its own check
                return false;
            }
            LOG.debug("token family of the SSE stream of session {} is no longer live; releasing stream",
                    redactSessionId(entry.session.getId()));
            entry.listening = null;
            entry.session.releaseListeningStream();
            return true;
        } finally {
            entry.streamLock.unlock();
        }
    }

    private static McpTransportContext buildTransportContext(PrincipalBinding principal) {
        if (principal.oauthAuthor() == null) {
            return McpTransportContext.EMPTY;
        }
        return McpTransportContext.create(Map.of(OAuthCallerAuthentication.TRANSPORT_AUTHOR_KEY,
                principal.oauthAuthor()));
    }

    // Called only while holding admissionLock and after the session cap is reached.
    private SessionEntry reclaimCapacity() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(sessionIdleTimeout);
        Instant pressureCutoff = now.minus(CAPACITY_IDLE_GRACE);
        SessionEntry oldest = null;
        for (SessionEntry entry : sessions.values()) {
            if (entry.inFlight == 0 && (entry.lastActivity.isBefore(cutoff)
                    || (entry.lastActivity.isBefore(pressureCutoff) && !entry.session.hasOpenStream()))
                    && (oldest == null || entry.lastActivity.isBefore(oldest.lastActivity))) {
                oldest = entry;
            }
        }
        return oldest == null ? null : sessions.remove(oldest.sessionId);
    }

    private void closeEvictedSession(SessionEntry entry) {
        LOG.debug("evicting idle MCP session {}", redactSessionId(entry.session.getId()));
        try {
            entry.session.closeGracefully().subscribe(ignored -> {
            }, err -> LOG.debug("error closing evicted MCP session {}: {}", redactSessionId(entry.session.getId()), err.getMessage()));
        } catch (RuntimeException failure) {
            LOG.debug("error initiating close of evicted MCP session {}: {}", redactSessionId(entry.session.getId()),
                    failure.getMessage());
        }
    }

    private SessionEntry acquireSession(String sessionId, String expectedPrincipalKey, boolean trackRequest,
            String method) {
        String rejectionReason;
        synchronized (admissionLock) {
            SessionEntry entry = sessions.get(sessionId);
            if (entry == null) {
                rejectionReason = "session_not_found";
            } else if (!Objects.equals(entry.principalKey, expectedPrincipalKey)) {
                rejectionReason = "session_principal_mismatch";
            } else {
                entry.lastActivity = clock.instant();
                if (trackRequest) {
                    entry.inFlight++;
                }
                return entry;
            }
        }
        LOG.info("mcp transport rejected: method={} status=404 reason={} principal={}",
                method, rejectionReason, expectedPrincipalKey);
        return null;
    }

    private static long computePerPrincipalCap(long maxSessions) {
        if (maxSessions <= 1L) {
            return 1L;
        }
        return Math.max(1L, Math.min(DEFAULT_MAX_SESSIONS_PER_PRINCIPAL, maxSessions / 2L));
    }

    private static SecretKeySpec deriveSessionMacKey(String secret) {
        String material = (secret == null || secret.isBlank()) ? "fallback-session-recovery-key" : secret;
        byte[] keyBytes = HexFormat.of().parseHex(Sha256.ofText(SESSION_MAC_DOMAIN + material).hex());
        return new SecretKeySpec(keyBytes, SESSION_MAC_ALGORITHM);
    }

    private String signRecoverableSessionId(String rawSessionId, String principalSessionKey) {
        byte[] tag = computeSessionTag(rawSessionId, principalSessionKey);
        return rawSessionId + "." + URL_ENCODER.encodeToString(tag);
    }

    private boolean verifyRecoverableSessionId(String sessionId, String principalSessionKey) {
        if (!isValidRecoverableSessionId(sessionId)) {
            return false;
        }
        int dot = sessionId.lastIndexOf('.');
        if (dot <= 0 || dot >= sessionId.length() - 1) {
            return false;
        }
        String rawId = sessionId.substring(0, dot);
        String encodedTag = sessionId.substring(dot + 1);
        byte[] presentedTag;
        try {
            presentedTag = URL_DECODER.decode(encodedTag);
        } catch (IllegalArgumentException invalidBase64) {
            return false;
        }
        if (presentedTag.length != SESSION_MAC_TAG_BYTES) {
            return false;
        }
        byte[] expectedTag = computeSessionTag(rawId, principalSessionKey);
        return MessageDigest.isEqual(expectedTag, presentedTag);
    }

    private byte[] computeSessionTag(String rawSessionId, String principalSessionKey) {
        try {
            Mac mac = Mac.getInstance(SESSION_MAC_ALGORITHM);
            mac.init(sessionMacKey);
            byte[] full = mac.doFinal((rawSessionId + "\0" + principalSessionKey).getBytes(StandardCharsets.UTF_8));
            return Arrays.copyOf(full, SESSION_MAC_TAG_BYTES);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-256 unavailable", unavailable);
        }
    }

    // Called only while holding admissionLock.
    private long countPrincipalSessions(String principalKey) {
        long active = 0L;
        for (SessionEntry entry : sessions.values()) {
            if (Objects.equals(entry.principalKey, principalKey)) {
                active++;
            }
        }
        return active + pendingByPrincipal.getOrDefault(principalKey, 0L);
    }

    // Called only while holding admissionLock.
    private void incrementPendingPrincipal(String principalKey) {
        pendingByPrincipal.merge(principalKey, 1L, Long::sum);
    }

    // Called only while holding admissionLock.
    private void decrementPendingPrincipal(String principalKey) {
        Long current = pendingByPrincipal.get(principalKey);
        if (current == null || current <= 1L) {
            pendingByPrincipal.remove(principalKey);
        } else {
            pendingByPrincipal.put(principalKey, current - 1L);
        }
    }

    // Called only while holding admissionLock when a single OAuth principal reaches maxSessionsPerPrincipal.
    private SessionEntry reclaimPrincipalCapacity(String principalKey) {
        SessionEntry oldest = null;
        for (SessionEntry entry : sessions.values()) {
            if (Objects.equals(entry.principalKey, principalKey) && entry.inFlight == 0
                    && (oldest == null || entry.lastActivity.isBefore(oldest.lastActivity))) {
                oldest = entry;
            }
        }
        return oldest == null ? null : sessions.remove(oldest.sessionId);
    }

    /**
     * Acquires an active session or, for an authenticated OAuth caller presenting a server-authenticated
     * {@code mcp-session-id} whose token family is still live, transparently re-establishes an in-memory session after
     * a server restart or idle eviction. Arbitrary or cross-principal session IDs are rejected, per-principal and
     * global admission caps apply, and concurrent requests for the same {@code mcp-session-id} share a single recovery.
     */
    private SessionEntry acquireOrRecoverSession(String sessionId, PrincipalBinding principal, boolean trackRequest,
            String method) {
        synchronized (admissionLock) {
            SessionEntry entry = sessions.get(sessionId);
            if (entry != null) {
                if (!Objects.equals(entry.principalKey, principal.sessionKey())) {
                    LOG.info("mcp transport rejected: method={} status=404 reason=session_principal_mismatch principal={}",
                            method, principal.sessionKey());
                    return null;
                }
                entry.lastActivity = clock.instant();
                if (trackRequest) {
                    entry.inFlight++;
                }
                return entry;
            }
        }
        if (principal.oauthFamily() == null || !verifyRecoverableSessionId(sessionId, principal.sessionKey())) {
            LOG.info("mcp transport rejected: method={} status=404 reason=session_not_found principal={}",
                    method, principal.sessionKey());
            return null;
        }
        McpStreamableServerSession.Factory factory = this.sessionFactory;
        if (factory == null || closing) {
            LOG.info("mcp transport rejected: method={} status=404 reason=session_not_found principal={}",
                    method, principal.sessionKey());
            return null;
        }
        boolean familyLive;
        try {
            familyLive = liveFamilies.test(principal.oauthFamily());
        } catch (RuntimeException failure) {
            LOG.debug("token family check failed during MCP session recovery: {}", failure.getMessage());
            familyLive = false;
        }
        if (!familyLive) {
            LOG.info("mcp transport rejected: method={} status=404 reason=oauth_family_not_live principal={}",
                    method, principal.sessionKey());
            return null;
        }
        CompletableFuture<SessionEntry> existingRecovery = null;
        CompletableFuture<SessionEntry> ownRecovery = null;
        boolean reservationHeld = false;
        SessionEntry evicted = null;
        try {
            synchronized (admissionLock) {
                SessionEntry existing = sessions.get(sessionId);
                if (existing != null) {
                    if (!Objects.equals(existing.principalKey, principal.sessionKey())) {
                        LOG.info("mcp transport rejected: method={} status=404 reason=session_principal_mismatch principal={}",
                                method, principal.sessionKey());
                        return null;
                    }
                    existing.lastActivity = clock.instant();
                    if (trackRequest) {
                        existing.inFlight++;
                    }
                    return existing;
                }
                if (closing) {
                    return null;
                }
                existingRecovery = inFlightRecoveries.get(sessionId);
                if (existingRecovery == null) {
                    if (countPrincipalSessions(principal.sessionKey()) >= maxSessionsPerPrincipal) {
                        evicted = reclaimPrincipalCapacity(principal.sessionKey());
                        if (evicted == null) {
                            LOG.warn("mcp transport rejected: method={} status=404 reason=session_recovery_capacity_full principal={}",
                                    method, principal.sessionKey());
                            return null;
                        }
                    } else if (sessions.size() + pendingAdmissions >= maxSessions) {
                        evicted = reclaimCapacity();
                        if (evicted == null) {
                            LOG.warn("mcp transport rejected: method={} status=404 reason=session_recovery_capacity_full principal={}",
                                    method, principal.sessionKey());
                            return null;
                        }
                    }
                    ownRecovery = new CompletableFuture<>();
                    inFlightRecoveries.put(sessionId, ownRecovery);
                    pendingAdmissions++;
                    incrementPendingPrincipal(principal.sessionKey());
                    reservationHeld = true;
                }
            }
            if (existingRecovery != null) {
                try {
                    existingRecovery.join();
                } catch (CompletionException ignored) {
                    return null;
                }
                return acquireSession(sessionId, principal.sessionKey(), trackRequest, method);
            }
            if (evicted != null) {
                closeEvictedSession(evicted);
            }
            McpSchema.InitializeRequest syntheticInit = jsonMapper.convertValue(
                    Map.of("protocolVersion", ProtocolVersions.MCP_2025_03_26,
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "recovered-oauth-client", "version", "1.0")),
                    McpSchema.InitializeRequest.class);
            McpStreamableServerSession.McpStreamableServerSessionInit init = factory.startSession(syntheticInit);
            init.initResult().block();
            McpStreamableServerSession recoveredSession = init.session();
            SessionEntry result;
            boolean closeDuplicate = false;
            synchronized (admissionLock) {
                pendingAdmissions--;
                decrementPendingPrincipal(principal.sessionKey());
                inFlightRecoveries.remove(sessionId, ownRecovery);
                reservationHeld = false;
                if (closing) {
                    closeDuplicate = true;
                    result = null;
                } else {
                    SessionEntry raced = sessions.get(sessionId);
                    if (raced != null) {
                        closeDuplicate = true;
                        if (Objects.equals(raced.principalKey, principal.sessionKey())) {
                            raced.lastActivity = clock.instant();
                            if (trackRequest) {
                                raced.inFlight++;
                            }
                            result = raced;
                        } else {
                            result = null;
                        }
                    } else {
                        SessionEntry created = new SessionEntry(sessionId, recoveredSession, principal.sessionKey(),
                                clock.instant());
                        if (trackRequest) {
                            created.inFlight++;
                        }
                        sessions.put(sessionId, created);
                        result = created;
                    }
                }
            }
            ownRecovery.complete(result);
            if (closeDuplicate) {
                closeEvictedSession(new SessionEntry(recoveredSession.getId(), recoveredSession,
                        principal.sessionKey(), clock.instant()));
            } else if (result != null) {
                LOG.info("mcp transport session recovered: method={} principal={}", method, principal.sessionKey());
            }
            return result;
        } catch (IllegalArgumentException | McpError failure) {
            LOG.debug("failed to recover MCP session for {}: {}", principal.sessionKey(), failure.getMessage());
            return null;
        } finally {
            if (reservationHeld) {
                synchronized (admissionLock) {
                    pendingAdmissions--;
                    decrementPendingPrincipal(principal.sessionKey());
                    inFlightRecoveries.remove(sessionId, ownRecovery);
                }
            }
            if (ownRecovery != null && !ownRecovery.isDone()) {
                ownRecovery.complete(null);
            }
        }
    }

    /** Returns a non-reversible short fingerprint of a session ID for diagnostic logs and exceptions. */
    static String redactSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return "<empty>";
        }
        return "sid#" + Sha256.ofText(sessionId).hex().substring(0, 8);
    }

    private static boolean isValidRecoverableSessionId(String sessionId) {
        if (sessionId == null || sessionId.isEmpty() || sessionId.length() > 128) {
            return false;
        }
        for (int i = 0; i < sessionId.length(); i++) {
            char ch = sessionId.charAt(i);
            if (ch < 0x21 || ch > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private void finishRequest(SessionEntry entry) {
        synchronized (admissionLock) {
            entry.lastActivity = clock.instant();
            entry.inFlight--;
        }
    }

    /**
     * Answers a request that fails before it is bound to a session with a JSON-RPC 2.0 error body. The {@code id} is
     * always written and is {@code null}, as JSON-RPC requires when the id of the request is unknown. The thrown error
     * object itself must never be the body: it would be written with its stack trace and class names.
     */
    private static ServerResponse jsonRpcError(HttpStatus status, int code, String message) {
        return ServerResponse.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new JsonRpcErrorBody(McpSchema.JSONRPC_VERSION, null, new JsonRpcErrorDetail(code, message)));
    }

    /** The body of {@link #jsonRpcError}: {@code {"jsonrpc":"2.0","id":null,"error":{"code":..,"message":".."}}}. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    record JsonRpcErrorBody(String jsonrpc, Object id, JsonRpcErrorDetail error) {
    }

    /** The {@code error} member of a {@link JsonRpcErrorBody}. */
    record JsonRpcErrorDetail(int code, String message) {
    }

    private ServerResponse handleGet(ServerRequest request) {
        if (closing) {
            return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }
        List<MediaType> accept = request.headers().accept();
        if (!accept.contains(MediaType.TEXT_EVENT_STREAM)) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Invalid Accept header. Expected TEXT_EVENT_STREAM");
        }
        String sessionId = request.headers().firstHeader(HttpHeaders.MCP_SESSION_ID);
        if (sessionId == null || sessionId.isBlank()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");
        }
        PrincipalBinding principal = resolvePrincipal(request);
        SessionEntry entry = acquireOrRecoverSession(sessionId, principal, false, "GET");
        if (entry == null) {
            return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        }
        McpStreamableServerSession session = entry.session;
        McpTransportContext transportContext = buildTransportContext(principal);
        return ServerResponse.sse(sseBuilder -> {
            SseSessionTransport transport = new SseSessionTransport(sessionId, sseBuilder);
            McpStreamableServerSession.McpStreamableServerSessionStream stream;
            entry.streamLock.lock();
            try {
                // the family of the stream is set with the stream, so every ping or notification checks the family of
                // the stream it is sent to
                entry.listening = new ListeningOpening(principal.oauthFamily());
                stream = session.listeningStream(transport);
                sendMissedChanges(entry);
            } finally {
                entry.streamLock.unlock();
            }
            sseBuilder.onComplete(() -> {
                transport.markClosed();
                stream.close();
            });
            sseBuilder.onTimeout(() -> {
                transport.markClosed();
                stream.close();
            });
            sseBuilder.onError(err -> {
                LOG.debug("SSE listening stream error for session {}: {}", redactSessionId(sessionId), err.getMessage());
                transport.markClosed();
                stream.close();
            });
            String lastEventId = request.headers().firstHeader(HttpHeaders.LAST_EVENT_ID);
            if (lastEventId != null && !lastEventId.isBlank()) {
                session.replay(lastEventId)
                        .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                        .toIterable()
                        .forEach(msg -> transport.sendMessage(msg).block());
            }
        }, Duration.ZERO);
    }

    private ServerResponse handlePost(ServerRequest request) {
        if (closing) {
            return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }
        List<MediaType> accept = request.headers().accept();
        if (!accept.contains(MediaType.TEXT_EVENT_STREAM) || !accept.contains(MediaType.APPLICATION_JSON)) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Invalid Accept header. Expected both application/json and text/event-stream");
        }
        McpSchema.JSONRPCMessage message;
        try {
            String body = request.body(String.class);
            message = McpSchema.deserializeJsonRpcMessage(jsonMapper, body);
        } catch (ServletException | IOException | IllegalArgumentException invalid) {
            LOG.debug("failed to deserialize MCP JSON-RPC request: {}", invalid.getMessage());
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.PARSE_ERROR, "Invalid message format");
        }
        PrincipalBinding principal = resolvePrincipal(request);
        if (message instanceof McpSchema.JSONRPCRequest req
                && McpSchema.METHOD_INITIALIZE.equals(req.method())) {
            return handleInitRequest(req, principal);
        }
        String sessionId = request.headers().firstHeader(HttpHeaders.MCP_SESSION_ID);
        if (sessionId == null || sessionId.isBlank()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");
        }
        if (message instanceof McpSchema.JSONRPCRequest req) {
            SessionEntry verified = acquireOrRecoverSession(sessionId, principal, false, "POST");
            if (verified == null) {
                return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
            }
            McpTransportContext transportContext = buildTransportContext(principal);
            return ServerResponse.sse(sseBuilder -> {
                SessionEntry active = acquireOrRecoverSession(sessionId, principal, true, "POST");
                if (active == null) {
                    sseBuilder.complete();
                    return;
                }
                SseSessionTransport transport = new SseSessionTransport(sessionId, sseBuilder);
                sseBuilder.onComplete(transport::markClosed);
                sseBuilder.onTimeout(transport::markClosed);
                sseBuilder.onError(err -> {
                    LOG.debug("SSE response stream error for session {}: {}", redactSessionId(sessionId), err.getMessage());
                    transport.markClosed();
                });
                try {
                    active.session.responseStream(transport).handle(req)
                            .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                            .block();
                } catch (McpError error) {
                    transport.sendError(req.id(), error);
                } finally {
                    try {
                        transport.close();
                    } finally {
                        finishRequest(active);
                    }
                }
            }, Duration.ZERO);
        }
        SessionEntry entry = acquireOrRecoverSession(sessionId, principal, true, "POST");
        if (entry == null) {
            return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        }
        McpStreamableServerSession session = entry.session;
        McpTransportContext transportContext = buildTransportContext(principal);
        try {
            if (message instanceof McpSchema.JSONRPCResponse response) {
                session.accept(response)
                        .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                        .block();
                return ServerResponse.accepted().build();
            }
            if (message instanceof McpSchema.JSONRPCNotification notification) {
                session.accept(notification)
                        .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                        .block();
                return ServerResponse.accepted().build();
            }
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Unknown message type");
        } finally {
            finishRequest(entry);
        }
    }

    private ServerResponse handleInitRequest(McpSchema.JSONRPCRequest req, PrincipalBinding principal) {
        McpStreamableServerSession.Factory factory = this.sessionFactory;
        if (factory == null) {
            return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Session factory not initialized");
        }
        boolean reservationHeld = false;
        try {
            McpSchema.InitializeRequest initRequest = jsonMapper.convertValue(req.params(),
                    McpSchema.InitializeRequest.class);
            SessionEntry evicted = null;
            boolean oauthCaller = principal.oauthFamily() != null;
            synchronized (admissionLock) {
                if (closing) {
                    return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
                }
                if (oauthCaller && countPrincipalSessions(principal.sessionKey()) >= maxSessionsPerPrincipal) {
                    evicted = reclaimPrincipalCapacity(principal.sessionKey());
                    if (evicted == null) {
                        return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Maximum number of concurrent sessions reached");
                    }
                } else if (sessions.size() + pendingAdmissions >= maxSessions) {
                    evicted = reclaimCapacity();
                    if (evicted == null) {
                        return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Maximum number of concurrent sessions reached");
                    }
                }
                pendingAdmissions++;
                if (oauthCaller) {
                    incrementPendingPrincipal(principal.sessionKey());
                }
                reservationHeld = true;
            }
            if (evicted != null) {
                closeEvictedSession(evicted);
            }
            McpStreamableServerSession.McpStreamableServerSessionInit init = factory.startSession(initRequest);
            McpSchema.InitializeResult result = init.initResult().block();
            McpStreamableServerSession session = init.session();
            String issuedSessionId = oauthCaller
                    ? signRecoverableSessionId(session.getId(), principal.sessionKey())
                    : session.getId();
            boolean shuttingDown;
            synchronized (admissionLock) {
                shuttingDown = closing;
                if (!shuttingDown) {
                    sessions.put(issuedSessionId,
                            new SessionEntry(issuedSessionId, session, principal.sessionKey(), clock.instant()));
                }
                pendingAdmissions--;
                if (oauthCaller) {
                    decrementPendingPrincipal(principal.sessionKey());
                }
                reservationHeld = false;
            }
            if (shuttingDown) {
                session.closeGracefully().block();
                return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
            }
            McpSchema.JSONRPCResponse response = new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, req.id(),
                    result, null);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.MCP_SESSION_ID, issuedSessionId)
                    .body(response);
        } catch (IllegalArgumentException | McpError failure) {
            LOG.debug("failed to initialize MCP session: {}", failure.getMessage());
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_PARAMS, "Failed to initialize session");
        } finally {
            if (reservationHeld) {
                synchronized (admissionLock) {
                    pendingAdmissions--;
                    if (principal.oauthFamily() != null) {
                        decrementPendingPrincipal(principal.sessionKey());
                    }
                }
            }
        }
    }

    private ServerResponse handleDelete(ServerRequest request) {
        if (closing) {
            return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }
        if (disallowDelete) {
            return ServerResponse.status(HttpStatus.METHOD_NOT_ALLOWED).build();
        }
        String sessionId = request.headers().firstHeader(HttpHeaders.MCP_SESSION_ID);
        if (sessionId == null || sessionId.isBlank()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");
        }
        PrincipalBinding principal = resolvePrincipal(request);
        SessionEntry entry;
        String rejectionReason = null;
        synchronized (admissionLock) {
            SessionEntry existing = sessions.get(sessionId);
            if (existing == null) {
                entry = null;
                rejectionReason = "session_not_found";
            } else if (!Objects.equals(existing.principalKey, principal.sessionKey())) {
                entry = null;
                rejectionReason = "session_principal_mismatch";
            } else {
                entry = sessions.remove(sessionId);
            }
        }
        if (entry == null) {
            LOG.info("mcp transport rejected: method=DELETE status=404 reason={} principal={}",
                    rejectionReason, principal.sessionKey());
            return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        }
        McpTransportContext transportContext = buildTransportContext(principal);
        entry.session.delete()
                .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                .block();
        return ServerResponse.ok().build();
    }

    /**
     * One opening of a listening stream and the OAuth token family that opened it ({@code null}: the static token). A new
     * object for every opening, so a family check knows whether the stream it checked is still the listening one.
     */
    private static final class ListeningOpening {

        private final String family;

        ListeningOpening(String family) {
            this.family = family;
        }
    }

    private static final class SessionEntry {

        private final String sessionId;
        private final McpStreamableServerSession session;
        private final String principalKey;
        /** The opening of the current listening stream, with the token family that opened it. */
        private volatile ListeningOpening listening;
        /** Orders the opening of a listening stream against notifications and the release of the stream. */
        private final ReentrantLock streamLock = new ReentrantLock();
        /** The {@code list_changed} notifications that the session missed, by method, with their latest params. */
        private final Map<String, Object> missedChanges = new LinkedHashMap<>();
        private Instant lastActivity;
        private int inFlight;

        SessionEntry(String sessionId, McpStreamableServerSession session, String principalKey, Instant lastActivity) {
            this.sessionId = sessionId;
            this.session = session;
            this.principalKey = principalKey;
            this.lastActivity = lastActivity;
        }
    }

    private final class SseSessionTransport implements McpStreamableServerTransport {

        private final String sessionId;
        private final ServerResponse.SseBuilder sseBuilder;
        private final ReentrantLock lock = new ReentrantLock();
        private volatile boolean closed;

        SseSessionTransport(String sessionId, ServerResponse.SseBuilder sseBuilder) {
            this.sessionId = sessionId;
            this.sseBuilder = sseBuilder;
        }

        @Override
        public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
            return sendMessage(message, null);
        }

        @Override
        public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message, String messageId) {
            return Mono.fromRunnable(() -> {
                if (closed) {
                    throw new IllegalStateException("SSE stream already closed for session " + redactSessionId(sessionId));
                }
                lock.lock();
                try {
                    if (closed) {
                        throw new IllegalStateException("SSE stream already closed for session " + redactSessionId(sessionId));
                    }
                    String json = jsonMapper.writeValueAsString(message);
                    if (messageId != null) {
                        sseBuilder.id(messageId).event(MESSAGE_EVENT_TYPE).data(json);
                    } else {
                        sseBuilder.event(MESSAGE_EVENT_TYPE).data(json);
                    }
                } catch (IOException writeFailure) {
                    closed = true;
                    throw new IllegalStateException("Failed to write SSE event for session " + redactSessionId(sessionId), writeFailure);
                } finally {
                    lock.unlock();
                }
            });
        }

        void sendError(Object rpcId, McpError error) {
            McpSchema.JSONRPCResponse.JSONRPCError rpcError = error.getJsonRpcError() != null
                    ? error.getJsonRpcError()
                    : new McpSchema.JSONRPCResponse.JSONRPCError(McpSchema.ErrorCodes.INTERNAL_ERROR,
                            "Internal error", null);
            McpSchema.JSONRPCResponse response = new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, rpcId,
                    null, rpcError);
            try {
                sendMessage(response).block();
            } catch (IllegalStateException ignoredClosed) {
                LOG.debug("could not send MCP error frame to closed SSE stream {}", redactSessionId(sessionId), ignoredClosed);
            }
        }

        @Override
        public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
            return jsonMapper.convertValue(data, typeRef);
        }

        @Override
        public Mono<Void> closeGracefully() {
            return Mono.fromRunnable(this::close);
        }

        @Override
        public void close() {
            lock.lock();
            try {
                if (!closed) {
                    closed = true;
                    sseBuilder.complete();
                }
            } finally {
                lock.unlock();
            }
        }

        void markClosed() {
            closed = true;
        }
    }
}
