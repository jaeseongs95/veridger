// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * The read-only archive of the 12.x links of a release criterion to a version other than its own milestone
 * ({@code criterion_version_link}, schema file V39), and the rows of the ledger that the owner's command
 * {@code criterion-version-links} reads to fill it: the history rows of such links and the audit rows of the links the owner
 * gave up. A row of the archive is only inserted (by the owner account; the application account may only read it), one per
 * criterion and version name of its project; the caller pins the project first, so two runs on one project do not insert the
 * same row at once, and the primary key refuses a caller that did not.
 */
@Repository
@Validated
public class CriterionVersionArchiveRepository {

    /** Where an archived link came from: the copy of the database before the upgrade, or a history row. */
    public enum SourceKind {
        /** A historical row restored from a pre-upgrade 12.x database copy (existing rows may still store {@code BACKUP}). */
        BACKUP,
        /** A history row that the decision {@code keep} of the upgrade wrote for the link (complete for that upgrade). */
        HISTORY_KEEP,
        /** A 12.x history row that linked the criterion to the version and was not undone later (incomplete). */
        HISTORY
    }

    /** One row of the archive. {@code versionId} is null when the source did not record it; {@code historyId} for a history source. */
    public record Archived(String projectId, String criterionId, @NotEmpty String versionName,
            @Nullable String versionId, String milestoneId, SourceKind source, @Nullable Long historyId, Instant restoredAt,
            String restoredBy) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when((source == SourceKind.BACKUP) == (historyId != null), "history_id", ValidationReason.SET_EXACTLY_FOR,
                            "HISTORY_KEEP, HISTORY")
                    .list();
        }
    }

    /** One history row of a criterion that linked it to or unlinked it from a version: the changes are the JSON text of the row. */
    public record LinkHistoryRow(long id, @Nullable String projectId, String criterionId, String op, String changes) {
    }

    private static final String COLUMNS = "project_id, criterion_id, version_name, version_id, milestone_id, source_kind, "
            + "history_id, restored_at, restored_by";

    private final JdbcClient jdbc;

    public CriterionVersionArchiveRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The history rows of criteria with the operation {@code LINK} or {@code UNLINK}, oldest first, of one project or of all
     * ({@code project} null). The ledger has written such rows only for links of a criterion to a 12.x version (the links
     * between criteria and other records have an entity of their own); the caller reads the changes to tell.
     */
    public List<LinkHistoryRow> linkHistory(@Nullable String project) {
        String sql = "SELECT id, project_id, entity_id, op, changes FROM history "
                + "WHERE entity = :entity AND op IN (:operations)"
                + (project == null ? "" : " AND project_id = :project") + " ORDER BY id";
        JdbcClient.StatementSpec statement = jdbc.sql(sql).param("entity", HistoryEntity.CRITERION.name())
                .param("operations", List.of(HistoryOp.LINK.name(), HistoryOp.UNLINK.name()));
        if (project != null) {
            statement = statement.param("project", project);
        }
        return statement.query((rs, _) -> new LinkHistoryRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5))).list();
    }

    /** The archived links of one project or of all ({@code project} null), in the order of project, criterion and version name. */
    public List<Archived> archived(@Nullable String project) {
        String sql = "SELECT " + COLUMNS + " FROM criterion_version_link"
                + (project == null ? "" : " WHERE project_id = :project")
                + " ORDER BY project_id, criterion_id, version_name";
        JdbcClient.StatementSpec statement = jdbc.sql(sql);
        if (project != null) {
            statement = statement.param("project", project);
        }
        return statement.query((rs, _) -> map(rs)).list();
    }

    /** The archived links of the criteria (by criterion id, each list in the order of the version names); a criterion without any is left out. */
    public Map<String, List<Archived>> archivedOf(Collection<String> criterionIds) {
        Map<String, List<Archived>> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(criterionIds)) {
            jdbc.sql("SELECT " + COLUMNS + " FROM criterion_version_link WHERE criterion_id IN (:ids) "
                    + "ORDER BY criterion_id, version_name, project_id")
                    .param("ids", chunk).query((rs, _) -> map(rs)).list()
                    .forEach(row -> out.computeIfAbsent(row.criterionId(), _ -> new ArrayList<>()).add(row));
        }
        return out;
    }

    /** Whether the archive holds the link of this criterion to the version of this name in this project. */
    public boolean exists(String project, String criterionId, String versionName) {
        return !jdbc.sql("SELECT version_name FROM criterion_version_link "
                + "WHERE project_id = :project AND criterion_id = :criterion AND version_name = :name")
                .param("project", project).param("criterion", criterionId).param("name", versionName)
                .query(String.class).list().isEmpty();
    }

    /** Inserts a row; the caller pinned the project and found no row of its key ({@link #exists}). */
    public void insert(@Valid Archived row) {
        jdbc.sql("INSERT INTO criterion_version_link (" + COLUMNS + ") VALUES (:project, :criterion, :name, :versionId, "
                + ":milestone, :source, :history, :at, :by)")
                .param("project", row.projectId())
                .param("criterion", row.criterionId())
                .param("name", row.versionName())
                .param("versionId", row.versionId())
                .param("milestone", row.milestoneId())
                .param("source", row.source().name())
                .param("history", row.historyId())
                .param("at", UtcTime.toDb(row.restoredAt()))
                .param("by", row.restoredBy())
                .update();
    }

    /** Whether the owner's audit trail has a row of this operation for this subject (a link given up or restored before). */
    public boolean audited(OwnerAction operation, String subject) {
        return !jdbc.sql("SELECT subject FROM owner_audit WHERE operation = :operation AND subject = :subject")
                .param("operation", operation.name()).param("subject", subject)
                .query(String.class).list().isEmpty();
    }

    /**
     * Exact subset of {@code subjects} that already have an {@code owner_audit} row for {@code operation}: the database compares the
     * subjects exactly (the migrator refuses a nondeterministic collation, IdentifierComparison).
     */
    public Set<String> auditedSubjects(OwnerAction operation, @Nullable Collection<String> subjects) {
        if (subjects == null || subjects.isEmpty()) {
            return Set.of();
        }
        Set<String> asked = Set.copyOf(subjects);
        Set<String> found = new HashSet<>();
        for (List<String> chunk : InLists.chunks(asked)) {
            found.addAll(jdbc.sql("SELECT subject FROM owner_audit WHERE operation = :operation AND subject IN (:subjects)")
                    .param("operation", operation.name())
                    .param("subjects", chunk)
                    .query((rs, _) -> rs.getString(1)).list());
        }
        return Set.copyOf(found);
    }

    private static Archived map(ResultSet rs) throws SQLException {
        long number = rs.getLong("history_id");
        Long history = rs.wasNull() ? null : number;
        return new Archived(rs.getString("project_id"), rs.getString("criterion_id"), rs.getString("version_name"),
                rs.getString("version_id"), rs.getString("milestone_id"), SourceKind.valueOf(rs.getString("source_kind")),
                history, Objects.requireNonNull(UtcTime.read(rs, "restored_at")), rs.getString("restored_by"));
    }
}
