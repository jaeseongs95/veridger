// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SessionPage;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.database.repository.SessionFilter;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The access screen of the console ({@code /grants}): one page of the sessions with their live grants and the counts of the whole
 * list, and the changes of access (issue a grant with the name of its session, rename a session, synchronize the scopes of a
 * session on a project, revoke, delete a session). A refusal of a change shows the page again, on its first page and without a
 * narrowing, with the form as it was typed. The counts come from aggregates, so the cost does not grow with the number of
 * sessions but with the page.
 */
@Service
@Transactional
public class GrantScreens {

    /** The rows a page of sessions holds when no size is asked for. */
    public static final int DEFAULT_LIMIT = 50;

    /**
     * The narrowing and the page of the list.
     *
     * @param q text of the session ID or of the alias
     * @param host the host of the session
     * @param project text of the project name
     * @param scopes permission tokens, any of them
     * @param limit rows a page holds
     * @param cursor the author the page starts after, or null for the first page
     */
    public record Narrowing(String q, String host, String project, List<String> scopes, int limit, String cursor) {

        /** The list without a narrowing, on its first page. */
        public static final Narrowing NONE = new Narrowing(null, null, null, null, DEFAULT_LIMIT, null);
    }

    /**
     * One page of the access screen.
     *
     * @param choice the active projects (grant targets and active project count)
     * @param allProjects every project, active first then inactive (for revocation and display labels)
     * @param projectNames the display name of each project by its id
     * @param page the sessions of the page and the cursor of the next
     * @param live the live grants of the sessions of the page
     * @param hostCounts the number of listed sessions of each host
     * @param matchingCount how many sessions the narrowing lets through
     * @param activeScopeCount the scopes the live grants hold in all
     * @param sessions the generations of the sessions of the page and of the form that is shown again, for their names
     */
    public record Access(ProjectChoice choice, List<ProjectView> allProjects, Map<String, String> projectNames,
            SessionPage page, List<SessionGrant> live, Map<String, Integer> hostCounts, int matchingCount,
            int activeScopeCount, List<LedgerSession> sessions) {
    }

    private final GrantService grants;
    private final SessionAliasService aliases;
    private final ChoiceLists choices;
    private final PageSessions pageSessions;

    public GrantScreens(GrantService grants, SessionAliasService aliases, ChoiceLists choices,
            PageSessions pageSessions) {
        this.grants = grants;
        this.aliases = aliases;
        this.choices = choices;
        this.pageSessions = pageSessions;
    }

    /** One page of the sessions, narrowed. */
    @Transactional(readOnly = true)
    public Access page(Narrowing narrowing) {
        return access(narrowing, null);
    }

    /** Issues grants to the session of the author as the owner and names the session. */
    public void grant(GrantCommand command, String alias, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(Narrowing.NONE, command.author()));
        aliases.grant(command, alias, actor);
    }

    /** Gives the session of the author another name as the owner. */
    public void rename(String author, String alias, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(Narrowing.NONE, author));
        aliases.rename(author, alias, actor);
    }

    /** Makes the live scopes of the session on a project the ones of the command, as the owner, in one transaction. */
    public SyncResult sync(SyncCommand command, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(Narrowing.NONE, command.author()));
        return grants.syncProjectScopes(command, actor);
    }

    /** Revokes grants of the session as the owner. */
    public void revoke(RevokeCommand command, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(Narrowing.NONE, command.author()));
        grants.revoke(command, actor);
    }

    /** Deletes the generation of the session as the owner. */
    public void deleteSession(String author, long sessionNo, OwnerIdentity actor, FailurePage<Access> failure) {
        failure.show(() -> access(Narrowing.NONE, author));
        grants.deleteSession(author, sessionNo, actor);
    }

    /**
     * Reads one page of the sessions and what the page shows beside it. {@code formAuthor} is the session a form that is shown
     * again names (null when there is none), read for its display name too.
     */
    private Access access(Narrowing narrowing, String formAuthor) {
        List<ProjectView> allProjects = choices.orderedProjects();
        ProjectChoice choice = ChoiceLists.activeOf(allProjects, null);
        Map<String, String> projectNames = projectNames(allProjects);
        SessionFilter query = query(narrowing, projectNames);
        SessionPage page = grants.sessionPage(query, narrowing.cursor(), narrowing.limit());
        List<String> authors = page.sessions().stream().map(LedgerSession::author).toList();
        List<LedgerSession> sessions = pageSessions.of(Stream.concat(authors.stream(), Stream.ofNullable(formAuthor)));
        int matchingCount = (narrowing.cursor() == null || narrowing.cursor().isBlank()) && page.nextCursor() == null
                ? page.sessions().size() : grants.countSessions(query);
        return new Access(choice, allProjects, projectNames, page, grants.liveOf(authors),
                grants.sessionCountsByHost(), matchingCount, grants.activeScopeCount(), sessions);
    }

    private static Map<String, String> projectNames(List<ProjectView> projects) {
        Map<String, String> names = new LinkedHashMap<>();
        projects.forEach(project -> names.put(project.id(), project.displayName()));
        return names;
    }

    /** The narrowing of the sessions; the project text is matched against the project names. */
    private static SessionFilter query(Narrowing narrowing, Map<String, String> projectNames) {
        List<String> projects = null;
        if (narrowing.project() != null) {
            String wanted = narrowing.project().toLowerCase(Locale.ROOT);
            projects = projectNames.entrySet().stream()
                    .filter(entry -> entry.getValue().toLowerCase(Locale.ROOT).contains(wanted))
                    .map(Map.Entry::getKey).toList();
        }
        return new SessionFilter(narrowing.q(), narrowing.host(), projects,
                grantScopes(narrowing.scopes() == null ? List.of() : narrowing.scopes()));
    }

    /** The stored names of the scopes a grant holds for the tokens: a token is held by its own grant or by its bundle. */
    private static List<String> grantScopes(List<String> tokens) {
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
