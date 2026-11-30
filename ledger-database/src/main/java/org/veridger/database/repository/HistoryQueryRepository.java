// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * History lists. The ids come in order from a keyset query ({@code id > ?}, ascending); the rows are read through
 * {@link HistoryRepository}. A history row has no project column: the project of a row is the project of the entity
 * it is about (a fix, case or link row belongs to the defect or condition its id starts with).
 */
@Repository
public class HistoryQueryRepository {

    /** Optional criteria, all combined with AND; null (or an empty id list) means no limit. */
    public record Filter(List<Long> ids, Long idFrom, Long idTo, HistoryEntity entity, String entityId,
            ProjectId project, HistoryOp op, String author, Instant atFrom, Instant atTo) {

        public static final Filter NONE = new Filter(List.of(), null, null, null, null, null, null, null, null,
                null);

        public Filter {
            ids = ids == null ? List.of() : List.copyOf(ids);
        }
    }

    /** Rows whose entity id starts with the id of the entity {@code alias}, then a separator (the id of a case or link row). */
    private static String childOf(String alias) {
        return "(SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(" + alias + ".id)) = " + alias + ".id "
                + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(" + alias + ".id) + 1 FOR 1) IN ('@', '|'))";
    }

    /**
     * The history row belongs to an entity of {@code table} in the project, and to no other entity of the table that has the
     * longer id. The id of a spec, task or criterion is free text (it may hold {@code |} and {@code @}), so the id of one entity
     * can continue the id of another and the row of a link or deliverable of the longer one also starts with the shorter one:
     * the row is the one of the entity whose id is the longest that it starts with.
     *
     * @param owns the condition that the row of the entity named by the alias given belongs to it
     */
    private static String ownedInProject(String table, UnaryOperator<String> owns) {
        return ownedBy(table, "p.project_id = :project", owns);
    }

    private static String ownedBy(String table, String scope, UnaryOperator<String> owns) {
        return "EXISTS (SELECT 1 FROM " + table + " p WHERE " + scope + " AND " + owns.apply("p")
                + ("issue".equals(table) ? "" : " AND NOT EXISTS (SELECT 1 FROM " + table
                        + " q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) AND " + owns.apply("q") + ")") + ")";
    }

    /**
     * Issue IDs have fixed {@code <CODE>-<TYPE>-<NUM>} syntax and never contain {@code @} or {@code |}, so an issue ID
     * cannot be a proper prefix of another issue ID followed by a separator; no nested longest-prefix anti-join is needed.
     */
    private static String ownedIssueInProject(UnaryOperator<String> owns) {
        return "EXISTS (SELECT 1 FROM issue p WHERE p.project_id = :project AND " + owns.apply("p") + ")";
    }

    /** Prefixed deliverable condition gated on the literal prefix before evaluating the table EXISTS subquery. */
    private static String deliverableOf(String prefixLiteral, String existsPredicate) {
        int length = prefixLiteral.length() - 2;
        return "(SUBSTRING(h.entity_id FROM 1 FOR " + length + ") = " + prefixLiteral + " AND " + existsPredicate + ")";
    }

    private static String deliverableMatch(String alias, String prefixLiteral) {
        int length = prefixLiteral.length() - 2;
        int from = length + 1;
        return "(SUBSTRING(h.entity_id FROM " + from + " FOR CHAR_LENGTH(" + alias + ".id)) = " + alias + ".id "
                + "AND SUBSTRING(h.entity_id FROM " + from + " + CHAR_LENGTH(" + alias + ".id) FOR 1) = '@')";
    }

    /** The {@code #} and the SHA-256 hex that end the key of a deliverable whose key is longer than the column. */
    private static final int DIGEST_TAIL_LENGTH = 65;

    /**
     * The history key of a deliverable of the spec or task {@code alias}: the row is the one of a deliverable that the
     * spec or task has, so its key is that of the deliverable ({@code HistoryKey.deliverableEntityId}: {@code <token>:<id>@<kind>:<ref>},
     * and for a key longer than the column the first characters, {@code #} and the digest of the reference). The id
     * and the reference are free text with {@code @} in them, so the key cannot be read by its prefix alone: the id
     * of another spec that continues the id with {@code @<kind>:<text>} would take the key of this one.
     *
     * @param target the literal of the target entity of the deliverable table ({@code 'SPEC'}, {@code 'TASK'})
     * @param token the literal of the prefix of the key, with the {@code :} ({@code 'spec:'})
     */
    private static String deliverableKeyOf(String alias, String target, String token) {
        String d = "dv" + alias;
        String key = "(" + token + " || " + alias + ".id || '@' || " + d + ".kind || ':' || " + d + ".deliverable_ref)";
        int kept = HistoryEntry.MAX_ENTITY_ID_LENGTH - DIGEST_TAIL_LENGTH;
        return "EXISTS (SELECT 1 FROM deliverable " + d + " WHERE " + d + ".target_entity = " + target + " AND " + d
                + ".target_id = " + alias + ".id AND (h.entity_id = " + key + " OR (CHAR_LENGTH(" + key + ") > "
                + HistoryEntry.MAX_ENTITY_ID_LENGTH + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                + " AND SUBSTRING(h.entity_id FROM " + (kept + 1) + " FOR 1) = '#' AND SUBSTRING(h.entity_id FROM 1 FOR "
                + kept + ") = SUBSTRING(" + key + " FROM 1 FOR " + kept + "))))";
    }

    private static final String ISSUE_DIRECT = "h.entity_id IN (SELECT i.id FROM issue i WHERE i.project_id = :project)";
    private static final String SPEC_DIRECT = "h.entity_id IN (SELECT s.id FROM spec s WHERE s.project_id = :project)";
    private static final String TASK_DIRECT = "h.entity_id IN (SELECT t.id FROM task t WHERE t.project_id = :project)";
    private static final String CRITERION_DIRECT = "h.entity_id IN (SELECT c.id FROM milestone_criterion c "
            + "WHERE c.project_id = :project)";
    private static final String ISSUE_CHILD = ownedIssueInProject(HistoryQueryRepository::childOf);
    private static final String SPEC_CHILD = ownedInProject("spec", HistoryQueryRepository::childOf);
    private static final String CRITERION_CHILD = ownedInProject("milestone_criterion", HistoryQueryRepository::childOf);
    /**
     * A deliverable row of a spec or task is owned by its key {@code <target>:<id>@<kind>:<ref>} alone, never by the
     * {@code childOf} reading of a link or case row: the id of a spec or task is free text, so a spec of another project
     * whose id is {@code spec:<id>} would otherwise take the key {@code spec:<id>@...} of the deliverable of the spec
     * {@code <id>} as its own child. The key is also not read by its prefix {@code <target>:<id>@} alone: the id and the
     * reference both hold {@code @}, so a spec of another project whose id continues {@code <id>} with
     * {@code @<kind>:<text>} would take the key of a deliverable of {@code <id>} whose reference reads on from there.
     * A spec or task owns the key of a deliverable that it has ({@link #deliverableKeyOf}). An issue id has the fixed {@code <CODE>-<TYPE>-<NUM>} syntax without {@code :},
     * so the {@code childOf} reading of an issue (a row {@code <issue id>@...} without the prefix) cannot take the key of
     * a deliverable of another entity and stays.
     */
    private static final String DELIVERABLE_IN_PROJECT = "("
            + deliverableOf("'issue:'", ownedIssueInProject(alias -> deliverableMatch(alias, "'issue:'"))) + " "
            + "OR " + ownedIssueInProject(HistoryQueryRepository::childOf) + " "
            + "OR " + deliverableOf("'spec:'",
                    ownedInProject("spec", alias -> deliverableKeyOf(alias, "'SPEC'", "'spec:'"))) + " "
            + "OR " + deliverableOf("'task:'",
                    ownedInProject("task", alias -> deliverableKeyOf(alias, "'TASK'", "'task:'")))
            + ")";

    private static final String IN_PROJECT = "("
            + "(h.entity = 'ISSUE' AND " + ISSUE_DIRECT + ") "
            + "OR (h.entity = 'SPEC' AND " + SPEC_DIRECT + ") "
            + "OR (h.entity = 'TASK' AND " + TASK_DIRECT + ") "
            + "OR (h.entity = 'CRITERION' AND " + CRITERION_DIRECT + ") "
            + "OR (h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC') AND " + ISSUE_CHILD + ") "
            + "OR (h.entity = 'SPEC_TASK' AND " + SPEC_CHILD + ") "
            + "OR (h.entity = 'DELIVERABLE' AND " + DELIVERABLE_IN_PROJECT + ") "
            + "OR (h.entity = 'CRITERION_LINK' AND " + CRITERION_CHILD + "))";

    /** Checks project access for attachments linked through non-deliverable history. */
    public boolean attachmentInProjects(String attachmentId, List<String> projectIds) {
        if (projectIds.isEmpty()) {
            return false;
        }
        return jdbc.sql("""
                SELECT COUNT(*) FROM history h
                WHERE h.attachment_id = :attachmentId
                  AND EXISTS (
                  SELECT 1 FROM project granted WHERE granted.id IN (:projects)
                    AND granted.id = CASE h.entity
                    WHEN 'ISSUE' THEN (SELECT p.project_id FROM issue p WHERE p.id = h.entity_id)
                    WHEN 'SPEC' THEN (SELECT p.project_id FROM spec p WHERE p.id = h.entity_id)
                    WHEN 'TASK' THEN (SELECT p.project_id FROM task p WHERE p.id = h.entity_id)
                    WHEN 'CRITERION' THEN (SELECT p.project_id FROM milestone_criterion p WHERE p.id = h.entity_id)
                    WHEN 'SPEC_TASK' THEN (
                      SELECT p.project_id FROM spec p
                      WHERE SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                        AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                        AND NOT EXISTS (
                          SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                            AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id
                            AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')
                        )
                    )
                    WHEN 'CRITERION_LINK' THEN (
                      SELECT p.project_id FROM milestone_criterion p
                      WHERE SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                        AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                        AND NOT EXISTS (
                          SELECT 1 FROM milestone_criterion q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                            AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id
                            AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')
                        )
                    )
                    ELSE CASE WHEN h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC') THEN (
                      SELECT p.project_id FROM issue p
                      WHERE SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                        AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                    ) END
                  END)
                """)
                .param("attachmentId", attachmentId).param("projects", projectIds).query(Long.class).single() > 0;
    }

    public record DeliverableAttachmentOrigin(String changes, String beforeData) {}

    /** Resolve deliverable history by its stored record data, since free-form IDs can resemble composite keys. */
    public List<DeliverableAttachmentOrigin> deliverableAttachmentOrigins(String attachmentId) {
        return jdbc.sql("""
                SELECT original.changes, original.before_data
                FROM history h
                JOIN history original ON original.id = COALESCE(h.corrects_id, h.id)
                WHERE h.attachment_id = :attachmentId AND h.entity = 'DELIVERABLE'
                    AND original.op IN ('CREATE', 'EDIT')
                """)
                .param("attachmentId", attachmentId)
                .query((rs, row) -> new DeliverableAttachmentOrigin(rs.getString(1), rs.getString(2))).list();
    }

    public boolean deliverableTargetInProjects(DeliverableTarget target, String id, List<String> projectIds) {
        JdbcClient.StatementSpec statement = switch (target) {
            case ISSUE -> jdbc.sql("SELECT COUNT(*) FROM issue WHERE id = :id AND project_id IN (:projects)");
            case SPEC -> jdbc.sql("SELECT COUNT(*) FROM spec WHERE id = :id AND project_id IN (:projects)");
            case TASK -> jdbc.sql("SELECT COUNT(*) FROM task WHERE id = :id AND project_id IN (:projects)");
        };
        return statement.param("id", id).param("projects", projectIds).query(Long.class).single() > 0;
    }

    public Map<String, String> caseAttachments(List<String> caseKeys) {
        if (caseKeys.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT entity_id, attachment_id FROM history WHERE entity = 'ISSUE_CASE' "
                + "AND op = 'CREATE' AND attachment_id IS NOT NULL AND entity_id IN (:caseKeys)")
                .param("caseKeys", caseKeys).query((rs, row) -> Map.entry(rs.getString(1), rs.getString(2)))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    // Direct rows match the linked id. Composite rows belong to the longest matching id,
    // including when that owner is in a different project or has no version link. A deliverable row of a spec or task
    // is the one of a deliverable that the spec or task has (deliverableKeyOf; never as the child of an id: a spec
    // named spec:<id> would take it, and never by the prefix alone: an id that continues the id with @<kind>:<text>
    // would take it); an issue id has the fixed syntax without ':' or '@', so its child reading stays.
    private static final String VERSION_OWNER = """
            (
              (ref.item_kind = 'issue' AND (
                (h.entity = 'ISSUE' AND h.entity_id = ref.item_id)
                OR (h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC', 'DELIVERABLE')
                    AND EXISTS (
                  SELECT 1 FROM issue p WHERE p.project_id = ref.project_id AND p.id = ref.item_id
                    AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                    AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                ))
                OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 6) = 'issue:'
                    AND EXISTS (
                  SELECT 1 FROM issue p WHERE p.project_id = ref.project_id AND p.id = ref.item_id
                    AND SUBSTRING(h.entity_id FROM 7 FOR CHAR_LENGTH(p.id)) = p.id
                    AND SUBSTRING(h.entity_id FROM 7 + CHAR_LENGTH(p.id) FOR 1) = '@'
                ))
              ))
              OR (ref.item_kind = 'spec' AND (
                (h.entity = 'SPEC' AND h.entity_id = ref.item_id)
                OR (h.entity = 'SPEC_TASK' AND EXISTS (
                  SELECT 1 FROM spec p WHERE p.project_id = ref.project_id AND p.id = ref.item_id
                    AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                    AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                    AND NOT EXISTS (
                      SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                        AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id
                        AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')
                    )
                ))
                OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:' AND EXISTS (
                  SELECT 1 FROM spec p WHERE p.project_id = ref.project_id AND p.id = ref.item_id
                    AND\s"""
            + deliverableKeyOf("p", "'SPEC'", "'spec:'") + """
                    AND NOT EXISTS (
                      SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                        AND\s"""
            + deliverableKeyOf("q", "'SPEC'", "'spec:'") + """
                    )
                ))
              ))
              OR (ref.item_kind = 'task' AND (
                (h.entity = 'TASK' AND h.entity_id = ref.item_id)
                OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:' AND EXISTS (
                  SELECT 1 FROM task p WHERE p.project_id = ref.project_id AND p.id = ref.item_id
                    AND\s"""
            + deliverableKeyOf("p", "'TASK'", "'task:'") + """
                    AND NOT EXISTS (
                      SELECT 1 FROM task q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                        AND\s"""
            + deliverableKeyOf("q", "'TASK'", "'task:'") + """
                    )
                ))
              ))
              OR (ref.item_kind = 'criterion' AND (
                (h.entity = 'CRITERION' AND h.entity_id = ref.item_id)
                OR (h.entity = 'CRITERION_LINK' AND EXISTS (
                  SELECT 1 FROM milestone_criterion p
                  WHERE p.project_id = ref.project_id AND p.id = ref.item_id
                    AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                    AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                    AND NOT EXISTS (
                      SELECT 1 FROM milestone_criterion q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                        AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id
                        AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')
                    )
                ))
              ))
            )
            """;

    private static final String PROJECT_VERSIONS = "SELECT DISTINCT h.id, pv.name FROM history h "
            + "JOIN project_version_item ref ON " + VERSION_OWNER
            + " JOIN project_version pv ON pv.project_id = ref.project_id AND pv.id = ref.version_id"
            + " WHERE h.id IN (:ids) ORDER BY h.id, pv.name";

    /** Current versions of a page of history targets, including the owners of related records. */
    public Map<Long, List<String>> projectVersions(List<Long> historyIds) {
        if (historyIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql(PROJECT_VERSIONS).param("ids", historyIds)
                .query((rs, row) -> Map.entry(rs.getLong(1), rs.getString(2))).list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue,
                        Collectors.toList())));
    }

    /** Narrows the project ownership predicate to the single requested entity branch when {@code entity} is fixed. */
    private static String inProjectFor(HistoryEntity entity) {
        if (entity == null) {
            return IN_PROJECT;
        }
        return switch (entity) {
            case ISSUE -> ISSUE_DIRECT;
            case SPEC -> SPEC_DIRECT;
            case TASK -> TASK_DIRECT;
            case CRITERION -> CRITERION_DIRECT;
            case ISSUE_CASE, ISSUE_TASK, ISSUE_RELATION, ISSUE_SPEC -> ISSUE_CHILD;
            case SPEC_TASK -> SPEC_CHILD;
            case DELIVERABLE -> DELIVERABLE_IN_PROJECT;
            case CRITERION_LINK -> CRITERION_CHILD;
        };
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public HistoryQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** History ids of one entity in id order, after {@code afterId} (use 0 for the first page). */
    public KeysetPage<Long> idsOfEntity(HistoryEntity entity, String entityId, long afterId, MaxRows maxRows) {
        return KeysetPage.of(jdbc.sql(sqlBuilder.applyLimit("SELECT id FROM history WHERE entity = :entity "
                + "AND entity_id = :entityId AND id > :after ORDER BY id", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("after", afterId)
                .param("row_count", maxRows.value() + 1)
                .query(Long.class).list(), maxRows.value());
    }

    /** The ids matching the filter in id order, after {@code afterId} (use 0 for the first page). */
    public KeysetPage<Long> page(Filter filter, long afterId, MaxRows maxRows) {
        var page = positions(filter, maxRows, DateQuery.NONE, new Position(afterId, null));
        return new KeysetPage<>(page.rows().stream().map(Position::id).toList(), page.truncated());
    }

    public record Position(long id, Instant at) {
    }

    /** Ordered row keys. The service loads the full history rows only after applying the page limit. */
    public KeysetPage<Position> positions(Filter filter, MaxRows maxRows, DateQuery dates, Position after) {
        return positions(filter, maxRows, dates, after, null);
    }

    public KeysetPage<Position> positions(Filter filter, MaxRows maxRows, DateQuery dates, Position after,
            String projectVersionId) {
        StringBuilder sql = new StringBuilder("SELECT h.id, h.occurred_at ");
        appendMatching(sql, filter, dates, projectVersionId);
        if (dates.sort() != null) {
            if (after != null) {
                dates.appendSeek(sql, "h.id", after.at(), false);
            }
            dates.appendOrder(sql, "h.id", false);
        } else {
            if (after != null) {
                sql.append(" AND h.id > :after");
            }
            sql.append(" ORDER BY h.id");
        }
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count"))
                .param("row_count", maxRows.value() + 1), filter, dates, projectVersionId);
        if (after != null) {
            spec = dates.sort() == null ? spec.param("after", after.id())
                    : dates.bindSeek(spec, after.at(), after.id());
        }
        return KeysetPage.of(spec.query((rs, n) -> new Position(rs.getLong("id"),
                UtcTime.read(rs, "occurred_at"))).list(), maxRows.value());
    }

    public long count(Filter filter, DateQuery dates, String projectVersionId) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) ");
        appendMatching(sql, filter, dates, projectVersionId);
        return bindMatching(jdbc.sql(sql.toString()), filter, dates, projectVersionId)
                .query(Long.class).single();
    }

    private static void appendMatching(StringBuilder sql, Filter filter, DateQuery dates, String projectVersionId) {
        sql.append("FROM history h WHERE h.id > 0");
        if (!filter.ids().isEmpty()) {
            sql.append(" AND h.id IN (:ids)");
        }
        if (filter.idFrom() != null) {
            sql.append(" AND h.id >= :idFrom");
        }
        if (filter.idTo() != null) {
            sql.append(" AND h.id <= :idTo");
        }
        if (filter.entity() != null) {
            sql.append(" AND h.entity = :entity");
        }
        if (filter.entityId() != null) {
            sql.append(" AND h.entity_id = :entityId");
        }
        if (projectVersionId != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM project_version_item ref WHERE ref.project_id = :project "
                    + "AND ref.version_id = :projectVersionId AND ").append(VERSION_OWNER).append(")");
        } else if (filter.project() != null) {
            sql.append(" AND ").append(inProjectFor(filter.entity()));
        }
        if (filter.op() != null) {
            sql.append(" AND h.op = :op");
        }
        if (filter.author() != null) {
            sql.append(" AND h.author_id = :author");
        }
        if (filter.atFrom() != null) {
            sql.append(" AND h.occurred_at >= :atFrom");
        }
        if (filter.atTo() != null) {
            sql.append(" AND h.occurred_at <= :atTo");
        }
        dates.appendRange(sql);
    }

    private static JdbcClient.StatementSpec bindMatching(JdbcClient.StatementSpec spec, Filter filter, DateQuery dates,
            String projectVersionId) {
        if (!filter.ids().isEmpty()) {
            spec = spec.param("ids", filter.ids());
        }
        if (filter.idFrom() != null) {
            spec = spec.param("idFrom", filter.idFrom());
        }
        if (filter.idTo() != null) {
            spec = spec.param("idTo", filter.idTo());
        }
        if (filter.entity() != null) {
            spec = spec.param("entity", filter.entity().name());
        }
        if (filter.entityId() != null) {
            spec = spec.param("entityId", filter.entityId());
        }
        if (filter.project() != null) {
            spec = spec.param("project", filter.project().value());
        }
        spec = ProjectVersionRepository.bindItemFilter(spec, projectVersionId);
        if (filter.op() != null) {
            spec = spec.param("op", filter.op().name());
        }
        if (filter.author() != null) {
            spec = spec.param("author", filter.author());
        }
        if (filter.atFrom() != null) {
            spec = spec.param("atFrom", UtcTime.toDb(filter.atFrom()));
        }
        if (filter.atTo() != null) {
            spec = spec.param("atTo", UtcTime.toDb(filter.atTo()));
        }
        return dates.bindRange(spec);
    }

    /** Lightweight transition projection (omitting {@code before_data} and {@code changes} blobs), oldest first. */
    public record TransitionRow(String fromState, String toState, ActorId authorId) {
    }

    /** Lightweight history metadata projection (omitting {@code before_data} and {@code changes} blobs). */
    public record SummaryRow(long id, Instant at, ActorId authorId, String login, ActorAssurance actorAssurance,
            HistoryOp op, String reason) {
    }

    public Instant firstCreationAt(HistoryEntity entity, String entityId) {
        List<Instant> matches = jdbc.sql(sqlBuilder.applyLimit("SELECT occurred_at FROM history WHERE entity = :entity "
                + "AND entity_id = :entityId AND op IN ('CREATE', 'IMPORT') ORDER BY id", "1"))
                .param("entity", entity.name()).param("entityId", entityId)
                .query((rs, n) -> UtcTime.read(rs, "occurred_at")).list();
        return matches.isEmpty() ? null : matches.getFirst();
    }

    /**
     * The newest history ids of one entity, newest first, without the rows imported from another ledger when
     * {@code withoutImport} is set; at most {@code count} ids.
     */
    public List<Long> newestOfEntity(HistoryEntity entity, String entityId, boolean withoutImport, int count) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT id FROM history WHERE entity = :entity AND entity_id = :entityId"
                + (withoutImport ? " AND op <> 'IMPORT'" : "") + " ORDER BY occurred_at DESC, id DESC", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("row_count", count)
                .query(Long.class).list();
    }

    /**
     * Transition metadata of one entity in chronological id order without reading {@code before_data} or
     * {@code changes} JSON payloads into heap.
     */
    public List<TransitionRow> transitionsOfEntity(HistoryEntity entity, String entityId) {
        return jdbc.sql("SELECT from_state, to_state, author_id FROM history "
                + "WHERE entity = :entity AND entity_id = :entityId AND op = 'TRANSITION' ORDER BY id")
                .param("entity", entity.name())
                .param("entityId", entityId)
                .query((rs, n) -> new TransitionRow(rs.getString("from_state"), rs.getString("to_state"),
                        ActorId.ofStored(rs.getString("author_id"))))
                .list();
    }

    /**
     * The newest history metadata summaries of one entity, newest first, without reading {@code before_data} or
     * {@code changes} JSON payloads into heap.
     */
    public List<SummaryRow> newestSummariesOfEntity(HistoryEntity entity, String entityId, boolean withoutImport,
            int count) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT id, occurred_at, author_id, login, actor_assurance, op, reason "
                + "FROM history WHERE entity = :entity AND entity_id = :entityId"
                + (withoutImport ? " AND op <> 'IMPORT'" : "") + " ORDER BY occurred_at DESC, id DESC", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("row_count", count)
                .query((rs, n) -> new SummaryRow(rs.getLong("id"), UtcTime.read(rs, "occurred_at"),
                        ActorId.ofStored(rs.getString("author_id")), rs.getString("login"),
                        ActorAssurance.valueOf(rs.getString("actor_assurance")),
                        HistoryOp.valueOf(rs.getString("op")), rs.getString("reason")))
                .list();
    }
}
