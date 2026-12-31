// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * History lists. The ids come in order from a keyset query; the rows are read through {@link HistoryRepository}. The project of a
 * row is the one it stores ({@code history.project_id}), and its milestones are the ones stored with it
 * ({@code history_milestone}): both are those of the time it was written, whatever changed since. A row that stores no project (an
 * old row of a record that is gone, or whose key two records could own) is of no project, and only a read that is not limited to
 * projects lists it.
 *
 * <p>Every statement begins with the condition that an index narrows: the ids, the entity id, the milestone or the time. A list
 * without any of the first three needs a period, or it reads the whole history.
 */
@Repository
public class HistoryQueryRepository {

    /** Where {@link #possibleAuthors} finds an author, by the number its statements answer, and what its ID begins with. */
    private enum AuthorSource {
        GRANT(""), CI_TOKEN(AuthorId.CI_PREFIX), OIDC_TRUST(AuthorId.CI_OIDC_PREFIX);

        private final String prefix;

        AuthorSource(String prefix) {
            this.prefix = prefix;
        }
    }

    private static final String POSSIBLE_AUTHORS = "SELECT author_id AS id, 0 AS source FROM session_grant"
            + " UNION SELECT id, 1 FROM test_ci_token UNION SELECT id, 2 FROM test_oidc_trust";
    private static final String POSSIBLE_AUTHORS_OF_PROJECT =
            "SELECT author_id AS id, 0 AS source FROM session_grant WHERE project_id = :project"
            + " UNION SELECT id, 1 FROM test_ci_token WHERE project_id = :project"
            + " UNION SELECT id, 2 FROM test_oidc_trust WHERE project_id = :project";

    /**
     * Optional criteria, all combined with AND; null (or an empty id list) means no limit. When {@code allowedProjects} is
     * non-null, results are restricted to projects in that set (empty returns no rows).
     */
    public record Filter(List<Long> ids, @Nullable Long idFrom, @Nullable Long idTo,
            List<HistoryEntity> entities, @Nullable String entityId, @Nullable ProjectId project,
            List<HistoryOp> ops, List<String> authors, @Nullable Instant atFrom,
            @Nullable Instant atTo, @Nullable Set<ProjectId> allowedProjects) {

        public static final Filter NONE = new Filter(List.of(), null, null, List.of(), null, null, List.of(), List.of(), null,
                null, null);

        public static Filter of(List<Long> ids, @Nullable Long idFrom, @Nullable Long idTo,
                List<HistoryEntity> entities, @Nullable String entityId, @Nullable ProjectId project,
                List<HistoryOp> ops, List<String> authors, @Nullable Instant atFrom,
                @Nullable Instant atTo) {
            return new Filter(ids, idFrom, idTo, entities, entityId, project, ops, authors, atFrom, atTo, null);
        }

        /** Whether the criteria ask for the test cases alone, whose ids of before and after the change are then one record. */
        private boolean onlyTestCases() {
            return Objects.equals(FilterValues.one(HistoryEntity.TEST_CASE), entities);
        }

        /** The text of the key of a cursor. */
        @Override
        public String toString() {
            return FilterValues.key("Filter", "ids", ids, "idFrom", idFrom, "idTo", idTo, "entity", FilterValues.shown(entities),
                    "entityId", entityId, "project", project, "op", FilterValues.shown(ops),
                    "author", FilterValues.shown(authors), "atFrom", atFrom, "atTo", atTo, "allowedProjects", allowedProjects);
        }

        public Filter {
            ids = Stream.ofNullable(ids).flatMap(List::stream).distinct().toList();
            entities = FilterValues.sorted(entities);
            ops = FilterValues.sorted(ops);
            authors = FilterValues.sorted(authors);
            if (allowedProjects != null) {
                TreeSet<ProjectId> sorted = new TreeSet<>(Comparator.comparing(ProjectId::value));
                sorted.addAll(allowedProjects);
                allowedProjects = Collections.unmodifiableSortedSet(sorted);
            }
        }

        /** The same criteria from {@code from} on. */
        public Filter since(Instant from) {
            return new Filter(ids, idFrom, idTo, entities, entityId, project, ops, authors, from, atTo, allowedProjects);
        }
    }

    /** The table that a list reads its positions from, and the names of the number and the time of a history row in it. */
    @RequiredArgsConstructor
    private enum Source {
        HISTORY("history h", "h.id", "h.occurred_at"),
        /** The rows of one milestone, when no other condition needs the history rows themselves. */
        MILESTONE("history_milestone hm", "hm.history_id", "hm.occurred_at"),
        MILESTONE_AND_HISTORY("history_milestone hm JOIN history h ON h.id = hm.history_id", "hm.history_id", "hm.occurred_at");

        private final String tables;
        private final String id;
        private final String at;
    }

    /** The conditions of a list, in the order they are written, with their parameters. */
    private static final class Conditions {
        private final StringBuilder sql = new StringBuilder();
        private final Map<String, Object> params = new HashMap<>();

        private void add(String condition) {
            sql.append(sql.isEmpty() ? " WHERE " : " AND ").append(condition);
        }

        private void add(String condition, String name, @Nullable Object value) {
            if (value != null) {
                add(condition);
                params.put(name, value);
            }
        }

        /** The condition of an {@code IN} list, not written when there is nothing to choose from. */
        private void addAny(String condition, String name, List<String> values) {
            if (!values.isEmpty()) {
                add(condition, name, values);
            }
        }

        private void addTime(String condition, String name, @Nullable Instant value) {
            add(condition, name, UtcTime.toDb(value));
        }
    }

    /** The project and the milestone names that the rows of a page store, by {@code history.id}. */
    public record PageMeta(Map<Long, String> projects, Map<Long, List<String>> milestones) {
        public static final PageMeta EMPTY = new PageMeta(Map.of(), Map.of());
    }

    /** The operations that bring an entity into the ledger. */
    private static final List<String> CREATIONS = List.of(HistoryOp.CREATE.name(), HistoryOp.IMPORT.name());
    private static final String NOT_IMPORTED = " AND op <> " + StateParameters.of(HistoryOp.IMPORT);

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public HistoryQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = StateParameters.binding(jdbc);
        this.sqlBuilder = sqlBuilder;
    }

    // ---- the access to attachments

    /**
     * Checks project access for attachments linked through history or verification evidence. A history row counts for the project
     * it stores; one that stores none gives access to nobody.
     */
    public boolean attachmentInProjects(String attachmentId, @Nullable List<String> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return false;
        }
        for (List<String> chunk : InLists.chunks(projectIds)) {
            if (count("SELECT COUNT(*) FROM history WHERE attachment_id = :attachmentId AND project_id IN (:projects)",
                    Map.of("attachmentId", attachmentId, "projects", chunk)) > 0) {
                return true;
            }
        }
        for (List<String> chunk : InLists.chunks(projectIds)) {
            if (count("SELECT COUNT(*) FROM verification_evidence ve JOIN verification v ON v.id = ve.verification_id "
                    + "WHERE ve.attachment_id = :attachmentId AND v.project_id IN (:projects)",
                    Map.of("attachmentId", attachmentId, "projects", chunk)) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code attachmentId} is linked to any ledger record ({@code history} or {@code verification_evidence}),
     * regardless of project. Linked attachments must always pass project-scoped {@code Scope.READ} authorization and
     * never fall back to uploader-only access.
     */
    public boolean attachmentIsLinked(String attachmentId) {
        return count("SELECT COUNT(*) FROM history WHERE attachment_id = :attachmentId", Map.of("attachmentId", attachmentId)) > 0
                || count("SELECT COUNT(*) FROM verification_evidence WHERE attachment_id = :attachmentId",
                        Map.of("attachmentId", attachmentId)) > 0;
    }

    public record DeliverableAttachmentOrigin(String changes, @Nullable String beforeData) {}

    /**
     * Resolve deliverable history by its stored record data, since free-form IDs can resemble composite keys: the row that carries
     * the attachment, or, for a correction, the row it corrects.
     */
    public List<DeliverableAttachmentOrigin> deliverableAttachmentOrigins(String attachmentId) {
        return jdbc.sql("""
                SELECT h.changes, h.before_data
                FROM history h
                WHERE h.attachment_id = :attachmentId AND h.entity = :entity AND h.corrects_id IS NULL
                    AND h.op IN (:operations)
                UNION ALL
                SELECT original.changes, original.before_data
                FROM history h
                JOIN history original ON original.id = h.corrects_id
                WHERE h.attachment_id = :attachmentId AND h.entity = :entity
                    AND original.op IN (:operations)
                """)
                .param("attachmentId", attachmentId).param("entity", HistoryEntity.DELIVERABLE.name())
                .param("operations", List.of(HistoryOp.CREATE.name(), HistoryOp.EDIT.name()))
                .query((rs, _) -> new DeliverableAttachmentOrigin(rs.getString(1), rs.getString(2))).list();
    }

    public boolean deliverableTargetInProjects(DeliverableTarget target, String id, @Nullable List<String> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return false;
        }
        String query = switch (target) {
            case ISSUE -> "SELECT COUNT(*) FROM issue WHERE id = :id AND project_id IN (:projects)";
            case SPEC -> "SELECT COUNT(*) FROM spec WHERE id = :id AND project_id IN (:projects)";
            case TASK -> "SELECT COUNT(*) FROM task WHERE id = :id AND project_id IN (:projects)";
        };
        for (List<String> chunk : InLists.chunks(projectIds)) {
            if (count(query, Map.of("id", id, "projects", chunk)) > 0) {
                return true;
            }
        }
        return false;
    }

    public Map<String, String> caseAttachments(@Nullable List<String> caseKeys) {
        if (caseKeys == null || caseKeys.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseKeys)) {
            jdbc.sql("SELECT entity_id, attachment_id FROM history WHERE entity_id IN (:caseKeys) AND entity = :entity "
                    + "AND op = :operation AND attachment_id IS NOT NULL")
                    .param("entity", HistoryEntity.ISSUE_CASE.name()).param("operation", HistoryOp.CREATE.name())
                    .param("caseKeys", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list().forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return Map.copyOf(out);
    }

    private long count(String sql, Map<String, ?> params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    // ---- what a page shows beside its rows

    /** The milestones of each row of a page, by the names they had when the row was written, in the order of the names. */
    public Map<Long, List<String>> milestones(Collection<Long> historyIds) {
        Map<Long, List<String>> out = new HashMap<>();
        for (List<Long> chunk : InLists.chunks(historyIds)) {
            jdbc.sql("SELECT history_id, milestone_name FROM history_milestone WHERE history_id IN (:ids) "
                    + "ORDER BY history_id, milestone_name").param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getLong(1), rs.getString(2))).list()
                    .forEach(name -> out.computeIfAbsent(name.getKey(), _ -> new ArrayList<>()).add(name.getValue()));
        }
        return out;
    }

    /** The project and the milestones that the rows of a page store; a row without one is absent. */
    public PageMeta pageMeta(@Nullable List<Long> historyIds) {
        if (historyIds == null || historyIds.isEmpty()) {
            return PageMeta.EMPTY;
        }
        Map<Long, String> projects = new HashMap<>();
        for (List<Long> chunk : InLists.chunks(historyIds)) {
            jdbc.sql("SELECT id, project_id FROM history WHERE id IN (:ids) AND project_id IS NOT NULL").param("ids", chunk)
                    .query((rs, _) -> Map.entry(rs.getLong(1), rs.getString(2))).list()
                    .forEach(row -> projects.put(row.getKey(), row.getValue()));
        }
        return new PageMeta(projects, milestones(historyIds));
    }

    // ---- the list

    /** How many history rows one entity has: the console says it beside the newest few that it shows. */
    public long countOfEntity(HistoryEntity entity, String entityId) {
        return count("SELECT COUNT(*) FROM history WHERE entity_id = :entityId AND entity = :entity",
                Map.of("entityId", entityId, "entity", entity.name()));
    }

    /** History ids of one entity in id order, after {@code afterId} (use 0 for the first page). */
    public KeysetPage<Long> idsOfEntity(HistoryEntity entity, String entityId, long afterId, MaxRows maxRows) {
        return KeysetPage.of(jdbc.sql(sqlBuilder.applyLimit("SELECT id FROM history WHERE entity_id = :entityId "
                + "AND entity = :entity AND id > :after ORDER BY id", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("after", afterId)
                .param("row_count", maxRows.value() + 1)
                .query((rs, _) -> rs.getLong(1)).list(), maxRows.value());
    }

    /** Exact case IDs equivalent to {@code entityId} across v17 canonical {@code id} and pre-v17 {@code prior_id}. */
    public Set<String> equivalentTestCaseIds(String entityId) {
        Set<String> out = new LinkedHashSet<>();
        out.add(entityId);
        out.addAll(jdbc.sql("SELECT prior_id FROM test_case WHERE id = :id AND prior_id IS NOT NULL "
                + "UNION ALL SELECT id FROM test_case WHERE prior_id = :id")
                .param("id", entityId).query((rs, _) -> rs.getString(1)).list());
        return Set.copyOf(out);
    }

    public record Position(long id, @Nullable Instant at) {
    }

    /** Ordered row keys. The service loads the full history rows only after applying the page limit. */
    public KeysetPage<Position> positions(Filter filter, MaxRows maxRows, DateQuery dates, @Nullable Position after) {
        return positions(filter, maxRows, dates, after, null);
    }

    public KeysetPage<Position> positions(Filter filter, MaxRows maxRows, DateQuery dates, @Nullable Position after,
            @Nullable String milestoneId) {
        requireProjectOfMilestone(filter, milestoneId);
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return new KeysetPage<>(List.of(), false);
        }
        int limit = maxRows.value() + 1;
        Source source = source(filter, milestoneId);
        Set<String> entityIds = entityIds(filter);
        return KeysetPage.of(InLists.firstRows(chunks(filter), chunk -> {
            Conditions conditions = conditions(source, filter, entityIds, dates, milestoneId, chunk);
            addSeek(conditions, source, dates, after);
            return jdbc.sql(sqlBuilder.applyLimit("SELECT " + source.id + " AS id, " + source.at + " AS occurred_at FROM "
                    + source.tables + conditions.sql + order(source, dates), ":row_count"))
                    .params(conditions.params).param("row_count", limit)
                    .query((rs, _) -> new Position(rs.getLong("id"), UtcTime.readPresent(rs, "occurred_at"))).list();
        }, positionOrder(dates), limit), maxRows.value());
    }

    public long count(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        requireProjectOfMilestone(filter, milestoneId);
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return 0L;
        }
        Source source = source(filter, milestoneId);
        Set<String> entityIds = entityIds(filter);
        return InLists.sum(chunks(filter), chunk -> {
            Conditions conditions = conditions(source, filter, entityIds, dates, milestoneId, chunk);
            return count("SELECT COUNT(*) FROM " + source.tables + conditions.sql, conditions.params);
        });
    }

    private static void requireProjectOfMilestone(Filter filter, @Nullable String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
    }

    private static Source source(Filter filter, @Nullable String milestoneId) {
        if (milestoneId == null) {
            return Source.HISTORY;
        }
        return filter.entities().isEmpty() && filter.entityId() == null && filter.ops().isEmpty()
                && filter.authors().isEmpty() ? Source.MILESTONE : Source.MILESTONE_AND_HISTORY;
    }

    /** The values of the {@code IN} lists of one statement; an empty list is a condition that is not given. */
    private record Chunk(List<Long> ids, List<String> allowedProjects) {
    }

    /** The ids and the allowed projects of the filter in the chunks of one statement each. No row is in two of them. */
    private static List<Chunk> chunks(Filter filter) {
        Set<ProjectId> allowed = filter.allowedProjects();
        List<List<String>> projects = allowed != null && ProjectScope.spansAllowed(filter.project(), allowed)
                ? ProjectScope.chunks(allowed, ProjectId::value, 1) : List.of(List.of());
        List<Long> ids = filter.ids();
        List<List<Long>> idChunks = ids.isEmpty() ? List.of(List.of()) : InLists.chunks(ids);
        return idChunks.stream().flatMap(some -> projects.stream().map(of -> new Chunk(some, of))).toList();
    }

    /** The id of the filter, and for a test case the ids that it had before and has now; empty without an id. */
    private Set<String> entityIds(Filter filter) {
        if (filter.entityId() == null) {
            return Set.of();
        }
        return filter.entities().isEmpty() || filter.entities().contains(HistoryEntity.TEST_CASE)
                ? equivalentTestCaseIds(filter.entityId()) : Set.of(filter.entityId());
    }

    private static Conditions conditions(Source source, Filter filter, Set<String> entityIds, DateQuery dates,
            @Nullable String milestoneId, Chunk chunk) {
        if ((dates.from() != null || dates.until() != null) && dates.field() != DateQuery.Column.OCCURRED) {
            throw new IllegalArgumentException("unsupported history date column: " + dates.field());
        }
        Conditions conditions = new Conditions();
        ProjectId project = filter.project();
        if (!chunk.ids().isEmpty()) {
            conditions.add(source.id + " IN (:ids)", "ids", chunk.ids());
        }
        if (!entityIds.isEmpty()) {
            conditions.add("h.entity_id IN (:entityIds)", "entityIds", entityIds);
            if (!filter.onlyTestCases() && entityIds.size() > 1) {
                // the other ids are those of a test case: a record of another kind that has one of them is not asked for
                conditions.add("NOT (h.entity_id <> :entityId AND h.entity <> " + StateParameters.of(HistoryEntity.TEST_CASE) + ")",
                        "entityId", filter.entityId());
            }
        }
        if (project != null) {
            conditions.add(milestoneId == null ? "h.project_id = :project" : "hm.project_id = :project", "project",
                    project.value());
        }
        conditions.add("hm.milestone_id = :milestoneId", "milestoneId", milestoneId);
        conditions.addTime(source.at + " >= :atFrom", "atFrom", filter.atFrom());
        conditions.addTime(source.at + " <= :atTo", "atTo", filter.atTo());
        conditions.addTime(source.at + " >= :dateFrom", "dateFrom", dates.from());
        conditions.addTime(source.at + " < :dateUntil", "dateUntil", dates.until());
        conditions.add(source.id + " >= :idFrom", "idFrom", filter.idFrom());
        conditions.add(source.id + " <= :idTo", "idTo", filter.idTo());
        if (!chunk.allowedProjects().isEmpty()) {
            conditions.add("h.project_id IN (:allowedProjects)", "allowedProjects", chunk.allowedProjects());
        }
        conditions.addAny("h.entity IN (:kinds)", "kinds", filter.entities().stream().map(HistoryEntity::name).toList());
        conditions.addAny("h.op IN (:ops)", "ops", filter.ops().stream().map(HistoryOp::name).toList());
        conditions.addAny("h.author_id IN (:authors)", "authors", filter.authors());
        return conditions;
    }

    /** Narrows the list to the rows after the position, in the order of {@link #order}. */
    private static void addSeek(Conditions conditions, Source source, DateQuery dates, @Nullable Position after) {
        if (after == null) {
            return;
        }
        if (dates.sort() == null) {
            conditions.add(source.id + " > :afterId", "afterId", after.id());
            return;
        }
        // the first bound makes the index start at the position; the second leaves out the rows of the same time up to it
        conditions.addTime(source.at + (dates.ascending() ? " >= :after" : " <= :after"), "after",
                Objects.requireNonNull(after.at(), "at"));
        conditions.add("NOT (" + source.at + " = :after AND " + source.id + (dates.ascending() ? " <= " : " >= ") + ":afterId)",
                "afterId", after.id());
    }

    private static String order(Source source, DateQuery dates) {
        if (dates.sort() == null) {
            return " ORDER BY " + source.id;
        }
        String direction = dates.ascending() ? " ASC" : " DESC";
        return " ORDER BY " + source.at + direction + ", " + source.id + direction;
    }

    private static Comparator<Position> positionOrder(DateQuery dates) {
        if (dates.sort() == null) {
            return Comparator.comparingLong(Position::id);
        }
        Comparator<Position> byTime = Comparator.comparing((Position p) -> Objects.requireNonNull(p.at()))
                .thenComparingLong(Position::id);
        return dates.ascending() ? byTime : byTime.reversed();
    }

    // ---- the reads of one record. They narrow by the id of the record alone: it has few rows, whatever the kind of the row is

    /** Lightweight transition projection (omitting {@code before_data} and {@code changes} blobs), oldest first. */
    public record TransitionRow(String fromState, String toState, ActorId authorId) {
    }

    /** Lightweight history metadata projection (omitting {@code before_data} and {@code changes} blobs). */
    public record SummaryRow(long id, Instant at, ActorId authorId, String login, ActorAssurance actorAssurance,
            HistoryOp op, String reason) {
    }

    public @Nullable Instant firstCreationAt(HistoryEntity entity, String entityId) {
        return firstCreationsAt(entity, List.of(entityId)).get(entityId);
    }

    /**
     * The newest history ids of one entity, newest first, without the rows imported from another ledger when
     * {@code withoutImport} is set; at most {@code count} ids.
     */
    public List<Long> newestOfEntity(HistoryEntity entity, String entityId, boolean withoutImport, int count) {
        return jdbc.sql(sqlBuilder.applyLimit(
                "SELECT id FROM history WHERE entity_id = :entityId AND entity = :entity"
                + (withoutImport ? NOT_IMPORTED : "") + " ORDER BY occurred_at DESC, id DESC", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("row_count", count)
                .query((rs, _) -> rs.getLong(1)).list();
    }

    /**
     * Transition metadata of one entity in chronological id order without reading {@code before_data} or
     * {@code changes} JSON payloads into heap.
     */
    public List<TransitionRow> transitionsOfEntity(HistoryEntity entity, String entityId) {
        return jdbc.sql("SELECT from_state, to_state, author_id FROM history "
                + "WHERE entity_id = :entityId AND entity = :entity AND op = :transition ORDER BY id")
                .param("entity", entity.name()).param("transition", HistoryOp.TRANSITION.name())
                .param("entityId", entityId)
                .query((rs, _) -> new TransitionRow(rs.getString("from_state"), rs.getString("to_state"),
                        ActorId.ofStored(rs.getString("author_id"))))
                .list();
    }

    /**
     * The newest history metadata summaries of one entity, newest first, without reading {@code before_data} or
     * {@code changes} JSON payloads into heap.
     */
    public List<SummaryRow> newestSummariesOfEntity(HistoryEntity entity, String entityId, boolean withoutImport,
            int count) {
        return jdbc.sql(sqlBuilder.applyLimit(
                "SELECT id, occurred_at, author_id, login, actor_assurance, op, reason "
                + "FROM history WHERE entity_id = :entityId AND entity = :entity"
                + (withoutImport ? NOT_IMPORTED : "") + " ORDER BY occurred_at DESC, id DESC", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("row_count", count)
                .query((rs, _) -> summaryRow(rs))
                .list();
    }

    /**
     * The rows of {@link #newestSummariesOfEntity} for many entities, by id, one statement for each chunk of the ids. Each id has
     * its own limited branch, so as many rows are read for an entity as are returned for it, however long its history is.
     */
    public Map<String, List<SummaryRow>> newestSummariesOfEntities(HistoryEntity entity, Collection<String> entityIds,
            boolean withoutImport, int count) {
        Map<String, List<SummaryRow>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            JdbcClient.StatementSpec spec = jdbc.sql(newestOfEach(chunk.size(), withoutImport))
                    .param("entity", entity.name()).param("row_count", count);
            for (int i = 0; i < chunk.size(); i++) {
                spec = spec.param("entityId" + i, chunk.get(i));
            }
            spec.query((rs, _) -> Map.entry(rs.getString("entity_id"), summaryRow(rs))).list()
                    .forEach(row -> out.computeIfAbsent(row.getKey(), _ -> new ArrayList<>()).add(row.getValue()));
        }
        return out;
    }

    /** The statement with one limited branch for each of {@code entities} ids; the ids themselves are its parameters. */
    private String newestOfEach(int entities, boolean withoutImport) {
        return IntStream.range(0, entities).mapToObj(i -> sqlBuilder.wrapLateralLimit("SELECT * FROM (",
                "SELECT entity_id, id, occurred_at, author_id, login, actor_assurance, op, reason "
                        + "FROM history WHERE entity_id = :entityId" + i + " AND entity = :entity"
                        + (withoutImport ? NOT_IMPORTED : "") + " ORDER BY occurred_at DESC, id DESC",
                ":row_count", ") newest" + i))
                .collect(Collectors.joining(" UNION ALL ", "", " ORDER BY entity_id, occurred_at DESC, id DESC"));
    }

    private static SummaryRow summaryRow(ResultSet rs) throws SQLException {
        return new SummaryRow(rs.getLong("id"), Objects.requireNonNull(UtcTime.read(rs, "occurred_at")),
                ActorId.ofStored(rs.getString("author_id")), rs.getString("login"),
                ActorAssurance.valueOf(rs.getString("actor_assurance")), HistoryOp.valueOf(rs.getString("op")),
                rs.getString("reason"));
    }

    // The reads of the entities of one kind at once (the detail of several ids): one select per chunk of the ids,
    // whatever their number. A result is keyed by the entity id as the row holds it.

    /** The transition metadata of each of the entities in id order (the rows {@link #transitionsOfEntity} reads). */
    public Map<String, List<TransitionRow>> transitionsOfEntities(HistoryEntity entity,
            Collection<String> entityIds) {
        Map<String, List<TransitionRow>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            jdbc.sql("SELECT entity_id, from_state, to_state, author_id FROM history "
                    + "WHERE entity_id IN (:entityIds) AND entity = :entity AND op = :transition "
                    + "ORDER BY entity_id, id")
                    .param("entity", entity.name()).param("transition", HistoryOp.TRANSITION.name())
                    .param("entityIds", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("entity_id"), new TransitionRow(
                            rs.getString("from_state"), rs.getString("to_state"),
                            ActorId.ofStored(rs.getString("author_id")))))
                    .list().forEach(row -> out.computeIfAbsent(row.getKey(), _ -> new ArrayList<>())
                            .add(row.getValue()));
        }
        return out;
    }

    /**
     * When each of the entities was first created or imported (the row with the lowest id of those operations); an entity
     * without such a row is not in the result.
     */
    public Map<String, Instant> firstCreationsAt(HistoryEntity entity, Collection<String> entityIds) {
        Map<String, Instant> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            jdbc.sql("SELECT entity_id, occurred_at FROM history WHERE entity_id IN (:entityIds) "
                    + "AND entity = :entity AND op IN (:creations) ORDER BY entity_id, id")
                    .param("entity", entity.name()).param("creations", CREATIONS)
                    .param("entityIds", chunk)
                    .query((rs, _) -> Map.entry(rs.getString("entity_id"),
                            Objects.<Instant>requireNonNull(UtcTime.read(rs, "occurred_at"))))
                    .list().forEach(row -> out.putIfAbsent(row.getKey(), row.getValue()));
        }
        return out;
    }

    /** Lightweight transition metadata projection used by review-reversal checks without loading JSON blobs. */
    public record TransitionMeta(long id, @Nullable String fromState, String toState, String login,
            @Nullable String sourceRef) {
    }

    /**
     * Returns the latest {@code TRANSITION} history row for {@code (entity, entityId)}: the last one in the order of the ids. A
     * record has few transitions, so all are read by its id; a limit would let the database walk the whole history backwards
     * instead.
     */
    public Optional<TransitionMeta> latestTransition(HistoryEntity entity, String entityId) {
        return jdbc.sql("SELECT id, from_state, to_state, login, source_ref FROM history "
                + "WHERE entity_id = :entityId AND entity = :entity AND op = :transition ORDER BY id DESC")
                .param("entity", entity.name()).param("transition", HistoryOp.TRANSITION.name())
                .param("entityId", entityId)
                .query((rs, _) -> new TransitionMeta(rs.getLong("id"), rs.getString("from_state"),
                        rs.getString("to_state"), rs.getString("login"), rs.getString("source_ref")))
                .list().stream().findFirst();
    }

    /** Whether any history row for {@code (entity, entityId)} after {@code afterId} was written outside the reviewer channel. */
    public boolean hasNonReviewerChangeAfter(HistoryEntity entity, String entityId, long afterId) {
        return hasNonReviewerChangeAfter(entity, entityId, afterId, Channel.REVIEWER.login());
    }

    /** Batch-reads distinct author IDs across all history rows of {@code entity} matching {@code entityIds}. */
    public List<ActorId> authorsOfEntities(HistoryEntity entity, @Nullable Collection<String> entityIds) {
        if (entityIds == null || entityIds.isEmpty()) {
            return List.of();
        }
        // each chunk answers its distinct authors; an author of rows in two chunks is one author
        Set<ActorId> authors = new LinkedHashSet<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            authors.addAll(jdbc.sql("SELECT DISTINCT author_id FROM history WHERE entity_id IN (:entityIds) AND entity = :entity")
                    .param("entity", entity.name())
                    .param("entityIds", chunk)
                    .query((rs, _) -> ActorId.ofStored(rs.getString("author_id")))
                    .list());
        }
        return List.copyOf(authors);
    }

    /** Whether any history row for {@code (entity, entityId)} after {@code afterId} has a login other than {@code reviewerLogin}. */
    public boolean hasNonReviewerChangeAfter(HistoryEntity entity, String entityId, long afterId,
            String reviewerLogin) {
        return count("SELECT COUNT(*) FROM history WHERE entity_id = :entityId AND entity = :entity AND id > :afterId "
                + "AND login <> :reviewerLogin", Map.of("entity", entity.name(), "entityId", entityId, "afterId", afterId,
                        "reviewerLogin", reviewerLogin)) > 0;
    }

    /**
     * Whether any child history row of {@code childEntity} belonging to {@code ownerKey} (or matching {@code entityIds}
     * when the row stores no owner) after {@code afterId}, and before {@code beforeId} when one is given, has a login other
     * than {@code reviewerLogin}. The second read stays for the old rows whose owner is not certain: leaving them out would let a
     * review be reversed that someone followed up.
     */
    public boolean hasChildNonReviewerChangeBetween(HistoryEntity childEntity, String ownerKey,
            @Nullable Collection<String> entityIds, long afterId, @Nullable Long beforeId, String reviewerLogin) {
        String condition = " AND entity = :entity AND id > :afterId AND login <> :reviewerLogin";
        Map<String, Object> params = new HashMap<>(Map.of("entity", childEntity.name(), "ownerKey", ownerKey,
                "afterId", afterId, "reviewerLogin", reviewerLogin));
        if (beforeId != null) {
            condition += " AND id < :beforeId";
            params.put("beforeId", beforeId);
        }
        if (count("SELECT COUNT(*) FROM history WHERE owner_key = :ownerKey" + condition, params) > 0) {
            return true;
        }
        for (List<String> chunk : InLists.chunks(entityIds)) {
            params.put("ids", chunk);
            if (count("SELECT COUNT(*) FROM history WHERE entity_id IN (:ids) AND owner_key IS NULL" + condition, params) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * The authors who may have written rows of {@code project}, of every project when it is null, in the order of their
     * characters: the sessions that were ever granted a scope, the CI upload tokens and OIDC trust policies (CI writes without
     * a grant) and the owner (who writes at the console without one). Reading these costs far less than the distinct authors of
     * the whole history.
     */
    public List<String> possibleAuthors(@Nullable String project) {
        JdbcClient.StatementSpec statement = project == null ? jdbc.sql(POSSIBLE_AUTHORS)
                : jdbc.sql(POSSIBLE_AUTHORS_OF_PROJECT).param("project", project);
        Set<String> authors = new TreeSet<>(statement
                .query((rs, _) -> AuthorSource.values()[rs.getInt("source")].prefix + rs.getString("id")).list());
        authors.add(AuthorId.OWNER.value());
        return List.copyOf(authors);
    }
}
