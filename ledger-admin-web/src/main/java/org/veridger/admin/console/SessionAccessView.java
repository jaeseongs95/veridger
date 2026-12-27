// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectGrantTerms;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;

/**
 * Session-centric view model of the {@code /grants} console: the live grants of a session grouped by project, each project
 * summed up by permission group (the issue, spec, task, criterion, deliverable, milestone, decision record, verification
 * record, test and work rule groups, and the verify permission) for the matrix of the detail panel and the groups of the
 * scope editor, and the counts the list row shows.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SessionAccessView {

    /**
     * The permission groups of the matrix, in its column order: a permission belongs to the group its token starts with
     * (the group and an underscore). The verify permission is its own column after them.
     */
    public static final List<String> GROUPS = List.of("issue", "spec", "task", "criterion", "deliverable", "milestone",
            "adr", "verification", "test", "rule");

    /** The token of the project read permission. */
    public static final String READ = Scope.READ.token();

    /** The token of the verification permission. */
    public static final String VERIFY = Scope.VERIFY.token();

    /**
     * How many permissions of one group a project row holds.
     *
     * @param group the group (its tokens start with the group and an underscore)
     * @param held  the permissions of the group the row holds
     * @param total the permissions of the group
     */
    public record GroupCell(String group, int held, int total) {

        public boolean all() {
            return held == total;
        }

        public boolean none() {
            return held == 0;
        }
    }

    /**
     * Active scopes held by one session on one project, ready for the matrix and for the scope editor, which sends
     * {@code grantIds} back so that a change is made only to the grants it was filled from.
     */
    public record ProjectGrantRow(String project, Set<String> scopes, @Nullable Instant expiresAt, boolean mixedExpiry,
            @Nullable String note, String grantIds) {

        public String expiresAtIso() {
            return expiresAt == null ? "" : expiresAt.toString();
        }

        public String initialScopesCsv() {
            return String.join(",", scopes);
        }

        public int scopeCount() {
            return scopes.size();
        }

        /** The provided preset that has exactly these scopes, or none when the owner chose another set. */
        public Optional<ProvidedPreset> preset() {
            return ProvidedPreset.matching(
                    Scope.assignable().stream().filter(scope -> scopes.contains(scope.token())).toList());
        }

        /** The cells of the groups of the matrix, in the order of {@link #GROUPS}. */
        public List<GroupCell> cells() {
            List<GroupCell> cells = new ArrayList<>(GROUPS.size());
            for (String group : GROUPS) {
                int total = 0;
                int held = 0;
                for (Scope scope : Scope.assignable()) {
                    if (scope.token().startsWith(group + "_")) {
                        total++;
                        held += scopes.contains(scope.token()) ? 1 : 0;
                    }
                }
                cells.add(new GroupCell(group, held, total));
            }
            return cells;
        }

        public boolean read() {
            return scopes.contains(READ);
        }

        public boolean verify() {
            return scopes.contains(VERIFY);
        }
    }

    /**
     * Everything the list row and the detail panel show of one session author.
     *
     * @param author            the session author
     * @param projects          the projects it holds live grants on, by project ID
     * @param availableProjects the active projects it holds none on (the choices of a new grant)
     * @param totalGrantCount   the permissions it holds over all projects
     */
    public record SessionCard(String author, List<ProjectGrantRow> projects, List<String> availableProjects,
            int totalGrantCount) {

        public String host() {
            return SessionAuthorInput.hostPart(author);
        }

        public String availableProjectsCsv() {
            return String.join(",", availableProjects);
        }

        public int projectCount() {
            return projects.size();
        }

        /** What the session holds on {@code project}, or null when it holds nothing there or no project is named. */
        public @Nullable ProjectGrantRow on(@Nullable String project) {
            for (ProjectGrantRow row : projects) {
                if (Objects.equals(row.project(), project)) {
                    return row;
                }
            }
            return null;
        }
    }

    /** Aggregates active grants by author id into session cards, in the order of {@code visibleAuthors} (the order of the page). */
    public static List<SessionCard> build(List<SessionGrant> grants, List<String> allProjectIds, List<String> visibleAuthors) {
        Map<String, Map<String, List<SessionGrant>>> grantsByAuthor = new LinkedHashMap<>();
        for (String author : visibleAuthors) {
            grantsByAuthor.put(author, new TreeMap<>());
        }
        for (SessionGrant grant : grants) {
            grantsByAuthor.computeIfAbsent(grant.authorId().value(), ignored -> new TreeMap<>())
                    .computeIfAbsent(grant.projectId().value(), ignored -> new ArrayList<>())
                    .add(grant);
        }

        List<SessionCard> cards = new ArrayList<>(grantsByAuthor.size());
        for (Map.Entry<String, Map<String, List<SessionGrant>>> authorEntry : grantsByAuthor.entrySet()) {
            String author = authorEntry.getKey();
            Map<String, List<SessionGrant>> byProject = authorEntry.getValue();

            List<ProjectGrantRow> projectRows = new ArrayList<>(byProject.size());
            int totalGrants = 0;
            for (Map.Entry<String, List<SessionGrant>> entry : byProject.entrySet()) {
                ProjectGrantRow projectRow = toProjectRow(entry.getKey(), entry.getValue());
                totalGrants += projectRow.scopeCount();
                projectRows.add(projectRow);
            }

            List<String> available = new ArrayList<>();
            for (String projectId : allProjectIds) {
                if (!byProject.containsKey(projectId)) {
                    available.add(projectId);
                }
            }
            cards.add(new SessionCard(author, List.copyOf(projectRows), List.copyOf(available), totalGrants));
        }
        return List.copyOf(cards);
    }

    private static ProjectGrantRow toProjectRow(String project, List<SessionGrant> projectGrants) {
        Set<String> scopes = new LinkedHashSet<>();
        projectGrants.forEach(grant -> scopes.add(grant.scope().token()));
        ProjectGrantTerms shown = ProjectGrantTerms.of(projectGrants);
        return new ProjectGrantRow(project, Collections.unmodifiableSet(scopes), shown.expiresAt(), shown.mixedExpiry(),
                shown.note(), shown.grantIds());
    }
}
