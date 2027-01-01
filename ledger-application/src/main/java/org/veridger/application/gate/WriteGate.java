// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.workrule.WorkRuleHeadCache;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Component;

/**
 * Decides whether a write may start. The order is fixed: the host attestation (present; a signed token with an author
 * of the right format; the signature under the live key of the author, which is read and not locked; the tool,
 * operation key and arguments digest of the call; the time window), the records and their projects, a verification
 * through the author channel, the grant. The attestation is checked by the {@link AttestationVerifier}: nothing is
 * looked up for a caller that cannot prove its author, and the grant is only asked for the author the signature proves.
 * The grant of a replay of a call that was answered is the grant of that call ({@link AnsweredCall}), still live: what
 * changed in the entities since (a verification, a move) neither refuses the replay nor changes what it answers, and a
 * revoked grant refuses it.
 *
 * <p>A record in a project in which the author has no live grant at all is answered as an id that no record has
 * ({@link #requireVisible}); a project that the request names is refused the same way whether it exists or not. This is
 * asked only when a write is refused anyway, so a write that goes on costs no lookup for it.
 *
 * <p>To prevent {@code session_grant} AB-BA deadlocks when movable entities change projects concurrently or grants are
 * revoked/re-issued concurrently, {@link #open} performs a read-only grant liveness pre-check (taking no
 * {@code session_grant} row locks), and each write operation acquires its mutating/movable entity locks first in
 * canonical order ({@code project -> issue -> spec -> task}; read-only issue checks stay
 * compatible with {@code FOR KEY SHARE} / {@code FOR NO KEY UPDATE}) before calling {@link #authorizeAll} (or
 * {@link #authorizeAvailable} in a batch) once in {@link #TARGET_LOCK_ORDER}, which sorts the targets in Java by
 * {@link LockOrder#grant}, the one order of the project and grant locks; the revocation of grants
 * ({@code GrantStateRepository.revokeLive}) sorts its rows with the same comparators, so no path takes the rows in the order
 * of a database {@code ORDER BY}.
 */
@Component
@RequiredArgsConstructor
public class WriteGate {

    private static final Comparator<Target> TARGET_LOCK_ORDER = LockOrder.grant(Target::project, Target::scope);

    private final McpCallerResolver callerResolver;
    private final GrantStateRepository grants;
    private final CiAuthService ciAuth;
    private final WorkRuleAckGate workRuleAckGate;
    private final Clock clock;

    /**
     * Runs the gate checks (read-only grant pre-check) and returns the trusted session.
     *
     * @param actor        the host attestation or caller token as the caller sent it
     * @param operationKey the operation key the attestation must be bound to (the key of the call; of a batch, the one
     *                     of the whole batch), as the caller sent it
     * @param lookup       finds what the write touches; it is run once, for a caller that proved its author
     * @param answered     the targets of the call that this author already got an answer to under the key of the call, if
     *                     any: a replay needs the grants of that call and not those the entities need now (see
     *                     {@link AnsweredCall})
     * @param preAuthorized the targets of an operation of a batch that {@code BatchLockPlanner} already locked and found
     *                     live, which need no second look at the grants; null outside a batch
     */
    public GateSession open(@Nullable String actor, @Nullable String operationKey, Channel channel,
            Supplier<Resolution> lookup,
            AnsweredCall answered, @Nullable Predicate<Target> preAuthorized) {
        // outside a tool call there is no tool and no digest: that is the call ToolCall.Outside, which matches nothing signed
        AuthorId author = callerResolver.verifyForWrite(actor, ToolCall.current(), operationKey);
        return admit(author, channel, lookup, answered, preAuthorized);
    }

    /**
     * As {@link #open} for an author who was proven before: the call was accepted then and is carried out now, by the grants that
     * the author has now.
     */
    public GateSession admit(AuthorId author, Channel channel, Supplier<Resolution> lookup, AnsweredCall answered,
            @Nullable Predicate<Target> preAuthorized) {
        Resolution resolution = lookup.get();
        LedgerException failure = resolution.failure();
        if (failure != null) {
            requireVisible(author, resolution.found());
            throw failure;
        }
        Optional<List<Target>> replayed = answered.targets(author, resolution.targets());
        Optional<TrustException> refusal = refusal(author, channel, replayed.orElse(resolution.targets()), preAuthorized);
        if (refusal.isPresent()) {
            if (replayed.isEmpty()) {
                requireVisible(author, resolution.found());
            }
            throw refusal.orElseThrow();
        }
        return GateSession.of(author, channel);
    }

    /** Why the author may not do what needs {@code targets}; none when every grant is live. */
    private Optional<TrustException> refusal(AuthorId author, Channel channel, List<Target> targets,
            @Nullable Predicate<Target> preAuthorized) {
        if (!channel.mayVerify() && targets.stream().anyMatch(target -> target.scope() == Scope.VERIFY)) {
            return Optional.of(new TrustException(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN, List.of()));
        }
        return targets.stream().distinct().sorted(TARGET_LOCK_ORDER)
                .filter(target -> preAuthorized == null || !preAuthorized.test(target))
                .filter(target -> lacks(author, target)).findFirst().map(target -> notGranted(author, target));
    }

    /** Refuses the first record of a project in which the author has no live grant as an id that no record has. */
    private void requireVisible(AuthorId author, List<Resolution.Found> found) {
        if (found.isEmpty()) {
            return;
        }
        Set<ProjectId> visible = projectsOf(author);
        found.stream().filter(record -> !visible.contains(record.project())).findFirst().ifPresent(hidden -> {
            throw notFound(hidden);
        });
    }

    /**
     * The refusal of a record that a write names beside its target and that is in another project than the write is for:
     * {@code failure}, or for a session without any live grant in that project the answer to an id that no record has. The
     * owner sees every project.
     */
    public LedgerException elsewhere(GateSession session, Resolution.Found other, LedgerException failure) {
        return sees(session, other.project()) ? failure : notFound(other);
    }

    /** Whether the session may learn of the records of {@code project}: it has a live grant there, or it is the owner. */
    private boolean sees(GateSession session, ProjectId project) {
        return session.console() || session.channel() == Channel.ADMIN || projectsOf(session.author()).contains(project);
    }

    /** Whether the session may read the records of {@code project}: it has a live read grant there, or it is the owner. */
    public boolean reads(GateSession session, ProjectId project) {
        return session.console() || session.channel() == Channel.ADMIN
                || grants.hasLive(session.author(), project, Scope.READ, clock.instant());
    }

    private Set<ProjectId> projectsOf(AuthorId author) {
        return grants.findLive(author, clock.instant()).stream().map(SessionGrant::projectId).collect(Collectors.toSet());
    }

    private static LookupException notFound(Resolution.Found hidden) {
        return new LookupException(LookupCode.NOT_FOUND, List.of(hidden.what(), hidden.id()));
    }

    /**
     * Only the caller check of the call, for a write that has to know its author before it looks at a project (the
     * batch reserves the receipt of its key first; each of its operations then passes {@link #open} with its own grants).
     * The checks and their order are those of {@link #open} up to caller verification.
     *
     * @param operationKey the operation key the attestation must be bound to, as the caller sent it
     */
    public AuthorId verifyAuthor(@Nullable String actor, @Nullable String operationKey) {
        return callerResolver.verifyForWrite(actor, ToolCall.current(), operationKey);
    }

    /** As {@link #verifyAuthor(String, String)} for an operation of a batch, which shares what the proof reads. */
    public AuthorId verifyAuthor(@Nullable String actor, @Nullable String operationKey, HostKeyReads keys) {
        return callerResolver.verifyForWrite(actor, ToolCall.current(), operationKey, keys);
    }

    /**
     * The gate of a call that touches no project (attachment read status/file lookups): caller identity is checked like
     * for every call, and the author needs at least one live grant.
     */
    public GateSession openWithAnyGrant(@Nullable String actor, Channel channel) {
        AuthorId author = callerResolver.verifyForWrite(actor, ToolCall.current(), "");
        requireAnyLiveGrant(author);
        return GateSession.of(author, channel);
    }

    /**
     * The gate of an attachment upload mutation ({@code artifact_begin}, {@code artifact_chunk}, {@code artifact_finish}):
     * caller identity is verified and the author must hold at least one live write grant (a {@link Scope#READ}-only
     * session is refused so read-only callers cannot consume staging storage or quota).
     */
    public GateSession openWithAnyWriteGrant(@Nullable String actor, Channel channel) {
        AuthorId author = callerResolver.verifyForWrite(actor, ToolCall.current(), "");
        requireAnyLiveWriteGrant(author);
        return GateSession.of(author, channel);
    }

    /** Distinct project IDs on which {@code author} currently holds a live {@link Scope#READ} grant. */
    public List<String> liveReadProjects(AuthorId author) {
        return grants.liveReadProjectIds(author, clock.instant()).stream().map(ProjectId::value).toList();
    }

    /** Verifies that {@code author} holds at least one live write grant (excluding {@link Scope#READ}). */
    public void requireAnyLiveWriteGrant(AuthorId author) {
        boolean hasWrite = grants.findLive(author, clock.instant()).stream()
                .anyMatch(grant -> grant.scope().isWriteScope());
        if (!hasWrite) {
            throw new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of(author.value(), "write", ErrorPhrase.ANY_GRANT.text()),
                    Map.of("author", List.of(author.value())));
        }
    }

    /** Verifies that {@code author} holds at least one live grant on {@code project}. */
    public void requireAnyLiveOnProject(AuthorId author, ProjectId project) {
        if (grants.findLive(author, project, clock.instant()).isEmpty()) {
            throw new TrustException(TrustCode.SESSION_NOT_GRANTED,
                    List.of(author.value(), ErrorPhrase.ANY_GRANT.text(), project.value()),
                    Map.of("author", List.of(author.value()), "project", List.of(project.value())));
        }
    }

    /** Stamps the canonically first live grant of {@code author} on {@code project} (used by {@code ledger_rules_ack}). */
    public void authorizeAnyOnProject(AuthorId author, ProjectId project) {
        List<SessionGrant> live = grants.findLive(author, project, clock.instant());
        if (live.isEmpty()) {
            throw new TrustException(TrustCode.SESSION_NOT_GRANTED,
                    List.of(author.value(), ErrorPhrase.ANY_GRANT.text(), project.value()),
                    Map.of("author", List.of(author.value()), "project", List.of(project.value())));
        }
        Scope chosen = live.stream().map(SessionGrant::scope).min(LockOrder.SCOPE).orElseThrow();
        authorize(author, new Target(project, chosen));
    }

    /** Verifies that {@code author} still holds at least one live grant (used by unsigned capability upload paths). */
    public void requireAnyLiveGrant(AuthorId author) {
        if (grants.findLive(author, clock.instant()).isEmpty()) {
            throw new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of(author.value(), ErrorPhrase.ANY_GRANT.text(),
                    ErrorPhrase.ANY_GRANT.text()),
                    Map.of("author", List.of(author.value())));
        }
    }

    /** Read-only liveness check for one grant without locking {@code session_grant}. */
    public void requireLive(AuthorId author, Target target) {
        if (lacks(author, target)) {
            throw notGranted(author, target);
        }
    }

    /** Whether {@code author} holds the grant now; nothing is refused or locked. */
    public boolean isLive(AuthorId author, Target target) {
        return !lacks(author, target);
    }

    private boolean lacks(AuthorId author, Target target) {
        return !grants.hasLive(author, target.project(), target.scope(), clock.instant());
    }

    /**
     * Conditionally updates ({@code last_used_at}) and locks every required grant in canonical
     * {@link #TARGET_LOCK_ORDER} ({@link LockOrder}). Call after all entity pins/locks
     * of the operation have been acquired.
     */
    public void authorizeAll(AuthorId author, Collection<Target> targets) {
        Set<Target> required = new LinkedHashSet<>(targets);
        // the first grant that lacks in the order of the call is the one that the refusal names
        for (Target target : required) {
            requireLive(author, target);
        }
        for (Target target : required.stream().sorted(TARGET_LOCK_ORDER).toList()) {
            if (!stamp(author, target)) {
                throw notGranted(author, target);
            }
        }
    }

    /**
     * Conditionally updates ({@code last_used_at}) and locks every live grant among {@code targets} in canonical
     * {@link #TARGET_LOCK_ORDER} ({@link LockOrder}), returning the subset that was
     * authorized. Missing or revoked grants are left out so a multi-operation batch reports
     * {@code SESSION_NOT_GRANTED} at the exact failing operation index.
     */
    public Set<Target> authorizeAvailable(AuthorId author, Collection<Target> targets) {
        Set<Target> authorized = new LinkedHashSet<>();
        for (Target target : targets.stream().distinct().sorted(TARGET_LOCK_ORDER).toList()) {
            if (stamp(author, target)) {
                authorized.add(target);
            }
        }
        return Set.copyOf(authorized);
    }

    /** Checks and stamps the exact permission used by a single-target write. */
    public void authorize(AuthorId author, Target target) {
        authorizeAll(author, List.of(target));
    }

    /** Re-verifies a CI credential for every requested {@code (project, scope)} target and locks its row until the write ends. */
    public void authorizeCi(CiCaller caller, Collection<Target> targets) {
        for (Target target : targets) {
            caller.requireAccess(target.project().value(), target.scope());
            ciAuth.authorizeWrite(caller, target.project().value(), target.scope());
        }
    }

    /** Enforces lockless work-rule acknowledgement across every distinct project in {@code targets}. */
    public void requireWorkRulesAcknowledged(AuthorId author, Channel channel, boolean console,
            @Nullable Collection<Target> targets, WorkRuleHeadCache cache) {
        if (console || channel == Channel.ADMIN || targets == null || targets.isEmpty()) {
            return;
        }
        List<ProjectId> projectIds = targets.stream().map(Target::project).distinct().toList();
        workRuleAckGate.requireAcknowledged(author, channel, false, projectIds, cache);
    }

    private boolean stamp(AuthorId author, Target target) {
        return grants.markUsed(author, target.project(), target.scope(), clock.instant());
    }

    private static TrustException notGranted(AuthorId author, Target target) {
        return new TrustException(TrustCode.SESSION_NOT_GRANTED,
                List.of(author.value(), target.scope().token(), target.project().value()),
                Map.of("author", List.of(author.value()), "scope", List.of(target.scope().token()),
                        "project", List.of(target.project().value())));
    }
}
