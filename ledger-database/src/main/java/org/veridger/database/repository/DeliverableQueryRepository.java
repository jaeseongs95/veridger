// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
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
    public record Filter(@Nullable ProjectId project, @Nullable String milestoneId, @Nullable DeliverableTarget target,
            @Nullable CodeValue kind, @Nullable CheckFilter check, @Nullable Boolean attached,
            @Nullable String targetId, @Nullable Instant from, @Nullable Instant until) {

        public static final Filter NONE = new Filter(null, null, null, null, null, null, null, null, null);
    }

    /** One deliverable with the project and the title of its target (both absent when the target row does not exist). */
    public record Row(long id, DeliverableTarget target, String targetId, @Nullable String projectId,
            @Nullable String targetTitle, CodeValue kind, String deliverableRef, @Nullable String location,
            @Nullable String summary, @Nullable String checkRef, @Nullable CheckResult checkResult,
            @Nullable Instant checkedAt, @Nullable String attachmentId, String recordedBy, Instant recordedAt) {
    }

    private static final String COLUMNS = "SELECT d.id, d.target_entity, d.target_id, d.kind, d.deliverable_ref, d.location, "
            + "d.summary, d.check_ref, d.check_result, d.checked_at, d.attachment_id, d.recorded_by, d.recorded_at, "
            + "COALESCE(i.project_id, s.project_id, t.project_id) AS project_id, "
            + "COALESCE(i.title, s.title, t.title) AS target_title ";

    private static final String TARGETS = "FROM deliverable d "
            + "LEFT JOIN issue i ON d.target_entity = " + StateParameters.of(DeliverableTarget.ISSUE) + " AND i.id = d.target_id "
            + "LEFT JOIN spec s ON d.target_entity = " + StateParameters.of(DeliverableTarget.SPEC) + " AND s.id = d.target_id "
            + "LEFT JOIN task t ON d.target_entity = " + StateParameters.of(DeliverableTarget.TASK) + " AND t.id = d.target_id";

    /** The milestone holds the target of the deliverable (a milestone item stores the token of the target as its kind). */
    private static final String IN_MILESTONE = "EXISTS (SELECT 1 FROM milestone_item mi WHERE mi.project_id = :project "
            + "AND mi.milestone_id = :milestoneId AND mi.item_id = d.target_id AND mi.item_kind = CASE d.target_entity "
            + "WHEN " + StateParameters.of(DeliverableTarget.ISSUE) + " THEN " + StateParameters.token(HistoryEntity.ISSUE)
            + " WHEN " + StateParameters.of(DeliverableTarget.SPEC) + " THEN " + StateParameters.token(HistoryEntity.SPEC)
            + " ELSE " + StateParameters.token(HistoryEntity.TASK) + " END)";

    private static final String MATCHING_WHERE = " WHERE "
            + "(CAST(:project AS VARCHAR) IS NULL OR COALESCE(i.project_id, s.project_id, t.project_id) = :project) "
            + "AND (CAST(:milestoneId AS VARCHAR) IS NULL OR " + IN_MILESTONE + ") "
            + "AND (CAST(:target AS VARCHAR) IS NULL OR d.target_entity = :target) "
            + "AND (CAST(:targetId AS VARCHAR) IS NULL OR d.target_id = :targetId) "
            + "AND (CAST(:kind AS VARCHAR) IS NULL OR d.kind = :kind) "
            + "AND (:checkMode = 'ANY' OR (:checkMode = 'NONE' AND d.check_result IS NULL) "
            + "OR (:checkMode = 'VALUE' AND d.check_result = :check)) "
            + "AND (:attachedMode = 'ANY' OR (:attachedMode = 'YES' AND d.attachment_id IS NOT NULL) "
            + "OR (:attachedMode = 'NO' AND d.attachment_id IS NULL)) "
            + "AND (CAST(:dateFrom AS TIMESTAMP) IS NULL OR d.recorded_at >= :dateFrom) "
            + "AND (CAST(:dateUntil AS TIMESTAMP) IS NULL OR d.recorded_at < :dateUntil)";

    private static final String PAGE_FIRST_SQL = COLUMNS + TARGETS + MATCHING_WHERE + " ORDER BY d.id DESC";
    private static final String PAGE_AFTER_SQL = COLUMNS + TARGETS + MATCHING_WHERE
            + " AND d.id < :afterId ORDER BY d.id DESC";
    private static final String COUNT_SQL = "SELECT COUNT(*) " + TARGETS + MATCHING_WHERE;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public DeliverableQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    /** A page of the deliverables that match, newest first, after the deliverable {@code afterId} (none: the first page). */
    public KeysetPage<Row> page(Filter filter, MaxRows maxRows, @Nullable Long afterId) {
        String sql = afterId == null ? PAGE_FIRST_SQL : PAGE_AFTER_SQL;
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows.value() + 1), filter);
        if (afterId != null) {
            spec = spec.param("afterId", afterId);
        }
        return KeysetPage.of(spec.query((rs, _) -> row(rs)).list(), maxRows.value());
    }

    /** How many deliverables match. */
    public long count(Filter filter) {
        return bindMatching(jdbc.sql(COUNT_SQL), filter).query(Long.class).single();
    }

    /** One deliverable by its id. */
    public Optional<Row> find(long id) {
        return jdbc.sql(COLUMNS + TARGETS + " WHERE d.id = :id").param("id", id)
                .query((rs, _) -> row(rs)).optional();
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, Filter filter) {
        ProjectId filterProject = filter.project();
        String project = filterProject == null ? null : filterProject.value();
        String milestoneId = project == null ? null : filter.milestoneId();
        CheckFilter filterCheck = filter.check();
        String checkMode = filterCheck == null ? "ANY" : filterCheck == CheckFilter.NONE ? "NONE" : "VALUE";
        String check = filterCheck != null && filterCheck != CheckFilter.NONE ? filterCheck.name() : null;
        Boolean filterAttached = filter.attached();
        String attachedMode = filterAttached == null ? "ANY" : filterAttached ? "YES" : "NO";
        DeliverableTarget filterTarget = filter.target();
        CodeValue filterKind = filter.kind();
        return spec.param("project", project, Types.VARCHAR)
                .param("milestoneId", milestoneId, Types.VARCHAR)
                .param("target", filterTarget == null ? null : filterTarget.name(), Types.VARCHAR)
                .param("targetId", filter.targetId(), Types.VARCHAR)
                .param("kind", filterKind == null ? null : filterKind.value(), Types.VARCHAR)
                .param("checkMode", checkMode, Types.VARCHAR)
                .param("check", check, Types.VARCHAR)
                .param("attachedMode", attachedMode, Types.VARCHAR)
                .param("dateFrom", UtcTime.toDb(filter.from()), Types.TIMESTAMP)
                .param("dateUntil", UtcTime.toDb(filter.until()), Types.TIMESTAMP);
    }

    private static Row row(ResultSet rs) throws SQLException {
        String check = rs.getString("check_result");
        return new Row(rs.getLong("id"), DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("project_id"), rs.getString("target_title"), CodeValue.of(rs.getString("kind")),
                rs.getString("deliverable_ref"), rs.getString("location"), rs.getString("summary"), rs.getString("check_ref"),
                check == null ? null : CheckResult.valueOf(check), UtcTime.read(rs, "checked_at"),
                rs.getString("attachment_id"), rs.getString("recorded_by"),
                Objects.requireNonNull(UtcTime.read(rs, "recorded_at")));
    }
}
