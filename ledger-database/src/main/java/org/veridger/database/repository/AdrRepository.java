// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Adr;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.ProjectId;

/**
 * Architecture decision records ({@code adr}) and their links to issues, specifications and tasks ({@code adr_link}). A
 * record is written by an insert and then only by the conditional update of {@link #update}, which writes the next version
 * when the row still has the version that was read (optimistic locking); a record is never deleted. Like every repository it
 * joins the transaction of the service that calls it and opens none.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class AdrRepository {

    /**
     * The kinds of record an ADR links to; the token is the kind of the link and the prefix of its key, and the column holds the
     * id of the linked record in the link row.
     */
    @RequiredArgsConstructor
    public enum LinkKind {
        ISSUE("issue", "issue_id"),
        SPEC("spec", "spec_id"),
        TASK("task", "task_id");

        @Getter
        private final String token;
        private final String targetColumn;

        /** The key of the link row of {@code adr} to {@code target}: {@code <adr id>|<kind>:<target id>}. */
        public String key(AdrId adr, String target) {
            return adr.value() + "|" + token + ":" + target;
        }
    }

    /** A linked record as a page shows it: its kind, id, title and state, and its project now. */
    public record LinkedRecord(LinkKind kind, String id, String title, String state, String projectId) {
    }

    /** What a list is narrowed to: the project, the statuses (none means all) and a text in the id or the title. */
    public record Filter(ProjectId project, @Nullable Set<AdrStatus> statuses, @Nullable String text) {

        public Filter {
            statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
        }
    }

    private static final String COLUMNS = "id, project_id, adr_no, title, status, context_text, decision_text, "
            + "alternatives, consequences, decided_at, superseded_by, owner_actor_id, origin_ref, version, created_at, "
            + "updated_at, created_by";
    private static final String PAGE_SELECT = "SELECT " + COLUMNS + " FROM adr WHERE project_id = :project";
    private static final String COUNT_SELECT = "SELECT COUNT(*) FROM adr WHERE project_id = :project";
    private static final String STATUS_FILTER = " AND status IN (:statuses)";
    private static final String TEXT_FILTER =
            " AND (LOWER(title) LIKE LOWER(:text) ESCAPE '\\' OR LOWER(id) LIKE LOWER(:text) ESCAPE '\\')";
    private static final String BEFORE_FILTER = " AND adr_no < :before";
    private static final String PAGE_ORDER = " ORDER BY adr_no DESC";

    private static final String PAGE_BASE = PAGE_SELECT + PAGE_ORDER;
    private static final String PAGE_BEFORE = PAGE_SELECT + BEFORE_FILTER + PAGE_ORDER;
    private static final String PAGE_TEXT = PAGE_SELECT + TEXT_FILTER + PAGE_ORDER;
    private static final String PAGE_TEXT_BEFORE = PAGE_SELECT + TEXT_FILTER + BEFORE_FILTER + PAGE_ORDER;
    private static final String PAGE_STATUSES = PAGE_SELECT + STATUS_FILTER + PAGE_ORDER;
    private static final String PAGE_STATUSES_BEFORE = PAGE_SELECT + STATUS_FILTER + BEFORE_FILTER + PAGE_ORDER;
    private static final String PAGE_STATUSES_TEXT = PAGE_SELECT + STATUS_FILTER + TEXT_FILTER + PAGE_ORDER;
    private static final String PAGE_STATUSES_TEXT_BEFORE =
            PAGE_SELECT + STATUS_FILTER + TEXT_FILTER + BEFORE_FILTER + PAGE_ORDER;

    /** The other orders of a list. Records without a decision stand last, whichever way the decisions are ordered. */
    public enum Order {
        NUMBER_ASC(" AND adr_no > :before", " ORDER BY adr_no"),
        DECIDED_DESC(" AND (decided_at < :decided OR (decided_at = :decided AND adr_no < :before) OR decided_at IS NULL)",
                " ORDER BY CASE WHEN decided_at IS NULL THEN 1 ELSE 0 END, decided_at DESC, adr_no DESC"),
        DECIDED_ASC(" AND (decided_at > :decided OR (decided_at = :decided AND adr_no > :before) OR decided_at IS NULL)",
                " ORDER BY CASE WHEN decided_at IS NULL THEN 1 ELSE 0 END, decided_at, adr_no");

        private final String after;
        private final String orderBy;

        Order(String after, String orderBy) {
            this.after = after;
            this.orderBy = orderBy;
        }

        private String after(@Nullable Instant decided) {
            if (this == NUMBER_ASC || decided != null) {
                return after;
            }
            // after a record without a decision only other such records follow
            return " AND decided_at IS NULL AND adr_no " + (this == DECIDED_ASC ? ">" : "<") + " :before";
        }
    }

    /** The last row of a page in another order: its number and, for the order of the decisions, when it was decided. */
    public record Position(@Nullable Instant decidedAt, long number) {
    }

    private static final String COUNT_BASE = COUNT_SELECT;
    private static final String COUNT_TEXT = COUNT_SELECT + TEXT_FILTER;
    private static final String COUNT_STATUSES = COUNT_SELECT + STATUS_FILTER;
    private static final String COUNT_STATUSES_TEXT = COUNT_SELECT + STATUS_FILTER + TEXT_FILTER;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    /** Inserts a new record (version 0). */
    public void insert(@Valid Adr adr) {
        jdbc.sql("INSERT INTO adr (" + COLUMNS + ") VALUES (:id, :project, :no, :title, :status, :context, :decision, "
                + ":alternatives, :consequences, :decidedAt, :supersededBy, :owner, :originRef, :version, :createdAt, "
                + ":updatedAt, :createdBy)")
                .param("id", adr.id().value())
                .param("project", adr.projectId().value())
                .param("no", adr.id().number())
                .param("title", adr.title())
                .param("status", adr.status().name())
                .param("context", adr.context())
                .param("decision", adr.decision())
                .param("alternatives", adr.alternatives())
                .param("consequences", adr.consequences())
                .param("decidedAt", UtcTime.toDb(adr.decidedAt()))
                .param("supersededBy", adr.supersededByText())
                .param("owner", adr.ownerActorId())
                .param("originRef", adr.originRef())
                .param("version", adr.version())
                .param("createdAt", UtcTime.toDb(adr.createdAt()))
                .param("updatedAt", UtcTime.toDb(adr.updatedAt()))
                .param("createdBy", adr.createdBy())
                .update();
    }

    /**
     * Writes {@code after} over the row when the row still has {@code after.version()}, and gives the row the next version.
     *
     * @return false when the row has another version now (another write came first) and nothing was written
     */
    public boolean update(@Valid Adr after) {
        return jdbc.sql("UPDATE adr SET title = :title, status = :status, context_text = :context, "
                + "decision_text = :decision, alternatives = :alternatives, consequences = :consequences, "
                + "decided_at = :decidedAt, superseded_by = :supersededBy, owner_actor_id = :owner, "
                + "origin_ref = :originRef, updated_at = :updatedAt, version = :next "
                + "WHERE id = :id AND version = :version")
                .param("title", after.title())
                .param("status", after.status().name())
                .param("context", after.context())
                .param("decision", after.decision())
                .param("alternatives", after.alternatives())
                .param("consequences", after.consequences())
                .param("decidedAt", UtcTime.toDb(after.decidedAt()))
                .param("supersededBy", after.supersededByText())
                .param("owner", after.ownerActorId())
                .param("originRef", after.originRef())
                .param("updatedAt", UtcTime.toDb(after.updatedAt()))
                .param("next", after.version() + 1)
                .param("id", after.id().value())
                .param("version", after.version())
                .update() == 1;
    }

    public Optional<Adr> findById(AdrId id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM adr WHERE id = :id").param("id", id.value())
                .query((rs, _) -> map(rs)).optional();
    }

    /** The records of the ids, in the order of their numbers (unknown ids are left out). */
    public List<Adr> findAll(Collection<AdrId> ids) {
        List<Adr> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(ids.stream().map(AdrId::value).distinct().toList())) {
            out.addAll(jdbc.sql("SELECT " + COLUMNS + " FROM adr WHERE id IN (:ids)").param("ids", chunk)
                    .query((rs, _) -> map(rs)).list());
        }
        out.sort(Comparator.comparingLong(adr -> adr.id().number()));
        return out;
    }

    /** All records of a project in the order of their numbers. */
    public List<Adr> ofProject(ProjectId project) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM adr WHERE project_id = :project ORDER BY adr_no")
                .param("project", project.value()).query((rs, _) -> map(rs)).list();
    }

    /** What names a record where one is chosen. */
    public record Named(String id, String title) {
    }

    /** The id and title of all records of a project in the order of their numbers, without their texts. */
    public List<Named> namesOfProject(ProjectId project) {
        return jdbc.sql("SELECT id, title FROM adr WHERE project_id = :project ORDER BY adr_no")
                .param("project", project.value()).query((rs, _) -> new Named(rs.getString(1), rs.getString(2))).list();
    }

    /** The records that {@code id} superseded (the rows that name it), in the order of their numbers. */
    public List<Adr> supersededBy(AdrId id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM adr WHERE superseded_by = :id ORDER BY adr_no")
                .param("id", id.value()).query((rs, _) -> map(rs)).list();
    }

    /** One page of the records of the filter, newest number first, after the number {@code beforeNo} (null: the first page). */
    public KeysetPage<Adr> page(Filter filter, @Nullable Long beforeNo, int maxRows) {
        String sql = switch (filterMask(filter, beforeNo != null)) {
            case 0 -> PAGE_BASE;
            case 1 -> PAGE_BEFORE;
            case 2 -> PAGE_TEXT;
            case 3 -> PAGE_TEXT_BEFORE;
            case 4 -> PAGE_STATUSES;
            case 5 -> PAGE_STATUSES_BEFORE;
            case 6 -> PAGE_STATUSES_TEXT;
            case 7 -> PAGE_STATUSES_TEXT_BEFORE;
            default -> throw new IllegalStateException("unreachable filter mask");
        };
        JdbcClient.StatementSpec spec = bind(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows + 1), filter);
        if (beforeNo != null) {
            spec = spec.param("before", beforeNo);
        }
        return KeysetPage.of(spec.query((rs, _) -> map(rs)).list(), maxRows);
    }

    /** One page of the records of the filter in another order, after {@code after} (null: the first page). */
    public KeysetPage<Adr> page(Filter filter, Order order, @Nullable Position after, int maxRows) {
        Set<AdrStatus> statuses = Objects.requireNonNullElse(filter.statuses(), Set.of());
        String sql = PAGE_SELECT + (statuses.isEmpty() ? "" : STATUS_FILTER) + (filter.text() == null ? "" : TEXT_FILTER)
                + (after == null ? "" : order.after(after.decidedAt())) + order.orderBy;
        JdbcClient.StatementSpec spec = bind(jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("row_count", maxRows + 1), filter);
        if (after != null) {
            spec = spec.param("before", after.number());
            if (order != Order.NUMBER_ASC && after.decidedAt() != null) {
                spec = spec.param("decided", UtcTime.toDb(after.decidedAt()));
            }
        }
        return KeysetPage.of(spec.query((rs, _) -> map(rs)).list(), maxRows);
    }

    /** How many records the filter holds. */
    public long count(Filter filter) {
        String sql = switch (filterMask(filter, false)) {
            case 0 -> COUNT_BASE;
            case 2 -> COUNT_TEXT;
            case 4 -> COUNT_STATUSES;
            case 6 -> COUNT_STATUSES_TEXT;
            default -> throw new IllegalStateException("unreachable filter mask");
        };
        return bind(jdbc.sql(sql), filter).query(Long.class).single();
    }

    /** How many records of one status a project holds. */
    public record StatusCount(AdrStatus status, long count) {
    }

    /** The number of records of each status of a project, in the order of the statuses. */
    public List<StatusCount> countByStatus(ProjectId project) {
        return jdbc.sql("SELECT status, COUNT(*) FROM adr WHERE project_id = :project GROUP BY status")
                .param("project", project.value())
                .query((rs, _) -> new StatusCount(AdrStatus.valueOf(rs.getString(1)), rs.getLong(2))).list()
                .stream().sorted(Comparator.comparing(StatusCount::status)).toList();
    }

    private static int filterMask(Filter filter, boolean hasBefore) {
        Set<AdrStatus> statuses = Objects.requireNonNullElse(filter.statuses(), Set.of());
        return (statuses.isEmpty() ? 0 : 4) | (filter.text() == null ? 0 : 2) | (hasBefore ? 1 : 0);
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, Filter filter) {
        spec = spec.param("project", filter.project().value());
        Set<AdrStatus> statuses = Objects.requireNonNullElse(filter.statuses(), Set.of());
        if (!statuses.isEmpty()) {
            spec = spec.param("statuses", statuses.stream().map(AdrStatus::name).sorted().toList());
        }
        String text = filter.text();
        if (text != null) {
            spec = spec.param("text", LikePattern.contains(text));
        }
        return spec;
    }

    /**
     * Adds the link of {@code adr} to {@code target}, unless it is there. One statement decides it, so of two transactions that
     * add the same link at the same time one adds it and the other finds it there.
     *
     * @return true when the row was added
     */
    public boolean link(AdrId adr, LinkKind kind, String target, String createdBy) {
        String key = kind.key(adr, target);
        return sqlBuilder.generateInsertUnlessKey("adr_link",
                List.of("link_key", "adr_id", kind.targetColumn, "created_by"), List.of("link_key"))
                .insert(jdbc, statement -> statement.param("link_key", key).param("adr_id", adr.value())
                        .param(kind.targetColumn, target).param("created_by", createdBy));
    }

    /**
     * Removes the link of {@code adr} to {@code target}.
     *
     * @return true when there was one
     */
    public boolean unlink(AdrId adr, LinkKind kind, String target) {
        return jdbc.sql("DELETE FROM adr_link WHERE link_key = :key").param("key", kind.key(adr, target))
                .update() == 1;
    }

    /** The records {@code adr} links to, with their titles and states, by kind and then id. */
    public List<LinkedRecord> links(AdrId adr) {
        return jdbc.sql("""
                SELECT 'ISSUE' AS kind, i.id, i.title, i.status AS state, i.project_id FROM adr_link l
                  JOIN issue i ON i.id = l.issue_id WHERE l.adr_id = :adr
                UNION ALL
                SELECT 'SPEC' AS kind, s.id, s.title, s.status AS state, s.project_id FROM adr_link l
                  JOIN spec s ON s.id = l.spec_id WHERE l.adr_id = :adr
                UNION ALL
                SELECT 'TASK' AS kind, t.id, t.title, t.state AS state, t.project_id FROM adr_link l
                  JOIN task t ON t.id = l.task_id WHERE l.adr_id = :adr
                """).param("adr", adr.value())
                .query((rs, _) -> new LinkedRecord(LinkKind.valueOf(rs.getString("kind")), rs.getString("id"),
                        rs.getString("title"), rs.getString("state"), rs.getString("project_id")))
                .list().stream().sorted(Comparator.comparing((LinkedRecord record) -> record.kind().name())
                        .thenComparing(LinkedRecord::id, IdOrder.BY_NUMBER)).toList();
    }

    private static Adr map(ResultSet rs) throws SQLException {
        String supersededBy = rs.getString("superseded_by");
        return new Adr(AdrId.of(rs.getString("id")), ProjectId.of(rs.getString("project_id")), rs.getString("title"),
                AdrStatus.valueOf(rs.getString("status")), rs.getString("context_text"), rs.getString("decision_text"),
                rs.getString("alternatives"), rs.getString("consequences"), UtcTime.read(rs, "decided_at"),
                supersededBy == null ? null : AdrId.of(supersededBy), rs.getString("owner_actor_id"),
                rs.getString("origin_ref"), rs.getLong("version"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "updated_at")), rs.getString("created_by"));
    }
}
