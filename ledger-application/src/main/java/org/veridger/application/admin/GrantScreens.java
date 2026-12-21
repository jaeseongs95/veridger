// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SessionPage;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.GrantPresetService.DeleteCommand;
import org.veridger.application.admin.GrantPresetService.UpdateCommand;
import org.veridger.domain.model.GrantPreset;

/**
 * The access screen of the console ({@code /grants}): one page of the sessions in the order asked for, with what the list shows
 * of each, the session the owner selected with its live grants, the counts of the whole list, and the changes of access (issue a
 * grant, rename a session, synchronize the scopes of a session on a project, revoke, delete a session). A refusal of a change
 * shows the page again as the owner left it (the same narrowing, page and selected session), with the form as it was typed. The
 * counts come from aggregates, so the cost does not grow with the number of sessions but with the page.
 */
@Service
@Transactional
public class GrantScreens {

    /** The rows a page of sessions holds when no size is asked for. */
    public static final int DEFAULT_LIMIT = 50;

    /**
     * The narrowing, the order and the page of the list, and the selected session.
     *
     * @param q text of the session ID or of the alias
     * @param host the host of the session
     * @param project the ID of a project; a text that is no project ID is matched against the project names (the links of
     *        earlier editions)
     * @param scopes permission tokens, any of them
     * @param status what the live grants of the session must be
     * @param sort the order of the list
     * @param limit rows a page holds
     * @param cursor the cursor of the page ({@link SessionCursor}), or null for the first page
     * @param session the author of the selected session, or null
     */
    public record Narrowing(@Nullable String q, @Nullable String host, @Nullable String project,
            @Nullable List<String> scopes, SessionListStatus status, SessionListSort sort, int limit,
            @Nullable String cursor, @Nullable String session) {

        /** The list without a narrowing, on its first page, in alias order, without a selected session. */
        public static final Narrowing NONE = new Narrowing(null, null, null, null, SessionListStatus.ANY,
                SessionListSort.ALIAS, DEFAULT_LIMIT, null, null);

        public Narrowing(@Nullable String q, @Nullable String host, @Nullable String project,
                @Nullable List<String> scopes, @Nullable SessionListStatus status, @Nullable SessionListSort sort,
                int limit, @Nullable String cursor, @Nullable String session) {
            this.q = q;
            this.host = host;
            this.project = project;
            this.scopes = scopes;
            this.status = status == null ? SessionListStatus.ANY : status;
            this.sort = sort == null ? SessionListSort.ALIAS : sort;
            this.limit = limit;
            this.cursor = cursor;
            this.session = session;
        }
    }

    /**
     * One page of the access screen.
     *
     * @param choice the active projects (grant targets and active project count)
     * @param allProjects every project, active first then inactive (for revocation and display labels)
     * @param projectNames the display name of each project by its id
     * @param page the sessions of the page with what the list shows of each
     * @param nextCursor the cursor of the page after this one, absent on the last page
     * @param live the live grants of the sessions of the page and of the selected session
     * @param hostCounts the number of listed sessions of each host
     * @param matchingCount how many sessions the narrowing lets through
     * @param grantedCount how many listed sessions hold a live grant
     * @param selection the selected session when the narrowing lets it through (one), else none
     * @param sessions the generations of the sessions of the page, of the selected one and of the form that is shown again,
     *        for their names
     */
    public record Access(ProjectChoice choice, List<ProjectView> allProjects, Map<String, String> projectNames,
            List<ListedSession> page, @Nullable String nextCursor, List<SessionGrant> live,
            Map<String, Integer> hostCounts, int matchingCount, int grantedCount, List<ListedSession> selection,
            List<LedgerSession> sessions, List<GrantPreset> presets) {

        /** Backward-compatible view without custom presets. */
        public Access(ProjectChoice choice, List<ProjectView> allProjects, Map<String, String> projectNames,
                List<ListedSession> page, @Nullable String nextCursor, List<SessionGrant> live,
                Map<String, Integer> hostCounts, int matchingCount, int grantedCount, List<ListedSession> selection,
                List<LedgerSession> sessions) {
            this(choice, allProjects, projectNames, page, nextCursor, live, hostCounts, matchingCount, grantedCount,
                    selection, sessions, List.of());
        }

        /** The selected session when the narrowing lets it through. */
        public Optional<ListedSession> selected() {
            return selection.stream().findFirst();
        }
    }

    private final GrantService grants;
    private final SessionAliasService aliases;
    private final ChoiceLists choices;
    private final PageSessions pageSessions;
    private final GrantPresetService presets;

    public GrantScreens(GrantService grants, SessionAliasService aliases, ChoiceLists choices,
            PageSessions pageSessions, GrantPresetService presets) {
        this.grants = Objects.requireNonNull(grants, "grants");
        this.aliases = Objects.requireNonNull(aliases, "aliases");
        this.choices = Objects.requireNonNull(choices, "choices");
        this.pageSessions = Objects.requireNonNull(pageSessions, "pageSessions");
        this.presets = Objects.requireNonNull(presets, "presets");
    }

    /** One page of the sessions, narrowed. */
    @Transactional(readOnly = true)
    public Access page(Narrowing narrowing) {
        return access(narrowing, null);
    }

    /**
     * Issues grants to the session of the author as the owner; a name names the session, a blank one keeps the name the
     * session has (or leaves it without one).
     */
    public void grant(GrantCommand command, @Nullable String alias, Narrowing shown, OwnerIdentity actor,
            FailurePage<Access> failure) {
        failure.show(() -> access(shown, command.author()));
        aliases.grant(command, alias, actor);
    }

    /** Gives the session of the author another name as the owner. */
    public void rename(@Nullable String author, @Nullable String alias, Narrowing shown, OwnerIdentity actor,
            FailurePage<Access> failure) {
        failure.show(() -> access(shown, author));
        aliases.rename(author, alias, actor);
    }

    /** Makes the live scopes of the session on a project the ones of the command, as the owner, in one transaction. */
    public SyncResult sync(SyncCommand command, Narrowing shown, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(shown, command.author()));
        return grants.syncProjectScopes(command, actor);
    }

    /** Revokes grants of the session as the owner. */
    public void revoke(RevokeCommand command, Narrowing shown, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(shown, command.author()));
        grants.revoke(command, actor);
    }

    /**
     * Deletes the generation of the session as the owner, once {@code confirmName} is the name of the session as the list shows
     * it (its alias, or its author where it has none); any other text refuses the deletion and changes nothing.
     */
    public void deleteSession(@Nullable String author, long sessionNo, @Nullable String confirmName, Narrowing shown,
            OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(shown, author));
        String name = nameOf(author);
        if (confirmName == null || !Objects.equals(confirmName.strip(), name)) {
            throw ValidationException.invalid("confirmName", ValidationReason.MUST_MATCH);
        }
        grants.deleteSession(author, sessionNo, actor);
    }

    /** Creates a custom reusable permission preset as the owner; never modifies existing session grants. */
    public GrantPreset createPreset(CreateCommand command, Narrowing shown, OwnerIdentity actor,
            FailurePage<Access> failure) {
        failure.show(() -> access(shown, null));
        return presets.create(command, actor);
    }

    /** Updates a custom reusable permission preset as the owner with optimistic version locking. */
    public GrantPreset updatePreset(UpdateCommand command, Narrowing shown, OwnerIdentity actor,
            FailurePage<Access> failure) {
        failure.show(() -> access(shown, null));
        return presets.update(command, actor);
    }

    /** Deletes a custom reusable permission preset as the owner; never modifies existing session grants. */
    public void deletePreset(DeleteCommand command, Narrowing shown, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(shown, null));
        presets.delete(command, actor);
    }

    /** The name the list shows for the session of the author: its alias, or the author where it has none. */
    private @Nullable String nameOf(@Nullable String author) {
        if (author == null) {
            return null;
        }
        return aliases.sessionsFor(List.of(author)).stream().filter(row -> Objects.equals(author, row.author()))
                .max(Comparator.comparingLong(LedgerSession::number)).map(LedgerSession::alias).orElse(author);
    }

    /**
     * Reads one page of the sessions and what the page shows beside it. {@code formAuthor} is the session a form that is shown
     * again names (null when there is none), read for its display name too.
     */
    private Access access(Narrowing narrowing, @Nullable String formAuthor) {
        List<ProjectView> allProjects = choices.orderedProjects();
        ProjectChoice choice = ChoiceLists.activeOf(allProjects, null);
        Map<String, String> projectNames = projectNames(allProjects);
        SessionListFilter query = query(narrowing, projectNames);
        Optional<SessionListKey> after = SessionCursor.decode(narrowing.cursor(), narrowing.sort());
        SessionPage page = after.map(key -> grants.sessionPage(query, narrowing.sort(), key, narrowing.limit()))
                .orElseGet(() -> grants.sessionPage(query, narrowing.sort(), null, narrowing.limit()));
        List<ListedSession> selected = Optional.ofNullable(narrowing.session())
                .flatMap(session -> grants.listedSession(query, session)).stream().toList();
        List<String> authors = Stream.concat(page.sessions().stream().map(row -> row.session().author()),
                selected.stream().map(row -> row.session().author())).distinct().toList();
        List<LedgerSession> sessions = pageSessions.of(Stream.concat(authors.stream(), Stream.ofNullable(formAuthor)));
        int matchingCount = after.isEmpty() && page.next() == null ? page.sessions().size()
                : grants.countSessions(query);
        List<GrantPreset> presetList = presets.list();
        return new Access(choice, allProjects, projectNames, page.sessions(),
                page.next() == null ? null : SessionCursor.encode(narrowing.sort(), page.next()), grants.liveOf(authors),
                grants.sessionCountsByHost(), matchingCount, grants.countSessions(SessionListFilter.ALL.withStatus(
                        SessionListStatus.GRANTED)), selected, sessions, presetList);
    }

    private static Map<String, String> projectNames(List<ProjectView> projects) {
        Map<String, String> names = new LinkedHashMap<>();
        projects.forEach(project -> names.put(project.id(), project.displayName()));
        return names;
    }

    /**
     * The narrowing of the sessions. The project is a project ID; a text that names no project is matched against the project
     * names, as the links of earlier editions asked.
     */
    private static SessionListFilter query(Narrowing narrowing, Map<String, String> projectNames) {
        List<String> projects = null;
        if (narrowing.project() != null) {
            if (projectNames.containsKey(narrowing.project())) {
                projects = List.of(narrowing.project());
            } else {
                String wanted = narrowing.project().toLowerCase(Locale.ROOT);
                projects = projectNames.entrySet().stream()
                        .filter(entry -> entry.getValue().toLowerCase(Locale.ROOT).contains(wanted))
                        .map(Map.Entry::getKey).toList();
            }
        }
        return new SessionListFilter(narrowing.q(), narrowing.host(), projects,
                grantScopes(narrowing.scopes() == null ? List.of() : narrowing.scopes()),
                narrowing.status() == SessionListStatus.ANY ? null : narrowing.status());
    }

    /** The stored names of the scopes a grant holds for the tokens: a token is held by its own grant or by its bundle. */
    private static @Nullable List<String> grantScopes(List<String> tokens) {
        Set<String> names = new LinkedHashSet<>();
        for (Scope candidate : Scope.assignable()) {
            if (tokens.contains(candidate.token())) {
                names.add(candidate.name());
                if (candidate.bundledScope() != null) {
                    names.add(candidate.bundledScope().name());
                }
            }
        }
        return names.isEmpty() ? null : List.copyOf(names);
    }
}
