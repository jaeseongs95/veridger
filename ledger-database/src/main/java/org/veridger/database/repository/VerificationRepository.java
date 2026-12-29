// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.MaxRows;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.HasVisibleText;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * The verification records of the issues, specifications and tasks: written once and never changed (the application account has
 * no UPDATE or DELETE right on these tables, and no statement here changes a row). A retraction and a waiver are rows of their
 * own. Like every repository it joins the transaction of its caller and opens none.
 *
 * <p>The target of a record is named by the column of its kind: {@code ISSUE} is {@code issue_id}, {@code SPEC} is
 * {@code spec_id}, {@code TASK} is {@code task_id}; the column name is chosen from that fixed set, never from the input.
 */
@Repository
@Validated
public class VerificationRepository {

    /** One record as it is stored. */
    public record Stored(String id, String projectId, @Positive long verNo, VerificationVerdict verdict,
            @HasVisibleText(multiLine = true) String methodSummary,
            @HasVisibleText(multiLine = true, optional = true) @Nullable String environment, Instant performedAt, Instant recordedAt,
            String createdBy) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when(performedAt.isAfter(recordedAt), "performed_at", ValidationReason.MUST_NOT_BE_IN_FUTURE).list();
        }
    }

    /** One target of a record: {@code ISSUE}, {@code SPEC} or {@code TASK} and its id. */
    public record Target(DeliverableTarget entity, String id) {
    }

    /** One check item of a record, numbered from 1 in the order it was given, with optional work rule reference. */
    public record Item(@Positive int no, @HasVisibleText(multiLine = true) String what,
            @HasVisibleText(multiLine = true, optional = true) @Nullable String how,
            @HasVisibleText(multiLine = true, optional = true) @Nullable String expected,
            @HasVisibleText(multiLine = true, optional = true) @Nullable String actual,
            CheckOutcome outcome, @Nullable String ruleId, @Positive @Nullable Long ruleVerNo) implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when((ruleId == null) != (ruleVerNo == null), "rule_ver_no", ValidationReason.REQUIRED_WHEN_SET, "rule_id").list();
        }

        public Item(int no, String what, @Nullable String how, @Nullable String expected, @Nullable String actual,
                CheckOutcome outcome) {
            this(no, what, how, expected, actual, outcome, null, null);
        }
    }

    /** The retraction of a record: the correction row that retracted it, why, by whom and when. */
    public record Retraction(String verificationId, long historyId, @HasVisibleText(multiLine = true) String reason,
            String retractedBy, Instant retractedAt) {
    }

    /** A completion without a passing verification, with the reason the author gave. */
    public record Waiver(long historyId, String projectId, DeliverableTarget targetEntity, String targetId, String toState,
            @HasVisibleText(multiLine = true) String reason, String waivedBy, Instant waivedAt) {
    }

    /** The latest standing record of a target ({@link #latestStanding(DeliverableTarget, String)}). */
    public record Latest(String id, VerificationVerdict verdict, long verNo) {
    }

    /** One record of a target in short, with whether it is retracted and the counts of its items. */
    public record Summary(String id, VerificationVerdict verdict, Instant performedAt, Instant recordedAt,
            String createdBy, boolean retracted, int items, int passed, int failed, int notApplicable) {
    }

    /** The counts of the items of the record {@code v} by their outcome: {@code passed}, {@code failed} and {@code na}. */
    static final String ITEM_COUNTS = itemCount(CheckOutcome.PASS) + " AS passed, " + itemCount(CheckOutcome.FAIL)
            + " AS failed, " + itemCount(CheckOutcome.NA) + " AS na";

    private static String itemCount(CheckOutcome outcome) {
        return "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id AND i.outcome = "
                + StateParameters.of(outcome) + ")";
    }

    private static final String SUMMARY_SELECT = "SELECT v.id, v.verdict, v.performed_at, v.recorded_at, v.created_by, v.ver_no, "
            + "(SELECT COUNT(*) FROM verification_retraction r WHERE r.verification_id = v.id) AS retracted, "
            + "(SELECT COUNT(*) FROM verification_item i WHERE i.verification_id = v.id) AS items, "
            + ITEM_COUNTS + " FROM verification v";

    private static final String SUMMARY_COLUMNS = SUMMARY_SELECT
            + " JOIN verification_target t ON t.verification_id = v.id WHERE ";

    /**
     * Global recording order across projects: the creation history row id is monotonic across every project even when a
     * free-text task or specification moves to another project whose {@code ver_no} counter is lower; an unflushed row in
     * the current batch has no creation history row yet and sorts newest.
     */
    private static final String GLOBAL_ORDER = globalOrder("(SELECT MIN(h.id) FROM history h "
            + "WHERE h.entity = " + StateParameters.of(HistoryEntity.VERIFICATION) + " AND h.entity_id = v.id AND h.op = "
            + StateParameters.of(HistoryOp.CREATE) + ")");

    /** The global recording order of the records {@code v}, whose creation history row {@code creationId} reads. */
    static String globalOrder(String creationId) {
        return "COALESCE(" + creationId + ", 9223372036854775807) DESC, v.recorded_at DESC, v.ver_no DESC, v.id DESC";
    }

    /** Joins the retraction, at most one, of each record {@code v} for {@link #STANDING}. */
    static final String WITH_RETRACTION = " LEFT JOIN verification_retraction r ON r.verification_id = v.id";

    /**
     * Whether the record {@code v} stands. A passing record that was retracted does not. A failed one stands also when it was
     * retracted: taking a failure back is no check that passed, so only a newer passing record takes its place.
     */
    static final String STANDING = "(r.verification_id IS NULL OR v.verdict = " + StateParameters.of(VerificationVerdict.FAIL)
            + ")";

    /** The fixed statement that adds the target row of each target kind. */
    private static final Map<DeliverableTarget, String> TARGET_INSERTS = Map.of(
            DeliverableTarget.ISSUE, "INSERT INTO verification_target (link_key, verification_id, issue_id) VALUES (:key, :ver, :target)",
            DeliverableTarget.SPEC, "INSERT INTO verification_target (link_key, verification_id, spec_id) VALUES (:key, :ver, :target)",
            DeliverableTarget.TASK, "INSERT INTO verification_target (link_key, verification_id, task_id) VALUES (:key, :ver, :target)");

    /** The fixed statement that counts the target rows of one target of each target kind. */
    private static final Map<DeliverableTarget, String> TARGET_COUNTS = Map.of(
            DeliverableTarget.ISSUE, "SELECT COUNT(*) FROM verification_target WHERE issue_id = :target",
            DeliverableTarget.SPEC, "SELECT COUNT(*) FROM verification_target WHERE spec_id = :target",
            DeliverableTarget.TASK, "SELECT COUNT(*) FROM verification_target WHERE task_id = :target");

    /** The fixed statement that finds the records of some targets of each target kind. */
    private static final Map<DeliverableTarget, String> TARGET_RECORDS = Map.of(
            DeliverableTarget.ISSUE, "SELECT DISTINCT verification_id FROM verification_target WHERE issue_id IN (:ids)",
            DeliverableTarget.SPEC, "SELECT DISTINCT verification_id FROM verification_target WHERE spec_id IN (:ids)",
            DeliverableTarget.TASK, "SELECT DISTINCT verification_id FROM verification_target WHERE task_id IN (:ids)");

    private static final String AUTHORS = "SELECT created_by AS author FROM verification"
            + " UNION SELECT waived_by FROM verification_waiver ORDER BY author";
    private static final String AUTHORS_OF_PROJECT = "SELECT created_by AS author FROM verification WHERE project_id = :project"
            + " UNION SELECT waived_by FROM verification_waiver WHERE project_id = :project ORDER BY author";

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public VerificationRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    private static final Comparator<Target> TARGET_ORDER = Comparator.comparing(Target::id, IdOrder.BY_NUMBER);

    /** The column of a target kind. */
    static String column(DeliverableTarget entity) {
        return switch (entity) {
            case ISSUE -> "issue_id";
            case SPEC -> "spec_id";
            case TASK -> "task_id";
        };
    }

    /** The fixed statement of a target kind. */
    private static String ofKind(Map<DeliverableTarget, String> statements, DeliverableTarget entity) {
        return Objects.requireNonNull(statements.get(entity));
    }

    /** Writes a record with its targets, items and evidence attachments. */
    public void insert(@Valid Stored record, List<Target> targets, List<@Valid Item> items, Collection<String> attachmentIds) {
        jdbc.sql("INSERT INTO verification (id, project_id, ver_no, verdict, method_summary, environment, performed_at, "
                + "recorded_at, created_by) VALUES (:id, :project, :no, :verdict, :method, :environment, :performed, :recorded, "
                + ":by)")
                .param("id", record.id()).param("project", record.projectId()).param("no", record.verNo())
                .param("verdict", record.verdict().name()).param("method", record.methodSummary())
                .param("environment", record.environment()).param("performed", UtcTime.toDb(record.performedAt()))
                .param("recorded", UtcTime.toDb(record.recordedAt())).param("by", record.createdBy()).update();
        for (Target target : targets) {
            jdbc.sql(ofKind(TARGET_INSERTS, target.entity()))
                    .param("key", record.id() + "|" + target.id()).param("ver", record.id()).param("target", target.id())
                    .update();
        }
        for (Item item : items) {
            jdbc.sql("INSERT INTO verification_item (verification_id, item_no, what_text, how_text, expected_text, actual_text, "
                    + "outcome, rule_id, rule_ver_no) VALUES (:ver, :no, :what, :how, :expected, :actual, :outcome, :ruleId, :ruleVerNo)")
                    .param("ver", record.id()).param("no", item.no()).param("what", item.what()).param("how", item.how())
                    .param("expected", item.expected()).param("actual", item.actual())
                    .param("outcome", item.outcome().name())
                    .param("ruleId", item.ruleId())
                    .param("ruleVerNo", item.ruleVerNo())
                    .update();
        }
        for (String attachment : attachmentIds) {
            jdbc.sql("INSERT INTO verification_evidence (verification_id, attachment_id) VALUES (:ver, :attachment)")
                    .param("ver", record.id()).param("attachment", attachment).update();
        }
    }

    /** Writes the retraction of a record (a record has at most one: a second one fails on the primary key). */
    public void insertRetraction(@Valid Retraction retraction) {
        jdbc.sql("INSERT INTO verification_retraction (verification_id, history_id, reason, retracted_by, retracted_at) "
                + "VALUES (:ver, :history, :reason, :by, :at)")
                .param("ver", retraction.verificationId()).param("history", retraction.historyId())
                .param("reason", retraction.reason()).param("by", retraction.retractedBy())
                .param("at", UtcTime.toDb(retraction.retractedAt())).update();
    }

    /** Writes the waiver of a completion, keyed by its transition history row. */
    public void insertWaiver(@Valid Waiver waiver) {
        jdbc.sql("INSERT INTO verification_waiver (history_id, project_id, target_entity, target_id, to_state, reason, waived_by, "
                + "waived_at) VALUES (:history, :project, :entity, :target, :state, :reason, :by, :at)")
                .param("history", waiver.historyId()).param("project", waiver.projectId())
                .param("entity", waiver.targetEntity().name()).param("target", waiver.targetId())
                .param("state", waiver.toState())
                .param("reason", waiver.reason()).param("by", waiver.waivedBy()).param("at", UtcTime.toDb(waiver.waivedAt()))
                .update();
    }

    public Optional<Stored> find(String id) {
        return jdbc.sql("SELECT id, project_id, ver_no, verdict, method_summary, environment, performed_at, recorded_at, "
                + "created_by FROM verification WHERE id = :id").param("id", id).query((rs, _) -> stored(rs)).optional();
    }

    /** The targets of a record, in the order of their numbers ({@link IdOrder#BY_NUMBER}). */
    public List<Target> targets(String id) {
        return jdbc.sql("SELECT issue_id, spec_id, task_id FROM verification_target WHERE verification_id = :id")
                .param("id", id).query((rs, _) -> target(rs)).list().stream().sorted(TARGET_ORDER).toList();
    }

    public List<Item> items(String id) {
        return jdbc.sql("SELECT item_no, what_text, how_text, expected_text, actual_text, outcome, rule_id, rule_ver_no "
                + "FROM verification_item WHERE verification_id = :id ORDER BY item_no").param("id", id)
                .query((rs, _) -> new Item(rs.getInt("item_no"), rs.getString("what_text"), rs.getString("how_text"),
                        rs.getString("expected_text"), rs.getString("actual_text"),
                        CheckOutcome.valueOf(rs.getString("outcome")), rs.getString("rule_id"),
                        rs.getObject("rule_ver_no") == null ? null : rs.getLong("rule_ver_no")))
                .list();
    }

    public List<String> evidence(String id) {
        return jdbc.sql("SELECT attachment_id FROM verification_evidence WHERE verification_id = :id ORDER BY attachment_id")
                .param("id", id).query((rs, _) -> rs.getString(1)).list();
    }

    public Optional<Retraction> retraction(String id) {
        return jdbc.sql("SELECT verification_id, history_id, reason, retracted_by, retracted_at FROM verification_retraction "
                + "WHERE verification_id = :id").param("id", id)
                .query((rs, _) -> new Retraction(rs.getString("verification_id"), rs.getLong("history_id"),
                        rs.getString("reason"), rs.getString("retracted_by"),
                        Objects.requireNonNull(UtcTime.read(rs, "retracted_at"))))
                .optional();
    }

    /** The latest record of a target that stands ({@link #STANDING}), in global recording order across projects. */
    public Optional<Latest> latestStanding(DeliverableTarget entity, String targetId) {
        return latestStanding(entity, targetId, List.of());
    }

    /**
     * The latest record of a target that stands once the records {@code retractedIds} are retracted too: they were retracted
     * earlier in the same {@code ledger_batch}, which writes their retraction rows at its end.
     */
    public Optional<Latest> latestStanding(DeliverableTarget entity, String targetId,
            @Nullable Collection<String> retractedIds) {
        List<String> retracted = retractedIds == null ? List.of() : List.copyOf(retractedIds);
        StringBuilder sql = new StringBuilder(
                "SELECT v.id, v.verdict, v.ver_no FROM verification v JOIN verification_target t ON t.verification_id = v.id"
                        + WITH_RETRACTION + " WHERE t.").append(column(entity)).append(" = :target AND ").append(STANDING);
        if (!retracted.isEmpty()) {
            sql.append(" AND (v.id NOT IN (:retracted) OR v.verdict = ").append(StateParameters.of(VerificationVerdict.FAIL))
                    .append(")");
        }
        sql.append(" ORDER BY ").append(GLOBAL_ORDER);
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count"))
                .param("target", targetId).param("row_count", 1);
        if (!retracted.isEmpty()) {
            spec = spec.param("retracted", retracted);
        }
        return spec.query((rs, _) -> new Latest(rs.getString("id"), VerificationVerdict.valueOf(rs.getString("verdict")),
                rs.getLong("ver_no"))).optional();
    }

    private static String byId() {
        return SUMMARY_SELECT + " WHERE v.id = :id";
    }

    /** Direct primary-key summary lookup of one record without scanning the target's history. */
    public Optional<Summary> summaryById(String id) {
        return jdbc.sql(byId())
                .param("id", id)
                .query((rs, _) -> summary(rs))
                .optional();
    }

    /** The newest records of a target, retracted ones included, newest first in global recording order. */
    public List<Summary> recent(DeliverableTarget entity, String targetId, MaxRows maxRows) {
        String sql = SUMMARY_COLUMNS + "t." + column(entity) + " = :target ORDER BY " + GLOBAL_ORDER;
        return jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")).param("target", targetId)
                .param("row_count", maxRows.value()).query((rs, _) -> summary(rs)).list();
    }

    /**
     * Newest records sharing at least one of {@code targets}, newest first by {@code recorded_at} then {@code id},
     * using at most one chunked query per target kind instead of per-target loops.
     */
    public List<Summary> recentForTargets(@Nullable Collection<Target> targets, MaxRows maxRows) {
        Map<DeliverableTarget, Set<String>> idsByKind = new EnumMap<>(DeliverableTarget.class);
        for (Target target : Objects.requireNonNullElse(targets, List.<Target>of())) {
            idsByKind.computeIfAbsent(target.entity(), _ -> new LinkedHashSet<>()).add(target.id());
        }
        Map<String, Summary> byId = new LinkedHashMap<>();
        idsByKind.forEach((kind, ids) -> collectRecentByColumn(column(kind), ids, maxRows.value(), byId));
        return byId.values().stream()
                .sorted(Comparator.comparing(Summary::recordedAt, Comparator.reverseOrder())
                        .thenComparing(Summary::id, Comparator.reverseOrder()))
                .limit(maxRows.value())
                .toList();
    }

    private void collectRecentByColumn(String columnName, Set<String> targetIds, int limit, Map<String, Summary> out) {
        String limited = sqlBuilder.applyLimit(SUMMARY_SELECT
                + " WHERE EXISTS (SELECT 1 FROM verification_target t WHERE t.verification_id = v.id AND t."
                + columnName + " IN (:ids)) ORDER BY v.recorded_at DESC, v.id DESC", ":row_count");
        for (List<String> chunk : InLists.chunks(targetIds)) {
            jdbc.sql(limited)
                    .param("ids", chunk)
                    .param("row_count", limit)
                    .query((rs, _) -> summary(rs))
                    .list()
                    .forEach(s -> out.putIfAbsent(s.id(), s));
        }
    }

    /** How many records share at least one of {@code targets}, retracted ones included; a record of several counts once. */
    public long countForTargets(Collection<Target> targets) {
        Map<DeliverableTarget, Set<String>> idsByKind = new EnumMap<>(DeliverableTarget.class);
        for (Target target : targets) {
            idsByKind.computeIfAbsent(target.entity(), _ -> new LinkedHashSet<>()).add(target.id());
        }
        Set<String> records = new HashSet<>();
        idsByKind.forEach((kind, ids) -> {
            for (List<String> chunk : InLists.chunks(ids)) {
                records.addAll(jdbc.sql(ofKind(TARGET_RECORDS, kind)).param("ids", chunk).query((rs, _) -> rs.getString(1)).list());
            }
        });
        return records.size();
    }

    /** The method summaries of the records {@code ids}, by record id. */
    public Map<String, String> methodSummaries(Collection<String> ids) {
        Map<String, String> methods = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(new LinkedHashSet<>(ids))) {
            jdbc.sql("SELECT id, method_summary FROM verification WHERE id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("id"), rs.getString("method_summary")))
                    .list()
                    .forEach(row -> methods.put(row.getKey(), row.getValue()));
        }
        return methods;
    }

    /** Who recorded a verification or waived one, of {@code project} or of every project when it is null. */
    public List<String> authors(@Nullable String project) {
        if (project == null) {
            return jdbc.sql(AUTHORS).query((rs, _) -> rs.getString(1)).list();
        }
        return jdbc.sql(AUTHORS_OF_PROJECT).param("project", project).query((rs, _) -> rs.getString(1)).list();
    }

    /** How many records a target has, retracted ones included. */
    public long countFor(DeliverableTarget entity, String targetId) {
        return jdbc.sql(ofKind(TARGET_COUNTS, entity))
                .param("target", targetId).query(Long.class).single();
    }

    /** The waivers of a target, newest first. */
    public List<Waiver> waivers(DeliverableTarget entity, String targetId) {
        Objects.requireNonNull(entity, "entity");
        return jdbc.sql("SELECT history_id, project_id, target_entity, target_id, to_state, reason, waived_by, waived_at "
                + "FROM verification_waiver WHERE target_entity = :entity AND target_id = :target ORDER BY history_id DESC")
                .param("entity", entity.name()).param("target", targetId).query((rs, _) -> waiver(rs)).list();
    }

    /** The waiver of one completion, by its transition history row. */
    public Optional<Waiver> waiver(long historyId) {
        return jdbc.sql("SELECT history_id, project_id, target_entity, target_id, to_state, reason, waived_by, waived_at "
                + "FROM verification_waiver WHERE history_id = :history").param("history", historyId)
                .query((rs, _) -> waiver(rs)).optional();
    }

    /**
     * The history row of the last return of reported work by a reviewer (a {@code RESOLVED} issue back to {@code OPEN}, a
     * {@code COMPLETED} task back to {@code ACTIVE}), or empty when the work was never returned.
     */
    public OptionalLong lastReturn(DeliverableTarget entity, String targetId) {
        Objects.requireNonNull(entity, "entity");
        String from = entity == DeliverableTarget.ISSUE ? IssueStatus.RESOLVED.name() : TaskState.COMPLETED.name();
        String to = entity == DeliverableTarget.ISSUE ? IssueStatus.OPEN.name() : TaskState.ACTIVE.name();
        Optional<Long> id = jdbc.sql("SELECT MAX(id) FROM history WHERE entity = :entity AND entity_id = :target AND op = :operation "
                + "AND from_state = :from AND to_state = :to AND login = :login AND source_ref IS NULL")
                .param("entity", entity.name()).param("target", targetId).param("operation", HistoryOp.TRANSITION.name())
                .param("from", from).param("to", to)
                .param("login", Channel.REVIEWER.login()).query(Long.class).optional();
        return id.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }

    /** The history row that created a record, or empty while it is not written yet (a batch writes its history last). */
    public OptionalLong creation(String verificationId) {
        Optional<Long> id = jdbc.sql("SELECT MIN(id) FROM history WHERE entity = :entity AND entity_id = :id "
                + "AND op = :operation").param("entity", HistoryEntity.VERIFICATION.name()).param("id", verificationId)
                .param("operation", HistoryOp.CREATE.name()).query(Long.class).optional();
        return id.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }

    /** Whether the project requires a passing verification record for the completion of its issues and tasks. */
    public boolean verifyRequired(String projectId) {
        return jdbc.sql("SELECT verify_required FROM project WHERE id = :project").param("project", projectId)
                .query(Integer.class).optional().map(value -> value != 0).orElse(true);
    }

    /** The ids of the projects whose rule is off. */
    public java.util.Set<String> projectsWithoutVerification() {
        return new java.util.TreeSet<>(jdbc.sql("SELECT id FROM project WHERE verify_required = 0")
                .query((rs, _) -> rs.getString(1)).list());
    }

    /** Turns the rule of a project on or off; true when the project exists. */
    public boolean setVerifyRequired(String projectId, boolean required) {
        return jdbc.sql("UPDATE project SET verify_required = :value WHERE id = :project").param("value", required ? 1 : 0)
                .param("project", projectId).update() == 1;
    }

    private static Stored stored(ResultSet rs) throws SQLException {
        return new Stored(rs.getString("id"), rs.getString("project_id"), rs.getLong("ver_no"),
                VerificationVerdict.valueOf(rs.getString("verdict")),
                rs.getString("method_summary"), rs.getString("environment"),
                Objects.requireNonNull(UtcTime.read(rs, "performed_at")),
                Objects.requireNonNull(UtcTime.read(rs, "recorded_at")), rs.getString("created_by"));
    }

    static Target target(ResultSet rs) throws SQLException {
        String issue = rs.getString("issue_id");
        if (issue != null) {
            return new Target(DeliverableTarget.ISSUE, issue);
        }
        String spec = rs.getString("spec_id");
        return spec != null ? new Target(DeliverableTarget.SPEC, spec)
                : new Target(DeliverableTarget.TASK, rs.getString("task_id"));
    }

    static Summary summary(ResultSet rs) throws SQLException {
        return new Summary(rs.getString("id"), VerificationVerdict.valueOf(rs.getString("verdict")),
                Objects.requireNonNull(UtcTime.read(rs, "performed_at")),
                Objects.requireNonNull(UtcTime.read(rs, "recorded_at")), rs.getString("created_by"),
                rs.getLong("retracted") > 0,
                rs.getInt("items"), rs.getInt("passed"), rs.getInt("failed"), rs.getInt("na"));
    }

    static Waiver waiver(ResultSet rs) throws SQLException {
        return new Waiver(rs.getLong("history_id"), rs.getString("project_id"),
                DeliverableTarget.valueOf(rs.getString("target_entity")),
                rs.getString("target_id"), rs.getString("to_state"), rs.getString("reason"), rs.getString("waived_by"),
                Objects.requireNonNull(UtcTime.read(rs, "waived_at")));
    }

    /** The targets of several records at once, keyed by record id, those of a record in the order of {@link #targets}. */
    public Map<String, List<Target>> targetsOf(Collection<String> ids) {
        Map<String, List<Target>> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT verification_id, issue_id, spec_id, task_id FROM verification_target WHERE verification_id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("verification_id"), target(rs))).list()
                    .forEach(row -> out.computeIfAbsent(row.getKey(), _ -> new ArrayList<>()).add(row.getValue()));
        }
        out.values().forEach(targets -> targets.sort(TARGET_ORDER));
        return out;
    }
}
