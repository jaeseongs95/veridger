// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The deliverables of every issue, specification and task, newest first, in keyset pages ({@code id < ?}, the id is given in the
 * order of recording); the limit is {@code max + 1} rows in the row-limit clause of the actual product ({@link SqlBuilder}). A
 * deliverable has no project column: its project and the title of its target are read from the issue, specification or task it is
 * about (a specification or task may move to another project, so the project is never read from the text of the id). No
 * attachment file is read: whether a deliverable has files is whether it names an attachment. Values are bind parameters, the SQL
 * is built from fixed fragments.
 */
@Repository
public class DeliverableQueryRepository {

    /** The check of a deliverable a list asks for: one of the results, or no check recorded. */
    public enum CheckFilter {
        PASSED, FAILED, CANCELLED, NONE
    }

    /**
     * Optional filters, combined with AND; a null is a filter that is not given. {@code milestoneId} is used only with
     * {@code project} (a milestone belongs to one project). {@code from} is inclusive, {@code until} exclusive.
     */
    public record Filter(ProjectId project, String milestoneId, DeliverableTarget target, CodeValue kind,
            CheckFilter check, Boolean attached, String targetId, Instant from, Instant until) {

        public static final Filter NONE = new Filter(null, null, null, null, null, null, null, null, null);
    }

    /** One deliverable with the project and the title of its target (both absent when the target row does not exist). */
    public record Row(long id, DeliverableTarget target, String targetId, String projectId, String targetTitle,
            CodeValue kind, String deliverableRef, String location, String summary, String checkRef, CheckResult checkResult,
            Instant checkedAt, String attachmentId, String recordedBy, Instant recordedAt) {
    }

    private static final String COLUMNS = "SELECT d.id, d.target_entity, d.target_id, d.kind, d.deliverable_ref, d.location, "
            + "d.summary, d.check_ref, d.check_result, d.checked_at, d.attachment_id, d.recorded_by, d.recorded_at, "
            + "COALESCE(i.project_id, s.project_id, t.project_id) AS project_id, "
            + "COALESCE(i.title, s.title, t.title) AS target_title ";

    private static final String TARGETS = "FROM deliverable d "
            + "LEFT JOIN issue i ON d.target_entity = 'ISSUE' AND i.id = d.target_id "
            + "LEFT JOIN spec s ON d.target_entity = 'SPEC' AND s.id = d.target_id "
            + "LEFT JOIN task t ON d.target_entity = 'TASK' AND t.id = d.target_id";

    /** The milestone holds the target of the deliverable (the kind of a milestone item is the token of the target). */
    private static final String IN_MILESTONE = "EXISTS (SELECT 1 FROM milestone_item mi WHERE mi.project_id = :project "
            + "AND mi.milestone_id = :milestoneId AND mi.item_id = d.target_id AND mi.item_kind = CASE d.target_entity "
            + "WHEN 'ISSUE' THEN 'issue' WHEN 'SPEC' THEN 'spec' ELSE 'task' END)";

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public DeliverableQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** A page of the deliverables that match, newest first, after the deliverable {@code afterId} (none: the first page). */
    public KeysetPage<Row> page(Filter filter, MaxRows maxRows, Long afterId) {
        StringBuilder sql = new StringBuilder(COLUMNS).append(TARGETS);
        appendMatching(sql, filter, afterId);
        sql.append(" ORDER BY d.id DESC");
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count"))
                .param("row_count", maxRows.value() + 1), filter);
        if (afterId != null) {
            spec = spec.param("afterId", afterId);
        }
        return KeysetPage.of(spec.query((rs, n) -> row(rs)).list(), maxRows.value());
    }

    /** How many deliverables match. */
    public long count(Filter filter) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) ").append(TARGETS);
        appendMatching(sql, filter, null);
        return bindMatching(jdbc.sql(sql.toString()), filter).query(Long.class).single();
    }

    /** One deliverable by its id. */
    public Optional<Row> find(long id) {
        return jdbc.sql(COLUMNS + TARGETS + " WHERE d.id = :id").param("id", id).query((rs, n) -> row(rs)).optional();
    }

    private static void appendMatching(StringBuilder sql, Filter filter, Long afterId) {
        List<String> conditions = new ArrayList<>();
        if (afterId != null) {
            conditions.add("d.id < :afterId");
        }
        if (filter.project() != null) {
            conditions.add("COALESCE(i.project_id, s.project_id, t.project_id) = :project");
            if (filter.milestoneId() != null) {
                conditions.add(IN_MILESTONE);
            }
        }
        if (filter.target() != null) {
            conditions.add("d.target_entity = :target");
        }
        if (filter.targetId() != null) {
            conditions.add("d.target_id = :targetId");
        }
        if (filter.kind() != null) {
            conditions.add("d.kind = :kind");
        }
        if (filter.check() == CheckFilter.NONE) {
            conditions.add("d.check_result IS NULL");
        } else if (filter.check() != null) {
            conditions.add("d.check_result = :check");
        }
        if (filter.attached() != null) {
            conditions.add(filter.attached() ? "d.attachment_id IS NOT NULL" : "d.attachment_id IS NULL");
        }
        if (filter.from() != null) {
            conditions.add("d.recorded_at >= :dateFrom");
        }
        if (filter.until() != null) {
            conditions.add("d.recorded_at < :dateUntil");
        }
        if (!conditions.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", conditions));
        }
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, Filter filter) {
        if (filter.project() != null) {
            spec = spec.param("project", filter.project().value());
            if (filter.milestoneId() != null) {
                spec = spec.param("milestoneId", filter.milestoneId());
            }
        }
        if (filter.target() != null) {
            spec = spec.param("target", filter.target().name());
        }
        if (filter.targetId() != null) {
            spec = spec.param("targetId", filter.targetId());
        }
        if (filter.kind() != null) {
            spec = spec.param("kind", filter.kind().value());
        }
        if (filter.check() != null && filter.check() != CheckFilter.NONE) {
            spec = spec.param("check", filter.check().name());
        }
        if (filter.from() != null) {
            spec = spec.param("dateFrom", UtcTime.toDb(filter.from()));
        }
        if (filter.until() != null) {
            spec = spec.param("dateUntil", UtcTime.toDb(filter.until()));
        }
        return spec;
    }

    private static Row row(ResultSet rs) throws SQLException {
        String check = rs.getString("check_result");
        return new Row(rs.getLong("id"), DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("project_id"), rs.getString("target_title"), CodeValue.of(rs.getString("kind")),
                rs.getString("deliverable_ref"), rs.getString("location"), rs.getString("summary"), rs.getString("check_ref"),
                check == null ? null : CheckResult.valueOf(check), UtcTime.read(rs, "checked_at"),
                rs.getString("attachment_id"), rs.getString("recorded_by"), UtcTime.read(rs, "recorded_at"));
    }
}
