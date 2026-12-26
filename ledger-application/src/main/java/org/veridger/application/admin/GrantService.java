// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.write.Rows;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.domain.model.LedgerSession;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionSort;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.value.UtcInstant;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Session grants, used by the admin web and the CLI (never by the MCP tools). A grant is a row per scope; granting
 * closes the live grant of the same key first and rows are never deleted. Two grants of one key at the same time
 * end with exactly one live row. Grants apply directly to any valid {@code <vendor>:<session-id>} author without
 * requiring any separate session key or per-session token registration.
 *
 * <p>The order of the locks is project (when scoped to a pinned project), session, grants (in {@link LockOrder}),
 * then the counters.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class GrantService {

    /** The most sessions of one page. */
    private static final int MAX_PAGE = 100;

    /**
     * Who may do what: author, project, scopes (tokens), optional expiry (ISO-8601 with Z or an offset), note. Only an absent
     * expiry is a grant without an end; a blank one is refused, so that a value that got lost does not make one.
     */
    public record GrantCommand(@Nullable String author, @Nullable String project, @Nullable List<String> scopes,
            @Nullable String expiresAt, @Nullable String note) {
    }

    /** What to revoke: all live grants of an author, narrowed by project and, with a project, by scope. */
    public record RevokeCommand(@Nullable String author, @Nullable String project, @Nullable String scope) {
    }

    /**
     * Desired scopes for one author on one project; scopes not listed are revoked and newly listed ones are issued. The
     * expiry and the note are those of the edit form: absent leaves those of the scopes that stay, a blank one removes them.
     * {@code shownGrants} is what the form was filled from ({@link ProjectGrantTerms#grantIds()}); absent is no grant.
     */
    public record SyncCommand(@Nullable String author, @Nullable String project, @Nullable List<String> scopes,
            @Nullable String expiresAt, @Nullable String note, @Nullable String shownGrants) {
    }

    /**
     * How many scopes one {@link #syncProjectScopes} call added and revoked, and how many of those that stay it gave another
     * expiry or note.
     */
    public record SyncResult(int added, int revoked, int changed) {
    }

    /** One page of the listed sessions and the place the page after it starts after (absent on the last page). */
    public record SessionPage(List<ListedSession> sessions, @Nullable SessionListKey next) {
    }

    private final GrantStateRepository state;
    private final SessionGrantRepository grants;
    private final LedgerSessionRepository sessions;
    private final ProjectRepository projects;
    private final ProjectPinner projectPinner;
    private final IdAllocator ids;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    /**
     * Issues the grants and returns the id of each, one per scope in the order given; who issued them is recorded in the
     * owner's audit trail in the same transaction. Two grants of one key at the same moment are decided by the unique key
     * of the live grant: the call that loses it ends with the translated DUPLICATE_KEY, and no call is run again.
     */
    public List<Long> grant(GrantCommand command, OwnerIdentity actor) {
        Plan plan = plan(command);
        projectPinner.pin(plan.project());
        return issueAll(plan, sessions.lockLatest(plan.author()), actor);
    }

    /**
     * Issues the first grants of the session on the project. A session that holds live grants there is refused: the form that sends
     * this never showed them, and issuing them anew would replace their expiry and note. They are changed with
     * {@link #syncProjectScopes}, whose form shows them.
     *
     * @return the latest generation of the session as it was before the grant, locked; null when there was none
     * @throws ValidationException PROJECT_HAS_GRANTS when the session holds a live grant on the project
     */
    public @Nullable LedgerSession grantFirst(GrantCommand command, OwnerIdentity actor) {
        Plan plan = plan(command);
        projectPinner.pin(plan.project());
        LedgerSession latest = sessions.lockLatest(plan.author());
        if (!state.findLive(plan.author(), plan.project(), plan.now()).isEmpty()) {
            throw ValidationException.invalid("project", ValidationReason.PROJECT_HAS_GRANTS);
        }
        issueAll(plan, latest, actor);
        return latest;
    }

    /** What a grant call asks for, checked: the author, the project, the scopes in the order given, the expiry and the time. */
    private record Plan(AuthorId author, ProjectId project, List<Scope> scopes, @Nullable Instant expiresAt,
            @Nullable String note, Instant now) {
    }

    private Plan plan(GrantCommand command) {
        AuthorId author = Authors.of(command.author());
        ProjectId project = ProjectId.of(command.project());
        if (!projects.existsById(project)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project.value()));
        }
        if (command.scopes() == null || command.scopes().isEmpty()) {
            throw ValidationException.invalid("scopes", ValidationReason.MUST_NAME_A_SCOPE,
                    Tokens.allowed(Scope.values()));
        }
        Set<Scope> scopes = new LinkedHashSet<>();
        command.scopes().forEach(token -> scopes.add(Tokens.parse("scopes", token, Scope.values())));
        Instant expiresAt = command.expiresAt() == null ? null
                : UtcInstant.parse("expires_at", command.expiresAt()).value();
        return new Plan(author, project, List.copyOf(scopes), expiresAt, command.note(), clock.instant());
    }

    /**
     * The caller has pinned the project row first (the first lock of the order of the locks, which serializes concurrent
     * multi-scope grants of one project and keeps the unique key of the live grant from deadlocking with a revocation) and then
     * locked the {@code latest} generation of the session. Closes the live grants of the same key in {@link LockOrder} before the
     * number of {@code Counter.SESSION_GRANT} is taken, then inserts the new ones in the order the caller gave, so that the ids
     * returned keep it.
     */
    private List<Long> insertGrants(Plan plan, @Nullable LedgerSession latest) {
        long sessionNo = activeSession(plan.author(), latest);
        for (Scope scope : plan.scopes().stream().sorted(LockOrder.SCOPE).toList()) {
            closeLive(plan.author(), plan.project(), scope, plan.now());
        }
        List<Long> issued = new ArrayList<>(plan.scopes().size());
        for (Scope scope : plan.scopes()) {
            issued.add(insertGrant(plan.author(), plan.project(), scope, plan.now(), plan.expiresAt(), plan.note(), sessionNo));
        }
        return issued;
    }

    private List<Long> issueAll(Plan plan, @Nullable LedgerSession latest, OwnerIdentity actor) {
        List<Long> issued = insertGrants(plan, latest);
        recordIssued(plan.author(), plan.project(), plan.scopes(), expiryText(plan.expiresAt()), issued, actor);
        return issued;
    }

    /** The last step of every grant: the owner's audit row (its number is the last one a grant takes). */
    private void recordIssued(AuthorId author, ProjectId project, Collection<Scope> scopes, String expiry,
            List<Long> issued, OwnerIdentity actor) {
        audit.record(actor, OwnerAction.GRANT_ISSUED, author.value() + "|" + project.value(),
                "scopes=" + scopes.stream().map(Scope::token).collect(Collectors.joining(",")) + " expires=" + expiry
                        + " grants=" + issued.stream().map(String::valueOf).collect(Collectors.joining(",")));
    }

    private static String expiryText(@Nullable Instant expiresAt) {
        return expiresAt == null ? "never" : expiresAt.toString();
    }

    private long activeSession(AuthorId author, @Nullable LedgerSession latest) {
        if (latest != null && latest.enabled()) {
            return latest.number();
        }
        long number = latest == null ? 1 : latest.number() + 1;
        try {
            sessions.insert(author, number, latest == null ? null : latest.alias(), true,
                    latest == null ? null : clock.instant());
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("session " + author.value()), duplicate);
        }
        return number;
    }

    private long insertGrant(AuthorId author, ProjectId project, Scope scope, Instant now, @Nullable Instant expiresAt,
            @Nullable String note, long sessionNo) {
        return insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), author, project, scope, AuthorId.OWNER, now,
                expiresAt, note, sessionNo));
    }

    private long insert(SessionGrant grant) {
        try {
            grants.insert(grant);
        } catch (DuplicateKeyException duplicate) {
            // another grant of the same key became live at the same moment: the unique key of the live grant decided
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("grant " + grant.activeKey()), duplicate);
        }
        return grant.id();
    }

    private void closeLive(AuthorId author, ProjectId project, Scope scope, Instant now) {
        String activeKey = SessionGrant.liveKey(author, project, scope);
        grants.findByActiveKey(activeKey)
                .filter(open -> Objects.equals(activeKey, open.activeKey()))
                .ifPresent(open -> state.revoke(open.id(), now));
    }

    /**
     * Synchronizes an author's live scopes on a single project to match {@code command.scopes()} in one transaction.
     * Removed scopes are revoked and newly requested scopes are issued. A scope that stays keeps its row, unless the command
     * gives another expiry or note than the ones shown for the project ({@link ProjectGrantTerms}): then its row is closed and
     * a new one is issued with them, as a new grant of a live scope does. When the live grants are no longer those that the
     * form showed, nothing is changed and the call ends with VERSION_CONFLICT: the scopes of the form were chosen from the ones
     * shown, so a scope revoked since then would be granted again.
     * Lock order matches {@link #insertGrants}: project row first, then {@code session_grant} rows in
     * {@link LockOrder#SCOPE}, then counter allocation and audit rows.
     */
    public SyncResult syncProjectScopes(SyncCommand command, OwnerIdentity actor) {
        AuthorId author = Authors.of(command.author());
        ProjectId project = ProjectId.of(command.project());
        if (!projects.existsById(project)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project.value()));
        }
        Set<Scope> desired = new LinkedHashSet<>();
        if (command.scopes() != null) {
            command.scopes().forEach(token -> desired.add(Tokens.parse("scopes", token, Scope.values())));
        }
        Instant expiresAt = VisibleText.isBlank("expires_at", command.expiresAt()) ? null
                : UtcInstant.parse("expires_at", command.expiresAt()).value();
        Instant now = clock.instant();
        String note = TextRule.GRANT_NOTE.optional(command.note());
        projectPinner.pin(project);
        LedgerSession session = sessions.lockLatest(author);

        Map<Scope, SessionGrant> current = new TreeMap<>(LockOrder.SCOPE);
        state.findLive(author, project, now).forEach(grant -> current.put(grant.scope(), grant));
        ProjectGrantTerms shown = ProjectGrantTerms.of(current.values());
        String target = author.value() + "|" + project.value();
        String shownGrants = Objects.requireNonNullElse(command.shownGrants(), "");
        if (!Objects.equals(shownGrants, shown.grantIds())) {
            throw Rows.versionConflict("session_grant", target, listed(shownGrants), listed(shown.grantIds()));
        }
        boolean newExpiry = command.expiresAt() != null && !Objects.equals(expiresAt, shown.expiresAt());
        boolean newNote = command.note() != null && !Objects.equals(note, shown.note());
        Map<Scope, SessionGrant> changed = new TreeMap<>(LockOrder.SCOPE);
        current.values().stream().filter(grant -> desired.contains(grant.scope()))
                .filter(grant -> newExpiry && !Objects.equals(expiresAt, grant.expiresAt())
                        || newNote && !Objects.equals(note, grant.note()))
                .forEach(grant -> changed.put(grant.scope(), grant));
        List<Scope> added = desired.stream().filter(scope -> !current.containsKey(scope)).toList();
        List<Scope> removed = current.keySet().stream().filter(scope -> !desired.contains(scope)).toList();

        Set<Scope> closing = new TreeSet<>(LockOrder.SCOPE);
        closing.addAll(added);
        closing.addAll(removed);
        closing.addAll(changed.keySet());
        for (Scope scope : closing) {
            SessionGrant live = current.get(scope);
            if (live == null) {
                closeLive(author, project, scope, now);
            } else if (!state.revoke(live.id(), now)) {
                throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                        List.of("session_grant", scope.token()));
            }
        }

        Map<String, Map<Scope, Long>> issued = new LinkedHashMap<>();
        if (!added.isEmpty() || !changed.isEmpty()) {
            long sessionNo = activeSession(author, session);
            for (Scope scope : added) {
                issued.computeIfAbsent(expiryText(expiresAt), _ -> new LinkedHashMap<>())
                        .put(scope, insertGrant(author, project, scope, now, expiresAt, note, sessionNo));
            }
            for (SessionGrant previous : changed.values()) {
                Instant until = newExpiry ? expiresAt : previous.expiresAt();
                issued.computeIfAbsent(expiryText(until), _ -> new LinkedHashMap<>())
                        .put(previous.scope(), insert(new SessionGrant(ids.next(Counter.SESSION_GRANT), author, project,
                                previous.scope(), AuthorId.OWNER, now, until, null, previous.lastUsedAt(),
                                newNote ? note : previous.note(), SessionGrant.liveKey(author, project, previous.scope()),
                                sessionNo)));
            }
        } else if (!removed.isEmpty()) {
            closeIfNoGrants(author, now, session);
        }

        Set<Scope> closed = new TreeSet<>(LockOrder.SCOPE);
        closed.addAll(removed);
        closed.addAll(changed.keySet());
        if (!closed.isEmpty()) {
            audit.record(actor, OwnerAction.GRANT_REVOKED, target,
                    "scope=" + closed.stream().map(Scope::token).collect(Collectors.joining(",")) + " revoked="
                            + closed.size());
        }
        issued.forEach((expiry, ids) -> recordIssued(author, project, ids.keySet(), expiry,
                List.copyOf(ids.values()), actor));
        return new SyncResult(added.size(), removed.size(), changed.size());
    }

    private static String listed(String grantIds) {
        return grantIds.isEmpty() ? "-" : grantIds;
    }

    /** Revokes every grant and removes the specified generation from the default management list. */
    public void deleteSession(String author, long sessionNo, OwnerIdentity actor) {
        AuthorId key = Authors.of(author);
        LedgerSession session = sessions.lockLatest(key);
        if (session == null || session.number() != sessionNo || session.deleted()) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("session", author));
        }
        int revoked = state.revokeLive(key, null, null, clock.instant());
        sessions.end(session, true);
        audit.record(actor, OwnerAction.GRANT_REVOKED, author,
                "scope=all revoked=" + revoked + " session_no=" + sessionNo + " deleted=true");
    }

    private void closeIfNoGrants(AuthorId author, Instant now, @Nullable LedgerSession session) {
        if (session != null && session.enabled() && state.findLive(author, now).isEmpty()) {
            sessions.end(session, false);
        }
    }

    /** Revokes the matching live grants, records who did it in the owner's audit trail, and returns how many. */
    public int revoke(RevokeCommand command, OwnerIdentity actor) {
        AuthorId author = Authors.of(command.author());
        boolean hasProject = !VisibleText.token(command.project()).isEmpty();
        boolean hasScope = !VisibleText.token(command.scope()).isEmpty();
        if (hasScope && !hasProject) {
            throw ValidationException.invalid("project", ValidationReason.REQUIRED_WITH_SCOPE);
        }
        ProjectId project = hasProject ? ProjectId.of(command.project()) : null;
        Scope scope = hasScope ? Tokens.parse("scope", command.scope(), Scope.values()) : null;
        Instant now = clock.instant();
        LedgerSession session = sessions.lockLatest(author);
        int revoked = state.revokeLive(author, project, scope, now);
        closeIfNoGrants(author, now, session);
        audit.record(actor, OwnerAction.GRANT_REVOKED,
                author.value() + (project == null ? "" : "|" + project.value()),
                "scope=" + (scope == null ? "all" : scope.token()) + " revoked=" + revoked);
        return revoked;
    }

    /** The live grants of an author now. */
    @Transactional(readOnly = true)
    public List<SessionGrant> live(String author) {
        return state.findLive(Authors.of(author), clock.instant());
    }

    /** The live grants of every author now, ordered by author, project and scope (the list of the admin web). */
    @Transactional(readOnly = true)
    public List<SessionGrant> liveAll() {
        return state.findAllLive(clock.instant());
    }

    /**
     * One keyset page of the listed sessions (the latest generation of each author that is not deleted) in the order
     * {@code sort}, after the place {@code after} ({@code null}: from the first), narrowed by {@code filter}.
     */
    @Transactional(readOnly = true)
    public SessionPage sessionPage(SessionListFilter filter, SessionListSort sort, @Nullable SessionListKey after,
            int limit) {
        int bounded = Math.clamp(limit, 1, MAX_PAGE);
        SessionSort order = SessionListing.sort(sort);
        List<LedgerSessionRepository.ListedSession> fetched = sessions.listedPage(SessionListing.filter(filter),
                clock.instant(), order, SessionListing.key(after), bounded + 1);
        boolean more = fetched.size() > bounded;
        List<LedgerSessionRepository.ListedSession> page = more ? fetched.subList(0, bounded) : fetched;
        return new SessionPage(page.stream().map(SessionListing::row).toList(),
                more ? SessionListing.key(page.getLast().keyIn(order)) : null);
    }

    /** The listed session of {@code author} when {@code filter} lets it through. */
    @Transactional(readOnly = true)
    public Optional<ListedSession> listedSession(SessionListFilter filter, String author) {
        return sessions.listedPage(SessionListing.filter(filter).forAuthor(author), clock.instant(), SessionSort.ALIAS,
                null, 1).stream().findFirst().map(SessionListing::row);
    }

    /** How many listed sessions {@code filter} lets through. */
    @Transactional(readOnly = true)
    public int countSessions(SessionListFilter filter) {
        return sessions.countListed(SessionListing.filter(filter), clock.instant());
    }

    /** The number of listed sessions of each host, by host name. */
    @Transactional(readOnly = true)
    public Map<String, Integer> sessionCountsByHost() {
        return sessions.countListedByHost();
    }

    /** The live grants of the given authors now, ordered by author, project and scope. */
    @Transactional(readOnly = true)
    public List<SessionGrant> liveOf(List<String> authors) {
        return state.findLiveOf(authors, clock.instant());
    }
}
