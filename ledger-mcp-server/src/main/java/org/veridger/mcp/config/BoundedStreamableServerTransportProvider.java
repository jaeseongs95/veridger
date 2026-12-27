// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.io.IOException;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSession;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.ProtocolVersions;
import io.modelcontextprotocol.util.KeepAliveScheduler;
import jakarta.servlet.ServletException;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerStdioDisabledCondition;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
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
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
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
 * <li>A session whose listening stream is not open yet, or is gone, cannot receive a {@code list_changed} notification.
 * The notification is kept and sent when the session opens its next listening stream. The lists of the client therefore
 * never stay stale until a later change.</li>
 * <li>A listening stream has no end of its own, so the graceful shutdown of the web server would wait for it until its
 * time limit. The provider therefore stops first and ends the listening streams; calls that run already finish.</li>
 * </ul>
 *
 * <p>The sessions and their admission are kept by {@link McpSessions}, the session IDs that outlive a session are signed and
 * checked by {@link RecoverableSessionIds}, and {@link SseSessionTransport} writes one event stream.
 */
@Component
@Conditional({McpServerStdioDisabledCondition.class, McpServerAutoConfiguration.EnabledStreamableServerCondition.class})
@Slf4j
public final class BoundedStreamableServerTransportProvider implements McpStreamableServerTransportProvider, SmartLifecycle {

    public static final String MESSAGE_EVENT_TYPE = "message";

    private static final String STATIC_AGENT_PRINCIPAL = "static:agent";
    private static final Duration MIN_SWEEP_INTERVAL = Duration.ofMillis(50);
    private static final Duration MAX_SWEEP_INTERVAL = Duration.ofMinutes(1);
    /**
     * The notifications that say a list of the server changed. Each is a state (the list is no longer what the client
     * listed), not an event, so one that a session missed is kept, at most once per method, and sent on its next
     * listening stream.
     */
    private static final Set<String> LIST_CHANGED_METHODS = Set.of(McpSchema.METHOD_NOTIFICATION_TOOLS_LIST_CHANGED,
            McpSchema.METHOD_NOTIFICATION_RESOURCES_LIST_CHANGED, McpSchema.METHOD_NOTIFICATION_PROMPTS_LIST_CHANGED);

    private record PrincipalBinding(String sessionKey, @Nullable AuthorId oauthAuthor, @Nullable String oauthFamily) {
    }

    /** A listening stream that a round of the liveness check asks about, as it was when the round began. */
    private record CheckedStream(McpSessionEntry entry, McpSessionEntry.ListeningOpening opening, String family) {
    }

    private final McpJsonMapper jsonMapper;
    private final boolean disallowDelete;
    private final OAuthTokenService oauthTokens;
    private final OAuthEndpointPolicy endpointPolicy;
    private final McpSessions sessions;
    private final RecoverableSessionIds sessionIds;
    private final RouterFunction<ServerResponse> routerFunction;
    private volatile McpStreamableServerSession.@Nullable Factory sessionFactory;
    private volatile boolean running;
    private final @Nullable KeepAliveScheduler keepAliveScheduler;
    private final Disposable idleSweepSubscription;

    /**
     * @param oauthTokens    the OAuth token service: the family of an OAuth listening stream and of a session that is
     *                       recovered is checked with it
     * @param endpointPolicy the OAuth policy: with OAuth {@code OFF} (in the settings or at runtime) no OAuth family is
     *                       live, otherwise a family is live for the lifetime of its existing tokens
     */
    public BoundedStreamableServerTransportProvider(@Qualifier("mcpServerJsonMapper") JsonMapper jsonMapper,
            McpServerStreamableHttpProperties streamableProperties, LedgerMcpProperties mcpProperties,
            OAuthTokenService oauthTokens, OAuthEndpointPolicy endpointPolicy, McpSessions sessions,
            RecoverableSessionIds sessionIds) {
        this.jsonMapper = new JacksonMcpJsonMapper(jsonMapper);
        this.sessions = sessions;
        this.sessionIds = sessionIds;
        this.oauthTokens = oauthTokens;
        this.endpointPolicy = endpointPolicy;
        String mcpEndpoint = streamableProperties.getMcpEndpoint();
        this.disallowDelete = streamableProperties.isDisallowDelete();
        Duration keepAliveInterval = McpTransportConfiguration.resolveKeepAlive(
                streamableProperties.getKeepAliveInterval(), mcpProperties);
        Duration sessionIdleTimeout = mcpProperties.sessionIdleTimeout();
        this.routerFunction = RouterFunctions.route()
                .GET(mcpEndpoint, this::handleGet)
                .POST(mcpEndpoint, this::handlePost)
                .DELETE(mcpEndpoint, this::handleDelete)
                .build();
        if (keepAliveInterval != null) {
            this.keepAliveScheduler = KeepAliveScheduler
                    .builder(() -> {
                        if (sessions.isClosing()) {
                            return Flux.empty();
                        }
                        // only the streams that this round checked: one that opens during the check waits for the next round
                        return Flux.fromIterable(releaseRevokedStreams())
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
                .subscribe(ignored -> runIdleSweep(),
                        err -> LOG.warn("idle MCP session sweep stream terminated unexpectedly: {}",
                                err.getMessage(), err));
    }

    private void runIdleSweep() {
        try {
            evictIdleSessions();
            if (keepAliveScheduler == null) {
                // no ping checks the token family of a silent stream, so the sweep does
                releaseRevokedStreams();
            }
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
     * Asks the database whether the OAuth token family of a session to recover is still live; the families of the listening
     * streams are asked together ({@link #releaseRevokedStreams}).
     *
     * <p>A family stops being live when it expires, or when it or its client is revoked. It also stops when its last access
     * token has expired and no unused refresh token is left. The stream of such a family is closed and receives nothing
     * more. With OAuth {@code OFF} no family is live.
     */
    private boolean isFamilyLive(String familyId) {
        if (endpointPolicy.effectiveState() == OAuthOperationalState.OFF) {
            return false;
        }
        return oauthTokens.isFamilyLive(familyId, endpointPolicy.existingTokenRetentionWindow());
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
    public boolean hasListeningStream(@Nullable String sessionId) {
        McpSessionEntry entry = sessionId == null ? null : sessions.find(sessionId);
        return entry != null && entry.session.hasListeningStream();
    }

    @Override
    public Mono<Void> notifyClients(String method, @Nullable Object params) {
        if (sessions.isEmpty()) {
            return Mono.empty();
        }
        boolean keep = LIST_CHANGED_METHODS.contains(method);
        return Mono.fromRunnable(() -> {
            // a stream of a family that is no longer live is released here, so it is not sent to below
            releaseRevokedStreams();
            for (McpSessionEntry entry : sessions.all()) {
                // Under the lock no listening stream opens between the check and the sending (or keeping). An opening
                // stream sends what was kept, so every notification is either sent now or kept for that stream.
                entry.streamLock.lock();
                try {
                    if (!entry.session.hasListeningStream() || sendFailed(entry, method, params)) {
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

    /** Sends the notification to the listening stream of the session and answers whether sending failed. */
    private static boolean sendFailed(McpSessionEntry entry, String method, @Nullable Object params) {
        try {
            entry.session.sendNotification(method, params).block();
            return false;
        } catch (IllegalStateException | McpError failure) {
            LOG.debug("failed to notify session {}: {}", redactSessionId(entry.session.getId()), failure.getMessage());
            return true;
        }
    }

    /**
     * Sends the {@code list_changed} notifications that the session missed to the listening stream that was just
     * opened. Called while holding the stream lock of the session, right after the stream became the listening one; a
     * notification that cannot be sent stays kept for the next stream.
     */
    private static void sendMissedChanges(McpSessionEntry entry) {
        if (entry.missedChanges.isEmpty()) {
            return;
        }
        Map<String, @Nullable Object> missed = new LinkedHashMap<>(entry.missedChanges);
        entry.missedChanges.clear();
        for (Map.Entry<String, @Nullable Object> change : missed.entrySet()) {
            if (sendFailed(entry, change.getKey(), change.getValue())) {
                entry.missedChanges.put(change.getKey(), change.getValue());
            }
        }
    }

    @Override
    public void start() {
        sessions.open();
        running = true;
    }

    /** Refuses new requests and ends the listening streams. A call that runs keeps its session and its answer. */
    @Override
    public void stop() {
        sessions.refuseNew();
        for (McpSessionEntry entry : sessions.all()) {
            entry.streamLock.lock();
            try {
                entry.listening = null;
                entry.session.releaseListeningStream();
            } finally {
                entry.streamLock.unlock();
            }
        }
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Stops before the web server begins its graceful shutdown: the highest phase stops first. */
    @Override
    public int getPhase() {
        return WebServerApplicationContext.GRACEFUL_SHUTDOWN_PHASE + 1;
    }

    /** Not paused with a context that is only unused for a while: its clients stay connected, as the web server does. */
    @Override
    public boolean isPauseable() {
        return false;
    }

    @Override
    public Mono<Void> closeGracefully() {
        return Mono.defer(() -> {
            List<McpSessionEntry> snapshot = sessions.closeAll();
            if (keepAliveScheduler != null) {
                keepAliveScheduler.shutdown();
            }
            idleSweepSubscription.dispose();
            return Flux.fromIterable(snapshot)
                    .concatMap(entry -> closeAtShutdown(entry.session))
                    .then();
        });
    }

    /** Closes the session; one that is broken already is logged and does not keep the others from being closed. */
    private static Mono<Void> closeAtShutdown(McpStreamableServerSession session) {
        return Mono.defer(session::closeGracefully)
                .onErrorResume(failure -> failure instanceof IllegalStateException || failure instanceof McpError,
                        failure -> {
                            LOG.debug("failed to close session {} during shutdown: {}", redactSessionId(session.getId()),
                                    failure.getMessage());
                            return Mono.empty();
                        });
    }

    /** Evicts expired sessions after their in-flight requests have finished. */
    public void evictIdleSessions() {
        sessions.removeExpired().forEach(entry -> closeEvictedSession(entry.session));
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
     * Closes the listening streams whose OAuth token family is no longer live, and returns the sessions whose listening
     * stream stays. It runs before every notification and every round of keep-alive pings (with the pings off, at every
     * idle sweep) and asks the database about the families of all streams at once. A stream opened with the static token
     * has no family and stays. A failure of the check closes the streams that it asked about (a client opens its stream
     * again with a token that the filter checks). A stream that opens while the check runs is not among the returned ones.
     */
    private List<McpSessionEntry> releaseRevokedStreams() {
        List<McpSessionEntry> staying = new ArrayList<>();
        List<CheckedStream> checked = new ArrayList<>();
        Set<String> families = new LinkedHashSet<>();
        for (McpSessionEntry entry : sessions.all()) {
            // the stream is looked at before its opening, which is written before the stream is attached
            if (!entry.session.hasListeningStream()) {
                continue;
            }
            McpSessionEntry.ListeningOpening opening = entry.listening;
            String family = opening == null ? null : opening.family();
            if (family == null) {
                staying.add(entry);
            } else {
                checked.add(new CheckedStream(entry, opening, family));
                families.add(family);
            }
        }
        if (checked.isEmpty()) {
            return staying;
        }
        Set<String> live = liveOf(families);
        for (CheckedStream stream : checked) {
            if (live.contains(stream.family()) || !release(stream)) {
                staying.add(stream.entry());
            }
        }
        return staying;
    }

    /** The families that are live: none with OAuth {@code OFF}, and none when the check fails. */
    private Set<String> liveOf(Set<String> families) {
        if (endpointPolicy.effectiveState() == OAuthOperationalState.OFF) {
            return Set.of();
        }
        try {
            return oauthTokens.liveFamilies(families, endpointPolicy.existingTokenRetentionWindow());
        } catch (RuntimeException failure) {
            LOG.debug("token family check failed for SSE streams of {} families: {}", families.size(), failure.getMessage());
            return Set.of();
        }
    }

    /** Releases the stream unless another one was opened since it was checked, and answers whether it released it. */
    private boolean release(CheckedStream stream) {
        McpSessionEntry entry = stream.entry();
        entry.streamLock.lock();
        try {
            if (!Objects.equals(stream.opening(), entry.listening)) {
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
        AuthorId oauthAuthor = principal.oauthAuthor();
        if (oauthAuthor == null) {
            return McpTransportContext.EMPTY;
        }
        return McpTransportContext.create(Map.of(OAuthCallerAuthentication.TRANSPORT_AUTHOR_KEY,
                oauthAuthor));
    }

    private void closeEvictedSession(McpStreamableServerSession session) {
        LOG.debug("evicting idle MCP session {}", redactSessionId(session.getId()));
        try {
            session.closeGracefully()
                    .doOnError(err -> LOG.debug("error closing evicted MCP session {}: {}",
                            redactSessionId(session.getId()), err.getMessage()))
                    .onErrorComplete()
                    .subscribe();
        } catch (RuntimeException failure) {
            LOG.debug("error initiating close of evicted MCP session {}: {}", redactSessionId(session.getId()),
                    failure.getMessage());
        }
    }

    private @Nullable McpSessionEntry acquireSession(String sessionId, String expectedPrincipalKey, boolean trackRequest,
            String method) {
        return accepted(sessions.acquire(sessionId, expectedPrincipalKey, trackRequest), expectedPrincipalKey, method);
    }

    /** The session that was asked for, or null with the reason of the refusal in the log. */
    private static @Nullable McpSessionEntry accepted(McpSessions.Acquired acquired, String principalKey, String method) {
        McpSessions.Rejection rejection = acquired.rejection();
        if (rejection != null) {
            LOG.info("mcp transport rejected: method={} status=404 reason={} principal={}",
                    method, rejection.reason(), principalKey);
        }
        return acquired.entry();
    }

    /**
     * Acquires an active session or, for an authenticated OAuth caller presenting a server-authenticated
     * {@code mcp-session-id} whose token family is still live, transparently re-establishes an in-memory session after
     * a server restart or idle eviction. Arbitrary or cross-principal session IDs are rejected, the global
     * admission cap applies, and concurrent requests for the same {@code mcp-session-id} share a single recovery.
     */
    private @Nullable McpSessionEntry acquireOrRecoverSession(String sessionId, PrincipalBinding principal,
            boolean trackRequest, String method) {
        McpSessions.Acquired known = sessions.acquire(sessionId, principal.sessionKey(), trackRequest);
        if (known.rejection() != McpSessions.Rejection.SESSION_NOT_FOUND) {
            return accepted(known, principal.sessionKey(), method);
        }
        String oauthFamily = principal.oauthFamily();
        if (oauthFamily == null || !sessionIds.verify(sessionId, principal.sessionKey())) {
            LOG.info("mcp transport rejected: method={} status=404 reason=session_not_found principal={}",
                    method, principal.sessionKey());
            return null;
        }
        McpStreamableServerSession.Factory factory = this.sessionFactory;
        if (factory == null || sessions.isClosing()) {
            LOG.info("mcp transport rejected: method={} status=404 reason=session_not_found principal={}",
                    method, principal.sessionKey());
            return null;
        }
        boolean familyLive;
        try {
            familyLive = isFamilyLive(oauthFamily);
        } catch (RuntimeException failure) {
            LOG.debug("token family check failed during MCP session recovery: {}", failure.getMessage());
            familyLive = false;
        }
        if (!familyLive) {
            LOG.info("mcp transport rejected: method={} status=404 reason=oauth_family_not_live principal={}",
                    method, principal.sessionKey());
            return null;
        }
        McpSessions.Claim.Own own;
        switch (sessions.claimRecovery(sessionId, principal.sessionKey(), trackRequest)) {
            case McpSessions.Claim.Present(var acquired) -> {
                return accepted(acquired, principal.sessionKey(), method);
            }
            case McpSessions.Claim.Closing _ -> {
                return null;
            }
            case McpSessions.Claim.Full _ -> {
                LOG.warn("mcp transport rejected: method={} status=404 reason=session_recovery_capacity_full principal={}",
                        method, principal.sessionKey());
                return null;
            }
            case McpSessions.Claim.Join(var existingRecovery) -> {
                existingRecovery.join();
                return acquireSession(sessionId, principal.sessionKey(), trackRequest, method);
            }
            case McpSessions.Claim.Own claimed -> own = claimed;
        }
        return recover(own, factory, sessionId, principal, trackRequest, method);
    }

    /**
     * Re-establishes the session whose recovery this request holds: it completes the recovery for the requests that wait on
     * it, or abandons the place it holds when it fails.
     */
    private @Nullable McpSessionEntry recover(McpSessions.Claim.Own own, McpStreamableServerSession.Factory factory,
            String sessionId, PrincipalBinding principal, boolean trackRequest, String method) {
        CompletableFuture<@Nullable McpSessionEntry> ownRecovery = own.recovery();
        boolean reservationHeld = true;
        try {
            McpSessionEntry freed = own.evicted();
            if (freed != null) {
                closeEvictedSession(freed.session);
            }
            McpSchema.InitializeRequest syntheticInit = jsonMapper.convertValue(
                    Map.of("protocolVersion", ProtocolVersions.MCP_2025_03_26,
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "recovered-oauth-client", "version", "1.0")),
                    McpSchema.InitializeRequest.class);
            McpStreamableServerSession.McpStreamableServerSessionInit init = factory.startSession(syntheticInit);
            init.initResult().block();
            McpStreamableServerSession recoveredSession = init.session();
            McpSessionEntry result = sessions.completeRecovery(sessionId, ownRecovery, recoveredSession,
                    principal.sessionKey(), trackRequest);
            reservationHeld = false;
            ownRecovery.complete(result);
            if (result == null) {
                closeEvictedSession(recoveredSession);
            } else {
                LOG.info("mcp transport session recovered: method={} principal={}", method, principal.sessionKey());
            }
            return result;
        } catch (IllegalArgumentException | McpError failure) {
            LOG.debug("failed to recover MCP session for {}: {}", principal.sessionKey(), failure.getMessage());
            return null;
        } finally {
            if (reservationHeld) {
                sessions.abandonRecovery(sessionId, ownRecovery);
            }
            if (!ownRecovery.isDone()) {
                ownRecovery.complete(null);
            }
        }
    }

    /** Returns a non-reversible short fingerprint of a session ID for diagnostic logs and exceptions. */
    static String redactSessionId(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return "<empty>";
        }
        return "sid#" + Sha256.ofText(sessionId).hex().substring(0, 8);
    }

    /**
     * Answers a request that fails before it is bound to a session with a JSON-RPC 2.0 error body. The {@code id} is
     * always written and is {@code null}, as JSON-RPC requires when the id of the request is unknown. The thrown error
     * object itself must never be the body: it would be written with its stack trace and class names.
     */
    private static ServerResponse jsonRpcError(HttpStatus status, int code, String message) {
        Map<String, @Nullable Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", McpSchema.JSONRPC_VERSION);
        body.put("id", null);
        body.put("error", new JsonRpcErrorDetail(code, message));
        return ServerResponse.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    /** The {@code error} member of the body of {@link #jsonRpcError}. */
    record JsonRpcErrorDetail(int code, String message) {
    }

    /** Whether the {@code Accept} header does not list the type, whatever parameters it carries there, or excludes it by {@code q=0}. */
    private static boolean refuses(ServerRequest request, MediaType type) {
        return request.headers().accept().stream()
                .noneMatch(listed -> listed.equalsTypeAndSubtype(type) && listed.getQualityValue() > 0);
    }

    private ServerResponse handleGet(ServerRequest request) {
        if (sessions.isClosing()) {
            return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }
        if (refuses(request, MediaType.TEXT_EVENT_STREAM)) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Invalid Accept header. Expected TEXT_EVENT_STREAM");
        }
        String sessionId = request.headers().firstHeader(HttpHeaders.MCP_SESSION_ID);
        if (sessionId == null || sessionId.isBlank()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");
        }
        PrincipalBinding principal = resolvePrincipal(request);
        McpSessionEntry entry = acquireOrRecoverSession(sessionId, principal, false, "GET");
        if (entry == null) {
            return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        }
        McpStreamableServerSession session = entry.session;
        McpTransportContext transportContext = buildTransportContext(principal);
        return ServerResponse.sse(sseBuilder -> {
            SseSessionTransport transport = new SseSessionTransport(jsonMapper, sessionId, sseBuilder);
            McpStreamableServerSession.McpStreamableServerSessionStream stream;
            entry.streamLock.lock();
            try {
                if (sessions.isClosing()) {
                    // the streams were ended while this one was opening
                    transport.close();
                    return;
                }
                // the family of the stream is set with the stream, so every ping or notification checks the family of
                // the stream it is sent to
                entry.listening = new McpSessionEntry.ListeningOpening(++entry.openings, principal.oauthFamily());
                stream = session.listeningStream(transport);
                if (!sessions.isRegistered(entry)) {
                    // The session was deleted or evicted while this stream opened, and closing the session may have come too
                    // early to end the stream. Asked after the stream is attached: a session that goes later ends it itself.
                    stream.close();
                    return;
                }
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
        if (sessions.isClosing()) {
            return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }
        if (refuses(request, MediaType.TEXT_EVENT_STREAM) || refuses(request, MediaType.APPLICATION_JSON)) {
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
            // A session that is not there is answered with 404 before the stream begins. The call takes its hold on the session
            // when the stream begins, so a stream that never begins holds nothing.
            if (acquireOrRecoverSession(sessionId, principal, false, "POST") == null) {
                return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
            }
            McpTransportContext transportContext = buildTransportContext(principal);
            return ServerResponse.sse(sseBuilder -> {
                SseSessionTransport transport = new SseSessionTransport(jsonMapper, sessionId, sseBuilder);
                McpSessionEntry active = acquireOrRecoverSession(sessionId, principal, true, "POST");
                if (active == null) {
                    // the session went between the two: the request still gets its answer, on the stream that has begun
                    transport.sendError(req.id(), McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
                            .message("Session not found").build());
                    transport.close();
                    return;
                }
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
                        sessions.finishRequest(active);
                    }
                }
            }, Duration.ZERO);
        }
        McpSessionEntry entry = acquireOrRecoverSession(sessionId, principal, true, "POST");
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
            sessions.finishRequest(entry);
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
            boolean oauthCaller = principal.oauthFamily() != null;
            McpSessions.Admission admission = sessions.admit();
            if (admission.outcome() == McpSessions.Outcome.CLOSING) {
                return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
            }
            if (admission.outcome() == McpSessions.Outcome.FULL) {
                return jsonRpcError(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Maximum number of concurrent sessions reached");
            }
            reservationHeld = true;
            McpSessionEntry evicted = admission.evicted();
            if (evicted != null) {
                closeEvictedSession(evicted.session);
            }
            McpStreamableServerSession.McpStreamableServerSessionInit init = factory.startSession(initRequest);
            McpSchema.InitializeResult result = init.initResult().block();
            McpStreamableServerSession session = init.session();
            String issuedSessionId = oauthCaller
                    ? sessionIds.sign(session.getId(), principal.sessionKey())
                    : session.getId();
            boolean registered = sessions.register(issuedSessionId, session, principal.sessionKey());
            reservationHeld = false;
            if (!registered) {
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
                sessions.cancelAdmission();
            }
        }
    }

    private ServerResponse handleDelete(ServerRequest request) {
        if (sessions.isClosing()) {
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
        McpSessions.Acquired removed = sessions.remove(sessionId, principal.sessionKey());
        McpSessionEntry entry = removed.entry();
        if (entry == null) {
            McpSessions.Rejection rejection = Objects.requireNonNull(removed.rejection());
            LOG.info("mcp transport rejected: method=DELETE status=404 reason={} principal={}",
                    rejection.reason(), principal.sessionKey());
            return jsonRpcError(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        }
        McpTransportContext transportContext = buildTransportContext(principal);
        entry.session.delete()
                .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                .block();
        return ServerResponse.ok().build();
    }
}
