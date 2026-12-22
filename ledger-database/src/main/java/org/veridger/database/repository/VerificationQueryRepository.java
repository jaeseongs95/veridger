// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.MaxRows;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The list of verification records and waived completions, newest first, in keyset pages. The two kinds of rows come from two
 * tables and are merged here: each table is read with the same order and cursor and at most {@code max + 1} rows, then the two
 * lists are merged in that order and cut. The order is the time ({@code recorded_at} of a record, {@code waived_at} of a waiver,
 * newest first), then a waiver before a record of the same time, then the id (newest first). Values are bind parameters; the SQL is
 * built from fixed fragments.
 */
@Repository
public class VerificationQueryRepository {

    /**
     * Optional filters, combined with AND; a null is a filter that is not given. {@code targetKind} is {@code ISSUE},
     * {@code SPEC} or {@code TASK}. {@code from} is inclusive, {@code until} exclusive. {@code latestOnly} keeps only the records
     * that are the latest standing record of one of their targets (the record a completion is decided on); it does not narrow
     * the waived completions. When {@code allowedProjects} is non-null, results are restricted to projects in that set (empty
     * yields no rows).
     */
    public record Filter(@Nullable String project, @Nullable String targetId, @Nullable DeliverableTarget targetKind,
            @Nullable VerificationShow show, @Nullable String actor, @Nullable Instant from, @Nullable Instant until,
            boolean latestOnly, @Nullable Set<String> allowedProjects) {

        public static final Filter NONE = new Filter(null, null, null, null, null, null, null);

        public Filter(@Nullable String project, @Nullable String targetId, @Nullable DeliverableTarget targetKind,
                @Nullable VerificationShow show, @Nullable String actor, @Nullable Instant from,
                @Nullable Instant until) {
            this(project, targetId, targetKind, show, actor, from, until, false, null);
        }

        public Filter(@Nullable String project, @Nullable String targetId, @Nullable DeliverableTarget targetKind,
                @Nullable VerificationShow show, @Nullable String actor, @Nullable Instant from,
                @Nullable Instant until, boolean latestOnly) {
            this(project, targetId, targetKind, show, actor, from, until, latestOnly, null);
        }

        public Filter {
            allowedProjects = allowedProjects == null ? null
                    : Collections.unmodifiableSortedSet(new TreeSet<>(allowedProjects));
        }
    }

    /** The place after which the next page starts: the time, whether the last row was a waiver, and its key. */
    public record Cursor(Instant at, boolean waiver, String key) {
    }

    /**
     * One row of the list: a record ({@code waiver} false: id, verdict, retracted, the counts of its items and evidence) or a
     * waived completion ({@code waiver} true: its history row, target, state and reason).
     */
    public record Row(boolean waiver, Instant at, @Nullable String id, long historyId, String projectId,
            @Nullable VerificationVerdict verdict, boolean retracted, String actor, @Nullable Instant performedAt,
            int items, int passed, int failed, int notApplicable, int evidence, @Nullable DeliverableTarget targetEntity,
            @Nullable String targetId, @Nullable String toState, @Nullable String reason) {

        public Cursor cursor() {
            return new Cursor(at, waiver, waiver ? Long.toString(historyId) : Objects.requireNonNull(id));
        }
    }

    private static final Comparator<Row> ORDER = Comparator.comparing(Row::at, Comparator.reverseOrder())
            .thenComparing(row -> row.waiver() ? 0 : 1)
            .thenComparing((a, b) -> a.waiver() ? Long.compare(b.historyId(), a.historyId())
                    : Objects.requireNonNull(b.id()).compareTo(Objects.requireNonNull(a.id())));

    private static final String RECORDS = "SELECT v.id, v.project_id, v.verdict, v.created_by, v.performed_at, v.recorded_at, "
            + "(SELECT COUNT(*) FROM verification_retraction r WHERE r.verification_id = v.id) AS retracted, "
            + "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id) AS items, "
            + VerificationRepository.ITEM_COUNTS + ", "
            + "(SELECT COUNT(*) FROM verification_evidence e WHERE e.verification_id = v.id) AS evidence "
            + "FROM verification v";

    private static final String WAIVERS = "SELECT w.history_id, w.project_id, w.target_entity, w.target_id, w.to_state, "
            + "w.reason, w.waived_by, w.waived_at FROM verification_waiver w";

    private static final String RETRACTED = "EXISTS (SELECT 1 FROM verification_retraction r WHERE r.verification_id = v.id)";

    private static final String RECORD_COUNTS_SELECT =
            "SELECT COALESCE(SUM(CASE WHEN vr.verification_id IS NULL AND v.verdict = "
                    + StateParameters.of(VerificationVerdict.PASS) + " THEN 1 ELSE 0 END), 0) AS passed, "
                    + "COALESCE(SUM(CASE WHEN vr.verification_id IS NULL AND v.verdict = "
                    + StateParameters.of(VerificationVerdict.FAIL) + " THEN 1 ELSE 0 END), 0) AS failed, "
                    + "COALESCE(SUM(CASE WHEN vr.verification_id IS NOT NULL THEN 1 ELSE 0 END), 0) AS retracted "
                    + "FROM verification v LEFT JOIN verification_retraction vr ON vr.verification_id = v.id";
    private static final String RECORD_COUNT_SCALARS =
            " (CAST(:actor AS VARCHAR) IS NULL OR v.created_by = :actor)"
                    + " AND (CAST(:dateFrom AS TIMESTAMP) IS NULL OR v.recorded_at >= :dateFrom)"
                    + " AND (CAST(:dateUntil AS TIMESTAMP) IS NULL OR v.recorded_at < :dateUntil)";
    private static final String RECORD_COUNT_TARGET_NON_LATEST =
            " AND (:targetMode = 'NONE'"
                    + " OR (:targetMode = 'ID_ISSUE' AND EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id = :target))"
                    + " OR (:targetMode = 'ID_SPEC' AND EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id = :target))"
                    + " OR (:targetMode = 'ID_TASK' AND EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id = :target))"
                    + " OR (:targetMode = 'ID_ANY' AND (EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id = :target)"
                    + " OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id = :target)"
                    + " OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id = :target)))"
                    + " OR (:targetMode = 'KIND_ISSUE' AND EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id IS NOT NULL))"
                    + " OR (:targetMode = 'KIND_SPEC' AND EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id IS NOT NULL))"
                    + " OR (:targetMode = 'KIND_TASK' AND EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id IS NOT NULL)))";
    private static final String RECORD_COUNTS_ALL =
            RECORD_COUNTS_SELECT + " WHERE" + RECORD_COUNT_TARGET_NON_LATEST.substring(4);
    private static final String RECORD_COUNTS_PROJECT =
            RECORD_COUNTS_SELECT + " WHERE v.project_id = :project" + RECORD_COUNT_TARGET_NON_LATEST;
    private static final String RECORD_COUNTS_ALLOWED =
            RECORD_COUNTS_SELECT + " WHERE v.project_id IN (:allowedProjects)" + RECORD_COUNT_TARGET_NON_LATEST;
    private static final String RECORD_COUNTS_ALL_SCALARS =
            RECORD_COUNTS_SELECT + " WHERE" + RECORD_COUNT_SCALARS + RECORD_COUNT_TARGET_NON_LATEST;
    private static final String RECORD_COUNTS_PROJECT_SCALARS =
            RECORD_COUNTS_SELECT + " WHERE v.project_id = :project AND" + RECORD_COUNT_SCALARS
                    + RECORD_COUNT_TARGET_NON_LATEST;
    private static final String RECORD_COUNTS_ALLOWED_SCALARS =
            RECORD_COUNTS_SELECT + " WHERE v.project_id IN (:allowedProjects) AND" + RECORD_COUNT_SCALARS
                    + RECORD_COUNT_TARGET_NON_LATEST;

    private enum LatestCountSql {
        NONE("v.id IN (" + latestIdsForColumn("issue_id", false)
                + " UNION ALL " + latestIdsForColumn("spec_id", false)
                + " UNION ALL " + latestIdsForColumn("task_id", false) + ")"),
        ID_ANY("(EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id = :target)"
                + " OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id = :target)"
                + " OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id = :target))"
                + " AND v.id IN (" + latestIdsForColumn("issue_id", true)
                + " UNION ALL " + latestIdsForColumn("spec_id", true)
                + " UNION ALL " + latestIdsForColumn("task_id", true) + ")"),
        ID_ISSUE("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id = :target)"
                + " AND v.id IN (" + latestIdsForColumn("issue_id", true) + ")"),
        ID_SPEC("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id = :target)"
                + " AND v.id IN (" + latestIdsForColumn("spec_id", true) + ")"),
        ID_TASK("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id = :target)"
                + " AND v.id IN (" + latestIdsForColumn("task_id", true) + ")"),
        KIND_ISSUE("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id IS NOT NULL)"
                + " AND v.id IN (" + latestIdsForColumn("issue_id", false) + ")"),
        KIND_SPEC("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id IS NOT NULL)"
                + " AND v.id IN (" + latestIdsForColumn("spec_id", false) + ")"),
        KIND_TASK("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id IS NOT NULL)"
                + " AND v.id IN (" + latestIdsForColumn("task_id", false) + ")");

        final String allSql;
        final String projectSql;
        final String allowedSql;
        final String allSqlScalars;
        final String projectSqlScalars;
        final String allowedSqlScalars;

        LatestCountSql(String targetAndLatest) {
            String base = " AND NOT " + RETRACTED + " AND " + targetAndLatest;
            this.allSql = RECORD_COUNTS_SELECT + " WHERE NOT " + RETRACTED + " AND " + targetAndLatest;
            this.projectSql = RECORD_COUNTS_SELECT + " WHERE v.project_id = :project" + base;
            this.allowedSql = RECORD_COUNTS_SELECT + " WHERE v.project_id IN (:allowedProjects)" + base;
            this.allSqlScalars = RECORD_COUNTS_SELECT + " WHERE" + RECORD_COUNT_SCALARS + base;
            this.projectSqlScalars = RECORD_COUNTS_SELECT + " WHERE v.project_id = :project AND"
                    + RECORD_COUNT_SCALARS + base;
            this.allowedSqlScalars = RECORD_COUNTS_SELECT + " WHERE v.project_id IN (:allowedProjects) AND"
                    + RECORD_COUNT_SCALARS + base;
        }

        static LatestCountSql of(Filter filter) {
            DeliverableTarget targetKind = filter.targetKind();
            if (filter.targetId() != null) {
                if (targetKind == null) {
                    return ID_ANY;
                }
                return switch (targetKind) {
                    case ISSUE -> ID_ISSUE;
                    case SPEC -> ID_SPEC;
                    case TASK -> ID_TASK;
                };
            }
            if (targetKind == null) {
                return NONE;
            }
            return switch (targetKind) {
                case ISSUE -> KIND_ISSUE;
                case SPEC -> KIND_SPEC;
                case TASK -> KIND_TASK;
            };
        }
    }

    private static final String WAIVER_COUNT_SCALARS =
            " (CAST(:target AS VARCHAR) IS NULL OR w.target_id = :target)"
                    + " AND (CAST(:kind AS VARCHAR) IS NULL OR w.target_entity = :kind)"
                    + " AND (CAST(:actor AS VARCHAR) IS NULL OR w.waived_by = :actor)"
                    + " AND (CAST(:dateFrom AS TIMESTAMP) IS NULL OR w.waived_at >= :dateFrom)"
                    + " AND (CAST(:dateUntil AS TIMESTAMP) IS NULL OR w.waived_at < :dateUntil)";
    private static final String WAIVER_COUNTS_ALL =
            "SELECT COUNT(*) FROM verification_waiver w WHERE" + WAIVER_COUNT_SCALARS;
    private static final String WAIVER_COUNTS_PROJECT =
            "SELECT COUNT(*) FROM verification_waiver w WHERE w.project_id = :project AND" + WAIVER_COUNT_SCALARS;
    private static final String WAIVER_COUNTS_ALLOWED =
            "SELECT COUNT(*) FROM verification_waiver w WHERE w.project_id IN (:allowedProjects) AND"
                    + WAIVER_COUNT_SCALARS;

    /**
     * Uncorrelated ANSI SQL subquery yielding the latest standing verification id per target for one target column
     * ({@code issue_id}, {@code spec_id}, or {@code task_id}) in global recording order. Each target group computes
     * {@code MAX(COALESCE(h.id, Long.MAX_VALUE))} once in O(N) instead of correlating per outer row, resolving the
     * winning verification via {@code history}'s primary key; the second branch preserves identical tie-breaking for
     * records without a creation history row.
     */
    private static String latestIdsForColumn(String targetCol, boolean singleTarget) {
        String targetGuard = singleTarget ? "t2." + targetCol + " = :target" : "t2." + targetCol + " IS NOT NULL";
        String fallbackGuard = singleTarget ? "t3." + targetCol + " = :target" : "t3." + targetCol + " IS NOT NULL";
        String historyWinner = "SELECT h_win.entity_id FROM ("
                + "SELECT t2." + targetCol + " AS tid, MAX(COALESCE(h2.id, 9223372036854775807)) AS max_hid "
                + "FROM verification_target t2 "
                + "LEFT JOIN verification_retraction r2 ON r2.verification_id = t2.verification_id "
                + creationOf("h2", "t2")
                + "WHERE " + targetGuard + " AND r2.verification_id IS NULL "
                + "GROUP BY t2." + targetCol + ") m "
                + "JOIN history h_win ON h_win.id = m.max_hid";
        String historylessFallback = "SELECT t3.verification_id FROM verification_target t3 "
                + "JOIN verification v3 ON v3.id = t3.verification_id "
                + "LEFT JOIN verification_retraction r3 ON r3.verification_id = t3.verification_id "
                + creationOf("h3", "t3")
                + "WHERE " + fallbackGuard + " AND r3.verification_id IS NULL AND h3.id IS NULL "
                + "AND NOT EXISTS ("
                + "SELECT 1 FROM verification_target t4 "
                + "JOIN verification v4 ON v4.id = t4.verification_id "
                + "LEFT JOIN verification_retraction r4 ON r4.verification_id = t4.verification_id "
                + creationOf("h4", "t4")
                + "WHERE t4." + targetCol + " = t3." + targetCol + " AND t4.verification_id <> t3.verification_id "
                + "AND r4.verification_id IS NULL AND h4.id IS NULL "
                + "AND (v4.recorded_at > v3.recorded_at "
                + "OR (v4.recorded_at = v3.recorded_at AND v4.ver_no > v3.ver_no) "
                + "OR (v4.recorded_at = v3.recorded_at AND v4.ver_no = v3.ver_no AND v4.id > v3.id)))";
        return historyWinner + " UNION ALL " + historylessFallback;
    }

    /** The join of the history row that created the record of the target row {@code target}. */
    private static String creationOf(String history, String target) {
        return "LEFT JOIN history " + history + " ON " + history + ".entity = " + StateParameters.of(HistoryEntity.VERIFICATION)
                + " AND " + history + ".entity_id = " + target + ".verification_id AND " + history + ".op = "
                + StateParameters.of(HistoryOp.CREATE) + " ";
    }

    /**
     * The record is the latest standing record of one of its targets (of those the filter names, when it names a target or a
     * kind): no non-retracted record of the same target (in any project, in global recording order) was created later.
     */
    private static String latestOfTargetPredicate(Filter filter) {
        boolean singleTarget = filter.targetId() != null;
        DeliverableTarget targetKind = filter.targetKind();
        if (targetKind != null) {
            return "v.id IN (" + latestIdsForColumn(VerificationRepository.column(targetKind), singleTarget) + ")";
        }
        return "v.id IN ("
                + latestIdsForColumn(VerificationRepository.column(DeliverableTarget.ISSUE), singleTarget)
                + " UNION ALL "
                + latestIdsForColumn(VerificationRepository.column(DeliverableTarget.SPEC), singleTarget)
                + " UNION ALL "
                + latestIdsForColumn(VerificationRepository.column(DeliverableTarget.TASK), singleTarget) + ")";
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public VerificationQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    /** A page of the rows that match, newest first, after {@code after} (none: the first page). */
    public KeysetPage<Row> page(Filter filter, MaxRows maxRows, @Nullable Cursor after) {
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return new KeysetPage<>(List.of(), false);
        }
        List<Row> merged = new ArrayList<>();
        if (filter.show() != VerificationShow.WAIVED) {
            merged.addAll(records(filter, maxRows, after));
        }
        if (filter.show() == null || filter.show() == VerificationShow.WAIVED) {
            merged.addAll(waivers(filter, maxRows, after));
        }
        merged.sort(ORDER);
        return KeysetPage.of(merged.size() > maxRows.value() + 1 ? merged.subList(0, maxRows.value() + 1) : merged,
                maxRows.value());
    }

    /** How many rows of each kind match the filter without its {@code show}: passing, failing, retracted, waived. */
    public Counts counts(Filter filter) {
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return new Counts(0, 0, 0, 0);
        }
        Filter all = new Filter(filter.project(), filter.targetId(), filter.targetKind(), null, filter.actor(), filter.from(),
                filter.until(), filter.latestOnly(), filter.allowedProjects());
        boolean hasScalars = all.actor() != null || all.from() != null || all.until() != null;
        if (spansAllowed(all)) {
            String sql = all.latestOnly()
                    ? (hasScalars ? LatestCountSql.of(all).allowedSqlScalars : LatestCountSql.of(all).allowedSql)
                    : (hasScalars ? RECORD_COUNTS_ALLOWED_SCALARS : RECORD_COUNTS_ALLOWED);
            long passed = 0;
            long failed = 0;
            long retracted = 0;
            for (List<String> chunk : allowedChunks(all)) {
                long[] part = bindRecordCounts(jdbc.sql(sql), all, hasScalars, chunk)
                        .query((rs, _) -> new long[] { rs.getLong("passed"), rs.getLong("failed"), rs.getLong("retracted") })
                        .single();
                passed += part[0];
                failed += part[1];
                retracted += part[2];
            }
            return new Counts(passed, failed, retracted, countWaivers(all));
        }
        String sql = all.latestOnly()
                ? (all.project() != null
                        ? (hasScalars ? LatestCountSql.of(all).projectSqlScalars : LatestCountSql.of(all).projectSql)
                        : (hasScalars ? LatestCountSql.of(all).allSqlScalars : LatestCountSql.of(all).allSql))
                : (all.project() != null
                        ? (hasScalars ? RECORD_COUNTS_PROJECT_SCALARS : RECORD_COUNTS_PROJECT)
                        : (hasScalars ? RECORD_COUNTS_ALL_SCALARS : RECORD_COUNTS_ALL));
        long[] recordCounts = bindRecordCounts(jdbc.sql(sql), all, hasScalars, null)
                .query((rs, _) -> new long[] { rs.getLong("passed"), rs.getLong("failed"), rs.getLong("retracted") })
                .single();
        return new Counts(recordCounts[0], recordCounts[1], recordCounts[2], countWaivers(all));
    }

    private static JdbcClient.StatementSpec bindRecordCounts(JdbcClient.StatementSpec spec, Filter filter,
            boolean hasScalars, @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec bound = spec;
        if (!filter.latestOnly()) {
            bound = bound.param("targetMode", LatestCountSql.of(filter).name(), Types.VARCHAR);
        }
        if (filter.targetId() != null || !filter.latestOnly()) {
            bound = bound.param("target", filter.targetId(), Types.VARCHAR);
        }
        if (hasScalars) {
            bound = bound.param("actor", filter.actor(), Types.VARCHAR)
                    .param("dateFrom", UtcTime.toDb(filter.from()), Types.TIMESTAMP)
                    .param("dateUntil", UtcTime.toDb(filter.until()), Types.TIMESTAMP);
        }
        if (filter.project() != null) {
            bound = bound.param("project", filter.project());
        } else if (allowedChunk != null) {
            bound = bound.param("allowedProjects", allowedChunk);
        }
        return bound;
    }

    private static boolean spansAllowed(Filter filter) {
        return ProjectScope.spansAllowed(filter.project(), filter.allowedProjects());
    }

    private static List<List<String>> allowedChunks(Filter filter) {
        return ProjectScope.chunks(Objects.requireNonNull(filter.allowedProjects()), id -> id, 1);
    }

    /** The counts of a list by kind. */
    public record Counts(long passed, long failed, long retracted, long waived) {
    }

    private List<Row> records(Filter filter, MaxRows maxRows, @Nullable Cursor after) {
        List<String> conditions = recordConditions(filter, filter.show());
        if (after != null) {
            conditions.add(after.waiver() ? "v.recorded_at <= :at" : "(v.recorded_at < :at OR (v.recorded_at = :at AND v.id < :key))");
        }
        StringBuilder sql = new StringBuilder(RECORDS);
        appendWhere(sql, conditions);
        sql.append(" ORDER BY v.recorded_at DESC, v.id DESC");
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        if (spansAllowed(filter)) {
            return InLists.firstRows(allowedChunks(filter), chunk -> fetchRecords(limitedSql, filter, maxRows, after, chunk),
                    ORDER, maxRows.value() + 1);
        }
        return fetchRecords(limitedSql, filter, maxRows, after, null);
    }

    private List<Row> fetchRecords(String limitedSql, Filter filter, MaxRows maxRows, @Nullable Cursor after,
            @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindRecords(
                jdbc.sql(limitedSql).param("row_count", maxRows.value() + 1),
                filter, filter.show(), allowedChunk);
        if (after != null) {
            spec = spec.param("at", UtcTime.toDb(after.at()));
            if (!after.waiver()) {
                spec = spec.param("key", after.key());
            }
        }
        return spec.query((rs, _) -> record(rs)).list();
    }

    private List<Row> waivers(Filter filter, MaxRows maxRows, @Nullable Cursor after) {
        List<String> conditions = waiverConditions(filter);
        Long key = after != null && after.waiver() ? Long.valueOf(after.key()) : null;
        if (after != null) {
            if (after.waiver()) {
                conditions.add("(w.waived_at < :at OR (w.waived_at = :at AND w.history_id < :key))");
            } else {
                conditions.add("w.waived_at < :at");
            }
        }
        StringBuilder sql = new StringBuilder(WAIVERS);
        appendWhere(sql, conditions);
        sql.append(" ORDER BY w.waived_at DESC, w.history_id DESC");
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        if (spansAllowed(filter)) {
            return InLists.firstRows(allowedChunks(filter),
                    chunk -> fetchWaivers(limitedSql, filter, maxRows, after, key, chunk), ORDER, maxRows.value() + 1);
        }
        return fetchWaivers(limitedSql, filter, maxRows, after, key, null);
    }

    private List<Row> fetchWaivers(String limitedSql, Filter filter, MaxRows maxRows, @Nullable Cursor after,
            @Nullable Long key, @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindWaivers(jdbc.sql(limitedSql).param("row_count", maxRows.value() + 1),
                filter, allowedChunk);
        if (after != null) {
            spec = spec.param("at", UtcTime.toDb(after.at()));
            if (key != null) {
                spec = spec.param("key", key);
            }
        }
        return spec.query((rs, _) -> waiver(rs)).list();
    }

    private long countWaivers(Filter filter) {
        if (spansAllowed(filter)) {
            return InLists.sum(allowedChunks(filter),
                    chunk -> bindWaiverCounts(jdbc.sql(WAIVER_COUNTS_ALLOWED), filter, chunk).query(Long.class).single());
        }
        String sql = filter.project() != null ? WAIVER_COUNTS_PROJECT : WAIVER_COUNTS_ALL;
        return bindWaiverCounts(jdbc.sql(sql), filter, null).query(Long.class).single();
    }

    private static JdbcClient.StatementSpec bindWaiverCounts(JdbcClient.StatementSpec spec, Filter filter,
            @Nullable List<String> allowedChunk) {
        DeliverableTarget targetKind = filter.targetKind();
        if (targetKind != null) {
            VerificationRepository.column(targetKind);
        }
        JdbcClient.StatementSpec bound = spec
                .param("target", filter.targetId(), Types.VARCHAR)
                .param("kind", targetKind == null ? null : targetKind.name(), Types.VARCHAR)
                .param("actor", filter.actor(), Types.VARCHAR)
                .param("dateFrom", UtcTime.toDb(filter.from()), Types.TIMESTAMP)
                .param("dateUntil", UtcTime.toDb(filter.until()), Types.TIMESTAMP);
        if (filter.project() != null) {
            bound = bound.param("project", filter.project());
        } else if (allowedChunk != null) {
            bound = bound.param("allowedProjects", allowedChunk);
        }
        return bound;
    }

    private static List<String> recordConditions(Filter filter, @Nullable VerificationShow show) {
        List<String> conditions = new ArrayList<>();
        if (filter.project() != null) {
            conditions.add("v.project_id = :project");
        } else if (filter.allowedProjects() != null) {
            conditions.add("v.project_id IN (:allowedProjects)");
        }
        DeliverableTarget targetKind = filter.targetKind();
        if (filter.targetId() != null) {
            if (targetKind != null) {
                conditions.add("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t."
                        + VerificationRepository.column(targetKind) + " = :target)");
            } else {
                conditions.add("(EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id = :target) "
                        + "OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id = :target) "
                        + "OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id = :target))");
            }
        } else if (targetKind != null) {
            conditions.add("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t."
                    + VerificationRepository.column(targetKind) + " IS NOT NULL)");
        }
        if (filter.actor() != null) {
            conditions.add("v.created_by = :actor");
        }
        if (filter.from() != null) {
            conditions.add("v.recorded_at >= :dateFrom");
        }
        if (filter.until() != null) {
            conditions.add("v.recorded_at < :dateUntil");
        }
        if (show == VerificationShow.PASS || show == VerificationShow.FAIL) {
            conditions.add("v.verdict = :verdict");
            conditions.add("NOT " + RETRACTED);
        } else if (show == VerificationShow.RETRACTED) {
            conditions.add(RETRACTED);
        }
        if (filter.latestOnly()) {
            conditions.add("NOT " + RETRACTED);
            conditions.add(latestOfTargetPredicate(filter));
        }
        return conditions;
    }

    private static List<String> waiverConditions(Filter filter) {
        List<String> conditions = new ArrayList<>();
        if (filter.project() != null) {
            conditions.add("w.project_id = :project");
        } else if (filter.allowedProjects() != null) {
            conditions.add("w.project_id IN (:allowedProjects)");
        }
        if (filter.targetId() != null) {
            conditions.add("w.target_id = :target");
        }
        DeliverableTarget targetKind = filter.targetKind();
        if (targetKind != null) {
            VerificationRepository.column(targetKind);
            conditions.add("w.target_entity = :kind");
        }
        if (filter.actor() != null) {
            conditions.add("w.waived_by = :actor");
        }
        if (filter.from() != null) {
            conditions.add("w.waived_at >= :dateFrom");
        }
        if (filter.until() != null) {
            conditions.add("w.waived_at < :dateUntil");
        }
        return conditions;
    }

    /** Appends the conditions, each one of the fixed fragments above, joined with AND; nothing when there is none. */
    private static void appendWhere(StringBuilder sql, List<String> conditions) {
        if (!conditions.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", conditions));
        }
    }

    private static JdbcClient.StatementSpec bindRecords(JdbcClient.StatementSpec spec, Filter filter,
            @Nullable VerificationShow show, @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec bound = bindCommon(spec, filter, allowedChunk);
        return show == VerificationShow.PASS || show == VerificationShow.FAIL ? bound.param("verdict", show.name()) : bound;
    }

    private static JdbcClient.StatementSpec bindWaivers(JdbcClient.StatementSpec spec, Filter filter,
            @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec bound = bindCommon(spec, filter, allowedChunk);
        DeliverableTarget targetKind = filter.targetKind();
        return targetKind == null ? bound : bound.param("kind", targetKind.name());
    }

    private static JdbcClient.StatementSpec bindCommon(JdbcClient.StatementSpec spec, Filter filter,
            @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec bound = spec;
        if (filter.project() != null) {
            bound = bound.param("project", filter.project());
        } else if (allowedChunk != null) {
            bound = bound.param("allowedProjects", allowedChunk);
        }
        if (filter.targetId() != null) {
            bound = bound.param("target", filter.targetId());
        }
        if (filter.actor() != null) {
            bound = bound.param("actor", filter.actor());
        }
        if (filter.from() != null) {
            bound = bound.param("dateFrom", UtcTime.toDb(filter.from()));
        }
        if (filter.until() != null) {
            bound = bound.param("dateUntil", UtcTime.toDb(filter.until()));
        }
        return bound;
    }

    private static Row record(ResultSet rs) throws SQLException {
        return new Row(false, Objects.requireNonNull(UtcTime.read(rs, "recorded_at")), rs.getString("id"), 0,
                rs.getString("project_id"), VerificationVerdict.valueOf(rs.getString("verdict")),
                rs.getLong("retracted") > 0, rs.getString("created_by"), UtcTime.read(rs, "performed_at"),
                rs.getInt("items"), rs.getInt("passed"), rs.getInt("failed"), rs.getInt("na"),
                rs.getInt("evidence"), null, null, null, null);
    }

    private static Row waiver(ResultSet rs) throws SQLException {
        return new Row(true, Objects.requireNonNull(UtcTime.read(rs, "waived_at")), null, rs.getLong("history_id"),
                rs.getString("project_id"), null, false, rs.getString("waived_by"), null, 0, 0, 0, 0, 0,
                DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("to_state"), rs.getString("reason"));
    }
}
