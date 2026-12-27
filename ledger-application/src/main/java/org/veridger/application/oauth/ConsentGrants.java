// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/** Gives the author of an approved consent a live session and the grants that it does not hold yet. */
@Component
@RequiredArgsConstructor
class ConsentGrants {

    /** What an approval issued: the permissions that were missing, by project in the order of the locks, and how many. */
    record Issued(Map<ProjectId, List<Scope>> missing, int count) {
    }

    private final ProjectRepository projects;
    private final ProjectPinner projectPinner;
    private final LedgerSessionRepository sessions;
    private final SessionGrantRepository sessionGrants;
    private final GrantStateRepository grantState;
    private final IdAllocator ids;

    /** Issues what is missing under the locks of the projects, of the session and of the grants, taken in this order. */
    Issued issue(AuthorId author, Map<ProjectId, List<Scope>> plannedGrants, String note, Instant now) {
        // 1. Pin every target project in canonical LockOrder.PROJECT order
        List<ProjectId> orderedProjects = plannedGrants.keySet().stream().sorted(LockOrder.PROJECT).toList();
        for (ProjectId project : orderedProjects) {
            projectPinner.pin(project);
        }

        // 2. Lock latest ledger_session row and ensure an active generation exists
        LedgerSession latest = sessions.lockLatest(author);
        long sessionNo = ensureActiveSession(author, latest, now);

        // 3. Leave every live grant as it is, with its expiry and note, and issue only what is missing. An expired grant that
        // was never revoked still holds the key of the live one: those are closed first, in canonical (LockOrder.PROJECT,
        // LockOrder.SCOPE) order, so that id_counter is never held while acquiring session_grant locks.
        Map<ProjectId, List<Scope>> missing = missingGrants(author, plannedGrants, now);
        for (ProjectId project : orderedProjects) {
            for (Scope scope : missing.get(project)) {
                closeExpiredGrant(author, project, scope, now);
            }
        }
        List<Long> issuedIds = new ArrayList<>();
        for (ProjectId project : orderedProjects) {
            for (Scope scope : missing.get(project)) {
                issuedIds.add(insertGrant(author, project, scope, now, note, sessionNo));
            }
        }
        return new Issued(missing, issuedIds.size());
    }

    /** The permissions chosen for each project, in the order of the locks; a project that does not exist is refused. */
    Map<ProjectId, List<Scope>> plan(@Nullable List<@Nullable ProjectGrantSelection> selections) {
        if (selections == null || selections.isEmpty()) {
            return Map.of();
        }
        Map<ProjectId, Set<Scope>> byProject = new LinkedHashMap<>();
        for (ProjectGrantSelection selection : selections) {
            if (selection == null || VisibleText.token(selection.project()).isEmpty()
                    || selection.scopes() == null || selection.scopes().isEmpty()) {
                continue;
            }
            ProjectId projectId = ProjectId.of(VisibleText.token(selection.project()));
            if (!projects.existsById(projectId)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
            }
            Set<Scope> scopes = byProject.computeIfAbsent(projectId, ignored -> new LinkedHashSet<>());
            for (String raw : selection.scopes()) {
                String token = VisibleText.token(raw);
                if (!token.isEmpty()) {
                    scopes.add(Tokens.parse("scopes", token, Scope.values()));
                }
            }
        }
        Map<ProjectId, List<Scope>> planned = new LinkedHashMap<>();
        byProject.entrySet().stream()
                .filter(entry -> !entry.getValue().isEmpty())
                .sorted(Map.Entry.comparingByKey(LockOrder.PROJECT))
                .forEach(entry -> planned.put(entry.getKey(), List.copyOf(entry.getValue())));
        return planned;
    }

    private long ensureActiveSession(AuthorId author, @Nullable LedgerSession latest, Instant now) {
        if (latest != null && latest.enabled()) {
            return latest.number();
        }
        long number = latest == null ? 1L : latest.number() + 1L;
        try {
            sessions.insert(author, number, latest == null ? null : latest.alias(), true, latest == null ? null : now);
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("session", author.value()), duplicate);
        }
        return number;
    }

    /** What {@code planned} asks for and {@code author} holds no live grant of, by project, in the order of the locks. */
    private Map<ProjectId, List<Scope>> missingGrants(AuthorId author, Map<ProjectId, List<Scope>> planned, Instant now) {
        Map<ProjectId, List<Scope>> missing = new LinkedHashMap<>();
        planned.forEach((project, scopes) -> {
            Set<Scope> live = grantState.findLive(author, project, now).stream().map(SessionGrant::scope)
                    .collect(Collectors.toSet());
            missing.put(project, scopes.stream().filter(scope -> !live.contains(scope)).sorted(LockOrder.SCOPE).toList());
        });
        return missing;
    }

    private void closeExpiredGrant(AuthorId author, ProjectId project, Scope scope, Instant now) {
        String activeKey = SessionGrant.liveKey(author, project, scope);
        sessionGrants.findByActiveKey(activeKey)
                .ifPresent(open -> grantState.revoke(open.id(), now));
    }

    private long insertGrant(AuthorId author, ProjectId project, Scope scope, Instant now, String note,
            long sessionNo) {
        long id = ids.next(Counter.SESSION_GRANT);
        try {
            sessionGrants.insert(SessionGrant.issue(id, author, project, scope, AuthorId.OWNER, now, null, note,
                    sessionNo));
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY,
                    List.of("grant", author.value() + "|" + project.value() + "|" + scope.token()), duplicate);
        }
        return id;
    }
}
