// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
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
    public record Filter(String project, String targetId, DeliverableTarget targetKind, VerificationShow show,
            String actor, Instant from, Instant until, boolean latestOnly, Set<String> allowedProjects) {

        public static final Filter NONE = new Filter(null, null, null, null, null, null, null);

        public Filter(String project, String targetId, DeliverableTarget targetKind, VerificationShow show,
                String actor, Instant from, Instant until) {
            this(project, targetId, targetKind, show, actor, from, until, false, null);
        }

        public Filter(String project, String targetId, DeliverableTarget targetKind, VerificationShow show,
                String actor, Instant from, Instant until, boolean latestOnly) {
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
    public record Row(boolean waiver, Instant at, String id, long historyId, String projectId,
            VerificationVerdict verdict, boolean retracted, String actor, Instant performedAt, int items, int passed,
            int failed, int notApplicable, int evidence, DeliverableTarget targetEntity, String targetId,
            String toState, String reason) {

        public Cursor cursor() {
            return new Cursor(at, waiver, waiver ? Long.toString(historyId) : id);
        }
    }

    private static final Comparator<Row> ORDER = Comparator.comparing(Row::at, Comparator.reverseOrder())
            .thenComparing(row -> row.waiver() ? 0 : 1)
            .thenComparing((a, b) -> a.waiver() ? Long.compare(b.historyId(), a.historyId()) : b.id().compareTo(a.id()));

    private static final String RECORDS = "SELECT v.id, v.project_id, v.verdict, v.created_by, v.performed_at, v.recorded_at, "
            + "(SELECT COUNT(*) FROM verification_retraction r WHERE r.verification_id = v.id) AS retracted, "
            + "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id) AS items, "
            + "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id AND i.outcome = 'PASS') AS passed, "
            + "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id AND i.outcome = 'FAIL') AS failed, "
            + "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id AND i.outcome = 'NA') AS na, "
            + "(SELECT COUNT(*) FROM verification_evidence e WHERE e.verification_id = v.id) AS evidence "
            + "FROM verification v";

    private static final String WAIVERS = "SELECT w.history_id, w.project_id, w.target_entity, w.target_id, w.to_state, "
            + "w.reason, w.waived_by, w.waived_at FROM verification_waiver w";

    private static final String RETRACTED = "EXISTS (SELECT 1 FROM verification_retraction r WHERE r.verification_id = v.id)";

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
                + "LEFT JOIN history h2 ON h2.entity = 'VERIFICATION' AND h2.entity_id = t2.verification_id AND h2.op = 'CREATE' "
                + "WHERE " + targetGuard + " AND r2.verification_id IS NULL "
                + "GROUP BY t2." + targetCol + ") m "
                + "JOIN history h_win ON h_win.id = m.max_hid";
        String historylessFallback = "SELECT t3.verification_id FROM verification_target t3 "
                + "JOIN verification v3 ON v3.id = t3.verification_id "
                + "LEFT JOIN verification_retraction r3 ON r3.verification_id = t3.verification_id "
                + "LEFT JOIN history h3 ON h3.entity = 'VERIFICATION' AND h3.entity_id = t3.verification_id AND h3.op = 'CREATE' "
                + "WHERE " + fallbackGuard + " AND r3.verification_id IS NULL AND h3.id IS NULL "
                + "AND NOT EXISTS ("
                + "SELECT 1 FROM verification_target t4 "
                + "JOIN verification v4 ON v4.id = t4.verification_id "
                + "LEFT JOIN verification_retraction r4 ON r4.verification_id = t4.verification_id "
                + "LEFT JOIN history h4 ON h4.entity = 'VERIFICATION' AND h4.entity_id = t4.verification_id AND h4.op = 'CREATE' "
                + "WHERE t4." + targetCol + " = t3." + targetCol + " AND t4.verification_id <> t3.verification_id "
                + "AND r4.verification_id IS NULL AND h4.id IS NULL "
                + "AND (v4.recorded_at > v3.recorded_at "
                + "OR (v4.recorded_at = v3.recorded_at AND v4.ver_no > v3.ver_no) "
                + "OR (v4.recorded_at = v3.recorded_at AND v4.ver_no = v3.ver_no AND v4.id > v3.id)))";
        return historyWinner + " UNION ALL " + historylessFallback;
    }

    /**
     * The record is the latest standing record of one of its targets (of those the filter names, when it names a target or a
     * kind): no non-retracted record of the same target (in any project, in global recording order) was created later.
     */
    private static String latestOfTargetPredicate(Filter filter) {
        boolean singleTarget = filter.targetId() != null;
        if (filter.targetKind() != null) {
            return "v.id IN (" + latestIdsForColumn(VerificationRepository.column(filter.targetKind()), singleTarget) + ")";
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
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** A page of the rows that match, newest first, after {@code after} (none: the first page). */
    public KeysetPage<Row> page(Filter filter, MaxRows maxRows, Cursor after) {
        if (isEmptyScope(filter)) {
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
        if (isEmptyScope(filter)) {
            return new Counts(0, 0, 0, 0);
        }
        Filter all = new Filter(filter.project(), filter.targetId(), filter.targetKind(), null, filter.actor(), filter.from(),
                filter.until(), filter.latestOnly(), filter.allowedProjects());
        StringBuilder sql = new StringBuilder(
                "SELECT COALESCE(SUM(CASE WHEN vr.verification_id IS NULL AND v.verdict = 'PASS' THEN 1 ELSE 0 END), 0) AS passed, "
                        + "COALESCE(SUM(CASE WHEN vr.verification_id IS NULL AND v.verdict = 'FAIL' THEN 1 ELSE 0 END), 0) AS failed, "
                        + "COALESCE(SUM(CASE WHEN vr.verification_id IS NOT NULL THEN 1 ELSE 0 END), 0) AS retracted "
                        + "FROM verification v LEFT JOIN verification_retraction vr ON vr.verification_id = v.id");
        appendWhere(sql, recordConditions(all, null));
        if (isMultiAllowed(all)) {
            long passed = 0;
            long failed = 0;
            long retracted = 0;
            for (List<String> chunk : allowedChunks(all.allowedProjects())) {
                long[] part = bindRecords(jdbc.sql(sql.toString()), all, null, chunk)
                        .query((rs, n) -> new long[] { rs.getLong("passed"), rs.getLong("failed"), rs.getLong("retracted") })
                        .single();
                passed += part[0];
                failed += part[1];
                retracted += part[2];
            }
            return new Counts(passed, failed, retracted, countWaivers(all));
        }
        long[] recordCounts = bindRecords(jdbc.sql(sql.toString()), all, null, null)
                .query((rs, n) -> new long[] { rs.getLong("passed"), rs.getLong("failed"), rs.getLong("retracted") })
                .single();
        return new Counts(recordCounts[0], recordCounts[1], recordCounts[2], countWaivers(all));
    }

    private static boolean isEmptyScope(Filter filter) {
        return filter.allowedProjects() != null
                && (filter.allowedProjects().isEmpty()
                        || (filter.project() != null && !filter.allowedProjects().contains(filter.project())));
    }

    private static boolean isMultiAllowed(Filter filter) {
        return filter.project() == null && filter.allowedProjects() != null;
    }

    private static List<List<String>> allowedChunks(Set<String> allowedProjects) {
        return InLists.chunks(allowedProjects.stream().sorted().toList());
    }

    /** The counts of a list by kind. */
    public record Counts(long passed, long failed, long retracted, long waived) {
    }

    private List<Row> records(Filter filter, MaxRows maxRows, Cursor after) {
        List<String> conditions = recordConditions(filter, filter.show());
        if (after != null) {
            conditions.add(after.waiver() ? "v.recorded_at <= :at" : "(v.recorded_at < :at OR (v.recorded_at = :at AND v.id < :key))");
        }
        StringBuilder sql = new StringBuilder(RECORDS);
        appendWhere(sql, conditions);
        sql.append(" ORDER BY v.recorded_at DESC, v.id DESC");
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        if (isMultiAllowed(filter)) {
            List<Row> out = new ArrayList<>();
            for (List<String> chunk : allowedChunks(filter.allowedProjects())) {
                out.addAll(fetchRecords(limitedSql, filter, maxRows, after, chunk));
            }
            return out;
        }
        return fetchRecords(limitedSql, filter, maxRows, after, null);
    }

    private List<Row> fetchRecords(String limitedSql, Filter filter, MaxRows maxRows, Cursor after,
            List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindRecords(jdbc.sql(limitedSql).param("row_count", maxRows.value() + 1),
                filter, filter.show(), allowedChunk);
        if (after != null) {
            spec = spec.param("at", UtcTime.toDb(after.at()));
            if (!after.waiver()) {
                spec = spec.param("key", after.key());
            }
        }
        return spec.query((rs, n) -> record(rs)).list();
    }

    private List<Row> waivers(Filter filter, MaxRows maxRows, Cursor after) {
        List<String> conditions = waiverConditions(filter);
        Long key = null;
        if (after != null) {
            if (after.waiver()) {
                key = Long.parseLong(after.key());
                conditions.add("(w.waived_at < :at OR (w.waived_at = :at AND w.history_id < :key))");
            } else {
                conditions.add("w.waived_at < :at");
            }
        }
        StringBuilder sql = new StringBuilder(WAIVERS);
        appendWhere(sql, conditions);
        sql.append(" ORDER BY w.waived_at DESC, w.history_id DESC");
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        if (isMultiAllowed(filter)) {
            List<Row> out = new ArrayList<>();
            for (List<String> chunk : allowedChunks(filter.allowedProjects())) {
                out.addAll(fetchWaivers(limitedSql, filter, maxRows, after, key, chunk));
            }
            return out;
        }
        return fetchWaivers(limitedSql, filter, maxRows, after, key, null);
    }

    private List<Row> fetchWaivers(String limitedSql, Filter filter, MaxRows maxRows, Cursor after, Long key,
            List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindWaivers(jdbc.sql(limitedSql).param("row_count", maxRows.value() + 1),
                filter, allowedChunk);
        if (after != null) {
            spec = spec.param("at", UtcTime.toDb(after.at()));
            if (key != null) {
                spec = spec.param("key", key);
            }
        }
        return spec.query((rs, n) -> waiver(rs)).list();
    }

    private long countWaivers(Filter filter) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM verification_waiver w");
        appendWhere(sql, waiverConditions(filter));
        if (isMultiAllowed(filter)) {
            long total = 0;
            for (List<String> chunk : allowedChunks(filter.allowedProjects())) {
                total += bindWaivers(jdbc.sql(sql.toString()), filter, chunk).query(Long.class).single();
            }
            return total;
        }
        return bindWaivers(jdbc.sql(sql.toString()), filter, null).query(Long.class).single();
    }

    private static List<String> recordConditions(Filter filter, VerificationShow show) {
        List<String> conditions = new ArrayList<>();
        if (filter.project() != null) {
            conditions.add("v.project_id = :project");
        } else if (filter.allowedProjects() != null) {
            conditions.add("v.project_id IN (:allowedProjects)");
        }
        if (filter.targetId() != null) {
            if (filter.targetKind() != null) {
                conditions.add("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t."
                        + VerificationRepository.column(filter.targetKind()) + " = :target)");
            } else {
                conditions.add("(EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.issue_id = :target) "
                        + "OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.spec_id = :target) "
                        + "OR EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t.task_id = :target))");
            }
        } else if (filter.targetKind() != null) {
            conditions.add("EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t."
                    + VerificationRepository.column(filter.targetKind()) + " IS NOT NULL)");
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
        if (filter.targetKind() != null) {
            VerificationRepository.column(filter.targetKind());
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
            VerificationShow show, List<String> allowedChunk) {
        JdbcClient.StatementSpec bound = bindCommon(spec, filter, allowedChunk);
        return show == VerificationShow.PASS || show == VerificationShow.FAIL ? bound.param("verdict", show.name()) : bound;
    }

    private static JdbcClient.StatementSpec bindWaivers(JdbcClient.StatementSpec spec, Filter filter,
            List<String> allowedChunk) {
        JdbcClient.StatementSpec bound = bindCommon(spec, filter, allowedChunk);
        return filter.targetKind() == null ? bound : bound.param("kind", filter.targetKind().name());
    }

    private static JdbcClient.StatementSpec bindCommon(JdbcClient.StatementSpec spec, Filter filter,
            List<String> allowedChunk) {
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
        return new Row(false, UtcTime.read(rs, "recorded_at"), rs.getString("id"), 0, rs.getString("project_id"),
                VerificationVerdict.valueOf(rs.getString("verdict")), rs.getLong("retracted") > 0,
                rs.getString("created_by"), UtcTime.read(rs, "performed_at"), rs.getInt("items"), rs.getInt("passed"),
                rs.getInt("failed"), rs.getInt("na"), rs.getInt("evidence"), null, null, null, null);
    }

    private static Row waiver(ResultSet rs) throws SQLException {
        return new Row(true, UtcTime.read(rs, "waived_at"), null, rs.getLong("history_id"), rs.getString("project_id"), null,
                false, rs.getString("waived_by"), null, 0, 0, 0, 0, 0,
                DeliverableTarget.valueOf(rs.getString("target_entity")), rs.getString("target_id"),
                rs.getString("to_state"), rs.getString("reason"));
    }
}
