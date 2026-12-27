// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerStdioDisabledCondition;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * The sessions of the Streamable HTTP transport and who may have one. Admission is atomic under one lock: the sessions and the
 * ones that are being made never exceed {@code maxSessions}, a session with a request in flight is never evicted, and a server
 * that is shutting down takes no new session. Closing the sessions that leave is up to the caller, outside the lock.
 */
@Component
@Conditional({McpServerStdioDisabledCondition.class, McpServerAutoConfiguration.EnabledStreamableServerCondition.class})
public final class McpSessions {

    private static final Duration CAPACITY_IDLE_GRACE = Duration.ofMinutes(1);

    /** Why a session is not given to the caller, with the reason code of the log. */
    enum Rejection {
        SESSION_NOT_FOUND("session_not_found"),
        PRINCIPAL_MISMATCH("session_principal_mismatch");

        private final String reason;

        Rejection(String reason) {
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }

    /** The session that was asked for, or why it is not given. */
    record Acquired(@Nullable McpSessionEntry entry, @Nullable Rejection rejection) {

        static Acquired of(McpSessionEntry entry) {
            return new Acquired(entry, null);
        }

        static Acquired refused(Rejection rejection) {
            return new Acquired(null, rejection);
        }
    }

    /** Whether there is room for a new session. */
    enum Outcome {
        ADMITTED,
        CLOSING,
        FULL
    }

    /** The answer to a new session; an admitted one holds its place until it is registered or cancelled. */
    record Admission(Outcome outcome, @Nullable McpSessionEntry evicted) {
    }

    /** What a request that wants to recover a session is to do. */
    sealed interface Claim {

        /** The session is there now. */
        record Present(Acquired acquired) implements Claim {
        }

        /** The server is shutting down. */
        record Closing() implements Claim {
        }

        /** There is no room for the session. */
        record Full() implements Claim {
        }

        /** Another request recovers the session: wait for it. */
        record Join(CompletableFuture<@Nullable McpSessionEntry> recovery) implements Claim {
        }

        /** This request recovers the session and holds its place until it is completed or abandoned. */
        record Own(CompletableFuture<@Nullable McpSessionEntry> recovery, @Nullable McpSessionEntry evicted) implements Claim {
        }
    }

    private final Duration sessionIdleTimeout;
    private final long maxSessions;
    private final Clock clock;
    private final ConcurrentHashMap<String, McpSessionEntry> sessions = new ConcurrentHashMap<>();
    private final Object admissionLock = new Object();
    private long pendingAdmissions;
    private final Map<String, CompletableFuture<@Nullable McpSessionEntry>> inFlightRecoveries = new HashMap<>();
    private volatile boolean closing;

    public McpSessions(LedgerMcpProperties mcpProperties, Clock clock) {
        if (mcpProperties.maxSessions() < 1L) {
            throw new IllegalArgumentException("maxSessions must be positive");
        }
        this.maxSessions = mcpProperties.maxSessions();
        this.sessionIdleTimeout = mcpProperties.sessionIdleTimeout();
        this.clock = clock;
    }

    boolean isClosing() {
        return closing;
    }

    void open() {
        closing = false;
    }

    /** From now on no new session is taken; the sessions that are there stay. */
    void refuseNew() {
        synchronized (admissionLock) {
            closing = true;
        }
    }

    /** Takes no new session and gives up all of them. */
    List<McpSessionEntry> closeAll() {
        synchronized (admissionLock) {
            closing = true;
            List<McpSessionEntry> all = new ArrayList<>(sessions.values());
            sessions.clear();
            return all;
        }
    }

    boolean isEmpty() {
        return sessions.isEmpty();
    }

    int size() {
        return sessions.size();
    }

    /** The sessions as they are now and as they change. */
    Collection<McpSessionEntry> all() {
        return sessions.values();
    }

    @Nullable McpSessionEntry find(String sessionId) {
        return sessions.get(sessionId);
    }

    /** Whether the session still belongs to the server: it was not deleted, evicted or closed. */
    boolean isRegistered(McpSessionEntry entry) {
        synchronized (admissionLock) {
            return Objects.equals(sessions.get(entry.sessionId), entry);
        }
    }

    /** The session of the caller, marked as used; with {@code trackRequest} it is held until {@link #finishRequest}. */
    Acquired acquire(String sessionId, String principalKey, boolean trackRequest) {
        synchronized (admissionLock) {
            McpSessionEntry entry = sessions.get(sessionId);
            if (entry == null) {
                return Acquired.refused(Rejection.SESSION_NOT_FOUND);
            }
            if (!Objects.equals(entry.principalKey, principalKey)) {
                return Acquired.refused(Rejection.PRINCIPAL_MISMATCH);
            }
            entry.lastActivity = clock.instant();
            if (trackRequest) {
                entry.inFlight++;
            }
            return Acquired.of(entry);
        }
    }

    void finishRequest(McpSessionEntry entry) {
        synchronized (admissionLock) {
            entry.lastActivity = clock.instant();
            entry.inFlight--;
        }
    }

    /** Takes the session of the caller away from the server. */
    Acquired remove(String sessionId, String principalKey) {
        synchronized (admissionLock) {
            McpSessionEntry existing = sessions.get(sessionId);
            if (existing == null) {
                return Acquired.refused(Rejection.SESSION_NOT_FOUND);
            }
            if (!Objects.equals(existing.principalKey, principalKey)) {
                return Acquired.refused(Rejection.PRINCIPAL_MISMATCH);
            }
            sessions.remove(sessionId);
            return Acquired.of(existing);
        }
    }

    /** Takes away the sessions that were idle for too long and have no request in flight. */
    List<McpSessionEntry> removeExpired() {
        Instant cutoff = clock.instant().minus(sessionIdleTimeout);
        List<McpSessionEntry> expired = new ArrayList<>();
        synchronized (admissionLock) {
            sessions.values().removeIf(entry -> {
                if (entry.inFlight == 0 && entry.lastActivity.isBefore(cutoff)) {
                    expired.add(entry);
                    return true;
                }
                return false;
            });
        }
        return expired;
    }

    /** Holds a place for a new session, making room when the server is full. */
    Admission admit() {
        synchronized (admissionLock) {
            if (closing) {
                return new Admission(Outcome.CLOSING, null);
            }
            McpSessionEntry evicted = null;
            if (sessions.size() + pendingAdmissions >= maxSessions) {
                evicted = reclaimCapacity();
                if (evicted == null) {
                    return new Admission(Outcome.FULL, null);
                }
            }
            pendingAdmissions++;
            return new Admission(Outcome.ADMITTED, evicted);
        }
    }

    /** Puts an admitted session in its place; false when the server began to shut down meanwhile and does not keep it. */
    boolean register(String sessionId, McpStreamableServerSession session, String principalKey) {
        synchronized (admissionLock) {
            boolean shuttingDown = closing;
            if (!shuttingDown) {
                sessions.put(sessionId, new McpSessionEntry(sessionId, session, principalKey, clock.instant()));
            }
            pendingAdmissions--;
            return !shuttingDown;
        }
    }

    /** Gives up the place of an admitted session that was not made. */
    void cancelAdmission() {
        synchronized (admissionLock) {
            pendingAdmissions--;
        }
    }

    /** Claims the recovery of a session, so that concurrent requests for one session ID share a single recovery. */
    Claim claimRecovery(String sessionId, String principalKey, boolean trackRequest) {
        synchronized (admissionLock) {
            if (sessions.containsKey(sessionId)) {
                return new Claim.Present(acquire(sessionId, principalKey, trackRequest));
            }
            if (closing) {
                return new Claim.Closing();
            }
            CompletableFuture<@Nullable McpSessionEntry> existing = inFlightRecoveries.get(sessionId);
            if (existing != null) {
                return new Claim.Join(existing);
            }
            McpSessionEntry evicted = null;
            if (sessions.size() + pendingAdmissions >= maxSessions) {
                evicted = reclaimCapacity();
                if (evicted == null) {
                    return new Claim.Full();
                }
            }
            CompletableFuture<@Nullable McpSessionEntry> own = new CompletableFuture<>();
            inFlightRecoveries.put(sessionId, own);
            pendingAdmissions++;
            return new Claim.Own(own, evicted);
        }
    }

    /** Puts a recovered session in its place; null when the server began to shut down meanwhile and does not keep it. */
    @Nullable McpSessionEntry completeRecovery(String sessionId, CompletableFuture<@Nullable McpSessionEntry> recovery,
            McpStreamableServerSession session, String principalKey, boolean trackRequest) {
        synchronized (admissionLock) {
            pendingAdmissions--;
            inFlightRecoveries.remove(sessionId, recovery);
            if (closing) {
                return null;
            }
            McpSessionEntry created = new McpSessionEntry(sessionId, session, principalKey, clock.instant());
            if (trackRequest) {
                created.inFlight++;
            }
            sessions.put(sessionId, created);
            return created;
        }
    }

    /** Gives up a recovery that did not make its session. */
    void abandonRecovery(String sessionId, CompletableFuture<@Nullable McpSessionEntry> recovery) {
        synchronized (admissionLock) {
            pendingAdmissions--;
            inFlightRecoveries.remove(sessionId, recovery);
        }
    }

    // Called only while holding admissionLock and after the session cap is reached.
    private @Nullable McpSessionEntry reclaimCapacity() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(sessionIdleTimeout);
        Instant pressureCutoff = now.minus(CAPACITY_IDLE_GRACE);
        McpSessionEntry oldest = null;
        for (McpSessionEntry entry : sessions.values()) {
            if (entry.inFlight == 0 && (entry.lastActivity.isBefore(cutoff)
                    || (entry.lastActivity.isBefore(pressureCutoff) && !entry.session.hasOpenStream()))
                    && (oldest == null || entry.lastActivity.isBefore(oldest.lastActivity))) {
                oldest = entry;
            }
        }
        return oldest == null ? null : sessions.remove(oldest.sessionId);
    }
}
