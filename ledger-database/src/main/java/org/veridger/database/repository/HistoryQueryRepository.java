// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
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
 * it is about (a fix, case or link row belongs to the defect or condition its id starts with). A spec_task, criterion_link or
 * spec or task deliverable row that stores its owner ({@code history.owner_key}) is read by that id (migration V28 and every
 * write since); the rows that store none are read by the key as before.
 */
@Repository
public class HistoryQueryRepository {

    /**
     * Optional criteria, all combined with AND; null (or an empty id list) means no limit. When {@code allowedProjects} is
     * non-null, results are restricted to projects in that set (empty returns no rows).
     */
    public record Filter(List<Long> ids, Long idFrom, Long idTo, HistoryEntity entity, String entityId,
            ProjectId project, HistoryOp op, String author, Instant atFrom, Instant atTo,
            Set<ProjectId> allowedProjects) {

        public static final Filter NONE = new Filter(List.of(), null, null, null, null, null, null, null, null,
                null, null);

        public Filter(List<Long> ids, Long idFrom, Long idTo, HistoryEntity entity, String entityId,
                ProjectId project, HistoryOp op, String author, Instant atFrom, Instant atTo) {
            this(ids, idFrom, idTo, entity, entityId, project, op, author, atFrom, atTo, null);
        }

        public Filter {
            ids = ids == null ? List.of() : List.copyOf(ids);
            if (allowedProjects != null) {
                TreeSet<ProjectId> sorted = new TreeSet<>(Comparator.comparing(ProjectId::value));
                sorted.addAll(allowedProjects);
                allowedProjects = Collections.unmodifiableSortedSet(sorted);
            }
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
     * The text of {@code key} before its first {@code @} or {@code |} (empty when it holds neither). An issue ID has the fixed
     * {@code <CODE>-<TYPE>-<NUM>} syntax and never contains {@code @} or {@code |}, so the issue that a key of the form
     * {@code <issue id>@...} or {@code <issue id>|...} is about is the one whose id is this text: the row is read by the
     * primary key of the issue, not by comparing the key with the id of every issue of the project. An issue ID cannot be
     * a proper prefix of another issue ID followed by a separator either, so no longest-prefix anti-join is needed.
     */
    private static String beforeFirstSeparator(String key) {
        String at = "POSITION('@' IN " + key + ")";
        String bar = "POSITION('|' IN " + key + ")";
        return "SUBSTRING(" + key + " FROM 1 FOR CASE WHEN " + at + " = 0 THEN (CASE WHEN " + bar + " = 0 THEN 0 ELSE "
                + bar + " - 1 END) WHEN " + bar + " = 0 OR " + at + " < " + bar + " THEN " + at + " - 1 ELSE " + bar
                + " - 1 END)";
    }

    /** The text of {@code key} after its first {@code prefixLength} characters and before the next {@code @}. */
    private static String afterPrefixBeforeAt(String key, int prefixLength) {
        String rest = "SUBSTRING(" + key + " FROM " + (prefixLength + 1) + ")";
        return "SUBSTRING(" + rest + " FROM 1 FOR CASE WHEN POSITION('@' IN " + rest + ") = 0 THEN 0 ELSE POSITION('@' IN "
                + rest + ") - 1 END)";
    }

    /** The row of {@code key} is about an issue whose id is {@code issueId} (a key text) in the project. */
    private static String issueOfInProject(String issueId) {
        return "EXISTS (SELECT 1 FROM issue p WHERE p.id = " + issueId + " AND p.project_id = :project)";
    }

    /**
     * The row is of an entity of {@code table} in the project. A row that stores its owner ({@code owner_key}, written by the
     * application from the command) is read by that id, with no reading of the key: the ids of the entities of the project are
     * looked up in the index of {@code (entity, owner_key, id)}. A row that does not store it (a row written before the column,
     * an imported row, a row whose owner the migration could not tell for sure) is read as before by {@code byKey}, the rule that
     * reads the owner from the key.
     *
     * @param byKey the condition that reads the owner of the row from its key
     */
    private static String ownedByStoredOwner(String table, String byKey) {
        return "(h.owner_key IN (SELECT p.id FROM " + table + " p WHERE p.project_id = :project) "
                + "OR (h.owner_key IS NULL AND " + byKey + "))";
    }

    /** Prefixed deliverable condition gated on the literal prefix before evaluating the table EXISTS subquery. */
    private static String deliverableOf(String prefixLiteral, String existsPredicate) {
        int length = prefixLiteral.length() - 2;
        return "(SUBSTRING(h.entity_id FROM 1 FOR " + length + ") = " + prefixLiteral + " AND " + existsPredicate + ")";
    }

    /** The {@code #} and the SHA-256 hex that end the key of a deliverable whose key is longer than the column. */
    private static final int DIGEST_TAIL_LENGTH = 65;

    /**
     * The history key of a deliverable of the spec or task {@code id}: the row is the one of a deliverable that the
     * spec or task has, so its key is that of the deliverable ({@code HistoryKey.deliverableEntityId}: {@code <token>:<id>@<kind>:<ref>},
     * and for a key longer than the column the first characters, {@code #} and the digest of the reference). The id
     * and the reference are free text with {@code @} in them, so the key cannot be read by its prefix alone: the id
     * of another spec that continues the id with {@code @<kind>:<text>} would take the key of this one.
     *
     * @param id the SQL text of the id of the spec or task
     * @param deliverable the alias that the deliverable table gets
     * @param target the literal of the target entity of the deliverable table ({@code 'SPEC'}, {@code 'TASK'})
     * @param token the literal of the prefix of the key, with the {@code :} ({@code 'spec:'})
     */
    private static String deliverableKeyOf(String id, String deliverable, String target, String token) {
        String key = "(" + token + " || " + id + " || '@' || " + deliverable + ".kind || ':' || " + deliverable
                + ".deliverable_ref)";
        int kept = HistoryEntry.MAX_ENTITY_ID_LENGTH - DIGEST_TAIL_LENGTH;
        int from = token.length() - 1;
        // the key starts with <token><id>@ in any case: that is read first, the deliverables only of the keys that do
        return "(SUBSTRING(h.entity_id FROM " + from + " FOR CHAR_LENGTH(" + id + ")) = " + id
                + " AND SUBSTRING(h.entity_id FROM " + from + " + CHAR_LENGTH(" + id + ") FOR 1) = '@' "
                + "AND EXISTS (SELECT 1 FROM deliverable " + deliverable + " WHERE " + deliverable + ".target_entity = "
                + target + " AND " + deliverable + ".target_id = " + id + " AND (h.entity_id = " + key
                + " OR (CHAR_LENGTH(" + key + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
                + " AND SUBSTRING(h.entity_id FROM " + (kept + 1) + " FOR 1) = '#' AND SUBSTRING(h.entity_id FROM 1 FOR "
                + kept + ") = SUBSTRING(" + key + " FROM 1 FOR " + kept + ")))))";
    }

    private static final String ISSUE_DIRECT = "h.entity_id IN (SELECT i.id FROM issue i WHERE i.project_id = :project)";
    private static final String SPEC_DIRECT = "h.entity_id IN (SELECT s.id FROM spec s WHERE s.project_id = :project)";
    private static final String TASK_DIRECT = "h.entity_id IN (SELECT t.id FROM task t WHERE t.project_id = :project)";
    private static final String CRITERION_DIRECT = "h.entity_id IN (SELECT c.id FROM milestone_criterion c "
            + "WHERE c.project_id = :project)";
    /** A milestone row names its project itself: the milestone id is no key of another project. */
    private static final String MILESTONE_DIRECT = "h.project_id = :project AND h.entity_id IN (SELECT m.id FROM milestone m "
            + "WHERE m.project_id = :project)";
    /**
     * An architecture decision record never moves to another project and its id has the fixed form
     * {@code <CODE>-ADR-NNNN}; a row of one of its links stores the record as its owner (every such row is written with it).
     */
    private static final String ADR_DIRECT = "h.entity_id IN (SELECT a.id FROM adr a WHERE a.project_id = :project)";
    private static final String ADR_CHILD = "h.owner_key IN (SELECT a.id FROM adr a WHERE a.project_id = :project)";
    /** A verification record never moves: the project of its row is the project it was written for. */
    private static final String VERIFICATION_DIRECT = "h.entity_id IN (SELECT v.id FROM verification v "
            + "WHERE v.project_id = :project)";
    /**
     * A row about the test cases of a project (a case, a run, a waiver, the selectors of an issue or a task, or a
     * historical pre-17.0.0 plan entry) is always written with the project of its record, and those records never move.
     */
    private static final String TEST_IN_PROJECT = "h.project_id = :project";
    private static final String ISSUE_CHILD = ownedByStoredOwner("issue",
            issueOfInProject(beforeFirstSeparator("h.entity_id")));
    private static final String SPEC_CHILD = ownedByStoredOwner("spec",
            ownedInProject("spec", HistoryQueryRepository::childOf));
    private static final String CRITERION_CHILD = ownedByStoredOwner("milestone_criterion",
            ownedInProject("milestone_criterion", HistoryQueryRepository::childOf));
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
            + deliverableOf("'issue:'", ownedByStoredOwner("issue", issueOfInProject(afterPrefixBeforeAt("h.entity_id", 6))))
            + " "
            + "OR " + ISSUE_CHILD + " "
            + "OR " + deliverableOf("'spec:'", ownedByStoredOwner("spec",
                    ownedInProject("spec", alias -> deliverableKeyOf(alias + ".id", "dv" + alias, "'SPEC'", "'spec:'")))) + " "
            + "OR " + deliverableOf("'task:'", ownedByStoredOwner("task",
                    ownedInProject("task", alias -> deliverableKeyOf(alias + ".id", "dv" + alias, "'TASK'", "'task:'"))))
            + ")";

    private static final String IN_PROJECT = "("
            + "(h.entity = 'ISSUE' AND " + ISSUE_DIRECT + ") "
            + "OR (h.entity = 'SPEC' AND " + SPEC_DIRECT + ") "
            + "OR (h.entity = 'TASK' AND " + TASK_DIRECT + ") "
            + "OR (h.entity = 'CRITERION' AND " + CRITERION_DIRECT + ") "
            + "OR (h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC', 'ISSUE_RULE_LINK') AND " + ISSUE_CHILD + ") "
            + "OR (h.entity = 'SPEC_TASK' AND " + SPEC_CHILD + ") "
            + "OR (h.entity = 'DELIVERABLE' AND " + DELIVERABLE_IN_PROJECT + ") "
            + "OR (h.entity = 'CRITERION_LINK' AND " + CRITERION_CHILD + ") "
            + "OR (h.entity = 'MILESTONE' AND " + MILESTONE_DIRECT + ") "
            + "OR (h.entity = 'ADR' AND " + ADR_DIRECT + ") "
            + "OR (h.entity = 'ADR_LINK' AND " + ADR_CHILD + ") "
            + "OR (h.entity = 'VERIFICATION' AND " + VERIFICATION_DIRECT + ") "
            + "OR (h.entity IN ('TEST_CASE', 'TEST_PLAN', 'TEST_RUN', 'TEST_SCOPE', 'RULE', 'RULE_PROPOSAL', 'RULE_ACK') AND " + TEST_IN_PROJECT + "))";

    /**
     * The first history row that carries the attachment and is about an entity of one of the projects (a row of a spec or
     * criterion child still reads the longest id that the key starts with; a row about an issue is read by the primary key
     * of the issue, {@link #beforeFirstSeparator}). The answer is whether a row exists: the query stops at the first one in
     * the order of the id instead of counting them all.
     */
    private static final String ATTACHMENT_IN_PROJECTS = """
            SELECT 1 FROM history h
            WHERE h.attachment_id = :attachmentId
              AND (
                h.project_id IN (:projects)
                OR (
                  h.project_id IS NULL
                  AND EXISTS (
                    SELECT 1 FROM project granted WHERE granted.id IN (:projects)
                      AND granted.id = CASE h.entity
                      WHEN 'ISSUE' THEN (SELECT p.project_id FROM issue p WHERE p.id = h.entity_id)
                      WHEN 'SPEC' THEN (SELECT p.project_id FROM spec p WHERE p.id = h.entity_id)
                      WHEN 'TASK' THEN (SELECT p.project_id FROM task p WHERE p.id = h.entity_id)
                      WHEN 'CRITERION' THEN (SELECT p.project_id FROM milestone_criterion p WHERE p.id = h.entity_id)
                      WHEN 'SPEC_TASK' THEN CASE
                        WHEN h.owner_key IS NOT NULL THEN (SELECT p.project_id FROM spec p WHERE p.id = h.owner_key)
                        ELSE (
                          SELECT p.project_id FROM spec p
                          WHERE SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                            AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                            AND NOT EXISTS (
                              SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                                AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id
                                AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')
                            )
                        )
                      END
                      WHEN 'CRITERION_LINK' THEN CASE
                        WHEN h.owner_key IS NOT NULL THEN (SELECT p.project_id FROM milestone_criterion p WHERE p.id = h.owner_key)
                        ELSE (
                          SELECT p.project_id FROM milestone_criterion p
                          WHERE SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id
                            AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|')
                            AND NOT EXISTS (
                              SELECT 1 FROM milestone_criterion q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id)
                                AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id
                                AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')
                            )
                        )
                      END
                      ELSE CASE WHEN h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC', 'ISSUE_RULE_LINK') THEN (
                        SELECT p.project_id FROM issue p WHERE p.id = COALESCE(h.owner_key, %s)
                      ) END
                    END)
                )
              )
            ORDER BY h.id
            """.formatted(beforeFirstSeparator("h.entity_id"));

    private static final String VERIFICATION_EVIDENCE_IN_PROJECTS = """
            SELECT 1 FROM verification_evidence ve
            JOIN verification v ON v.id = ve.verification_id
            WHERE ve.attachment_id = :attachmentId
              AND v.project_id IN (:projects)
            ORDER BY ve.verification_id
            """;

    /** Checks project access for attachments linked through non-deliverable history or verification evidence. */
    public boolean attachmentInProjects(String attachmentId, List<String> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return false;
        }
        String limitedHistory = sqlBuilder.applyLimit(ATTACHMENT_IN_PROJECTS, "1");
        for (List<String> chunk : InLists.chunks(projectIds, 2)) {
            if (!jdbc.sql(limitedHistory).param("attachmentId", attachmentId).param("projects", chunk)
                    .query(Integer.class).list().isEmpty()) {
                return true;
            }
        }
        String limitedEvidence = sqlBuilder.applyLimit(VERIFICATION_EVIDENCE_IN_PROJECTS, "1");
        for (List<String> chunk : InLists.chunks(projectIds)) {
            if (!jdbc.sql(limitedEvidence).param("attachmentId", attachmentId).param("projects", chunk)
                    .query(Integer.class).list().isEmpty()) {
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
        if (!jdbc.sql(sqlBuilder.applyLimit("SELECT 1 FROM history WHERE attachment_id = :attachmentId ORDER BY id", "1"))
                .param("attachmentId", attachmentId).query(Integer.class).list().isEmpty()) {
            return true;
        }
        return !jdbc.sql(sqlBuilder.applyLimit(
                "SELECT 1 FROM verification_evidence WHERE attachment_id = :attachmentId ORDER BY verification_id", "1"))
                .param("attachmentId", attachmentId).query(Integer.class).list().isEmpty();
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
        if (projectIds == null || projectIds.isEmpty()) {
            return false;
        }
        String query = switch (target) {
            case ISSUE -> "SELECT COUNT(*) FROM issue WHERE id = :id AND project_id IN (:projects)";
            case SPEC -> "SELECT COUNT(*) FROM spec WHERE id = :id AND project_id IN (:projects)";
            case TASK -> "SELECT COUNT(*) FROM task WHERE id = :id AND project_id IN (:projects)";
        };
        for (List<String> chunk : InLists.chunks(projectIds)) {
            if (jdbc.sql(query).param("id", id).param("projects", chunk).query(Long.class).single() > 0) {
                return true;
            }
        }
        return false;
    }

    public Map<String, String> caseAttachments(List<String> caseKeys) {
        if (caseKeys == null || caseKeys.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(caseKeys)) {
            jdbc.sql("SELECT entity_id, attachment_id FROM history WHERE entity = 'ISSUE_CASE' "
                    + "AND op = 'CREATE' AND attachment_id IS NOT NULL AND entity_id IN (:caseKeys)")
                    .param("caseKeys", chunk)
                    .query((rs, row) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list().forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return Map.copyOf(out);
    }

    // Direct rows match the linked id. Composite rows belong to the longest matching id,
    // including when that owner is in a different project or has no milestone link. A deliverable row of a spec or task
    // is the one of a deliverable that the spec or task has (deliverableKeyOf; never as the child of an id: a spec
    // named spec:<id> would take it, and never by the prefix alone: an id that continues the id with @<kind>:<text>
    // would take it); an issue id has the fixed syntax without ':', '@' or '|', so a row about an issue is read by the
    // id before the first separator of its key (the primary key of the issue and the item of the milestone).
    // Every linkable kind (issue, spec, task) has its direct row and the arms of its composite rows on the alias ref of
    // milestone_item, while criterion reads milestone_id directly from milestone_criterion.
    //
    // The statements MILESTONES and CRITERION_MILESTONES are compile-time constants so their text is fixed in source.

    /** The position of the first {@code @} and of the first {@code |} in the key of the history row. */
    private static final String KEY_AT = "POSITION('@' IN h.entity_id)";
    private static final String KEY_BAR = "POSITION('|' IN h.entity_id)";

    /** The key of the history row before its first {@code @} or {@code |}, as {@link #beforeFirstSeparator} reads it. */
    private static final String KEY_BEFORE_SEPARATOR = "SUBSTRING(h.entity_id FROM 1 FOR CASE WHEN " + KEY_AT
            + " = 0 THEN (CASE WHEN " + KEY_BAR + " = 0 THEN 0 ELSE " + KEY_BAR + " - 1 END) WHEN " + KEY_BAR
            + " = 0 OR " + KEY_AT + " < " + KEY_BAR + " THEN " + KEY_AT + " - 1 ELSE " + KEY_BAR + " - 1 END)";

    /** The key of the history row after the first 6 characters ({@code issue:}). */
    private static final String KEY_AFTER_ISSUE_PREFIX = "SUBSTRING(h.entity_id FROM 7)";

    /** The text of the key after {@code issue:} and before the next {@code @}, as {@link #afterPrefixBeforeAt} reads it. */
    private static final String ISSUE_OF_DELIVERABLE_KEY = "SUBSTRING(" + KEY_AFTER_ISSUE_PREFIX
            + " FROM 1 FOR CASE WHEN POSITION('@' IN " + KEY_AFTER_ISSUE_PREFIX + ") = 0 THEN 0 ELSE POSITION('@' IN "
            + KEY_AFTER_ISSUE_PREFIX + ") - 1 END)";

    private static final String MILESTONE_ISSUE_ARMS = "(h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', "
            + "'ISSUE_SPEC', 'DELIVERABLE') AND ref.item_id = " + KEY_BEFORE_SEPARATOR
            + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id)) "
            + "OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 6) = 'issue:' AND ref.item_id = "
            + ISSUE_OF_DELIVERABLE_KEY
            + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))";

    /** The id of the item {@code ref} is a prefix of the key of the history row, followed by one of the separators. */
    private static final String ITEM_PREFIXES_KEY = "SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(ref.item_id)) = ref.item_id "
            + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(ref.item_id) + 1 FOR 1) IN ('@', '|')";

    /** The item {@code ref} is a spec of its project, and no longer id of the specs prefixes the key. */
    private static final String SPEC_WITHOUT_LONGER_OWNER = "EXISTS (SELECT 1 FROM spec p WHERE p.id = ref.item_id "
            + "AND p.project_id = ref.project_id) "
            + "AND NOT EXISTS (SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id "
            + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|'))";

    /** The characters of the key of a deliverable that are kept when the key is longer than the column ({@link #deliverableKeyOf}). */
    private static final int KEPT_OF_LONG_KEY = HistoryEntry.MAX_ENTITY_ID_LENGTH - DIGEST_TAIL_LENGTH;

    /** The key of a deliverable of a spec or task, {@code <token><id>@<kind>:<ref>}, for the ids and aliases below. */
    private static final String KEY_OF_REF_SPEC_DELIVERABLE =
            "('spec:' || ref.item_id || '@' || dvp.kind || ':' || dvp.deliverable_ref)";
    private static final String KEY_OF_REF_TASK_DELIVERABLE =
            "('task:' || ref.item_id || '@' || dvp.kind || ':' || dvp.deliverable_ref)";
    private static final String KEY_OF_LONGER_SPEC_DELIVERABLE =
            "('spec:' || q.id || '@' || dvq.kind || ':' || dvq.deliverable_ref)";
    private static final String KEY_OF_LONGER_TASK_DELIVERABLE =
            "('task:' || q.id || '@' || dvq.kind || ':' || dvq.deliverable_ref)";

    /** The key of the row is that of a deliverable of the spec {@code ref.item_id} ({@code deliverableKeyOf("ref.item_id", "dvp", "'SPEC'", "'spec:'")}). */
    private static final String ROW_IS_DELIVERABLE_OF_REF_SPEC =
            "(SUBSTRING(h.entity_id FROM 6 FOR CHAR_LENGTH(ref.item_id)) = ref.item_id "
            + "AND SUBSTRING(h.entity_id FROM 6 + CHAR_LENGTH(ref.item_id) FOR 1) = '@' "
            + "AND EXISTS (SELECT 1 FROM deliverable dvp WHERE dvp.target_entity = 'SPEC' "
            + "AND dvp.target_id = ref.item_id AND (h.entity_id = " + KEY_OF_REF_SPEC_DELIVERABLE
            + " OR (CHAR_LENGTH(" + KEY_OF_REF_SPEC_DELIVERABLE + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND SUBSTRING(h.entity_id FROM " + (KEPT_OF_LONG_KEY + 1) + " FOR 1) = '#' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR " + KEPT_OF_LONG_KEY + ") = SUBSTRING("
            + KEY_OF_REF_SPEC_DELIVERABLE + " FROM 1 FOR " + KEPT_OF_LONG_KEY + ")))))";

    /** As {@link #ROW_IS_DELIVERABLE_OF_REF_SPEC}, for the task {@code ref.item_id}. */
    private static final String ROW_IS_DELIVERABLE_OF_REF_TASK =
            "(SUBSTRING(h.entity_id FROM 6 FOR CHAR_LENGTH(ref.item_id)) = ref.item_id "
            + "AND SUBSTRING(h.entity_id FROM 6 + CHAR_LENGTH(ref.item_id) FOR 1) = '@' "
            + "AND EXISTS (SELECT 1 FROM deliverable dvp WHERE dvp.target_entity = 'TASK' "
            + "AND dvp.target_id = ref.item_id AND (h.entity_id = " + KEY_OF_REF_TASK_DELIVERABLE
            + " OR (CHAR_LENGTH(" + KEY_OF_REF_TASK_DELIVERABLE + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND SUBSTRING(h.entity_id FROM " + (KEPT_OF_LONG_KEY + 1) + " FOR 1) = '#' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR " + KEPT_OF_LONG_KEY + ") = SUBSTRING("
            + KEY_OF_REF_TASK_DELIVERABLE + " FROM 1 FOR " + KEPT_OF_LONG_KEY + ")))))";

    /** The key of the row is that of a deliverable of a spec {@code q.id} ({@code deliverableKeyOf("q.id", "dvq", "'SPEC'", "'spec:'")}). */
    private static final String ROW_IS_DELIVERABLE_OF_LONGER_SPEC =
            "(SUBSTRING(h.entity_id FROM 6 FOR CHAR_LENGTH(q.id)) = q.id "
            + "AND SUBSTRING(h.entity_id FROM 6 + CHAR_LENGTH(q.id) FOR 1) = '@' "
            + "AND EXISTS (SELECT 1 FROM deliverable dvq WHERE dvq.target_entity = 'SPEC' "
            + "AND dvq.target_id = q.id AND (h.entity_id = " + KEY_OF_LONGER_SPEC_DELIVERABLE
            + " OR (CHAR_LENGTH(" + KEY_OF_LONGER_SPEC_DELIVERABLE + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND SUBSTRING(h.entity_id FROM " + (KEPT_OF_LONG_KEY + 1) + " FOR 1) = '#' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR " + KEPT_OF_LONG_KEY + ") = SUBSTRING("
            + KEY_OF_LONGER_SPEC_DELIVERABLE + " FROM 1 FOR " + KEPT_OF_LONG_KEY + ")))))";

    /** As {@link #ROW_IS_DELIVERABLE_OF_LONGER_SPEC}, for a task {@code q.id}. */
    private static final String ROW_IS_DELIVERABLE_OF_LONGER_TASK =
            "(SUBSTRING(h.entity_id FROM 6 FOR CHAR_LENGTH(q.id)) = q.id "
            + "AND SUBSTRING(h.entity_id FROM 6 + CHAR_LENGTH(q.id) FOR 1) = '@' "
            + "AND EXISTS (SELECT 1 FROM deliverable dvq WHERE dvq.target_entity = 'TASK' "
            + "AND dvq.target_id = q.id AND (h.entity_id = " + KEY_OF_LONGER_TASK_DELIVERABLE
            + " OR (CHAR_LENGTH(" + KEY_OF_LONGER_TASK_DELIVERABLE + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND SUBSTRING(h.entity_id FROM " + (KEPT_OF_LONG_KEY + 1) + " FOR 1) = '#' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR " + KEPT_OF_LONG_KEY + ") = SUBSTRING("
            + KEY_OF_LONGER_TASK_DELIVERABLE + " FROM 1 FOR " + KEPT_OF_LONG_KEY + ")))))";

    private static final String MILESTONE_SPEC_ARMS = "(h.entity = 'SPEC_TASK' AND " + ITEM_PREFIXES_KEY + " AND "
            + SPEC_WITHOUT_LONGER_OWNER + ") OR (h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:' AND "
            + ROW_IS_DELIVERABLE_OF_REF_SPEC + " AND "
            + "EXISTS (SELECT 1 FROM spec p WHERE p.id = ref.item_id AND p.project_id = ref.project_id) "
            + "AND NOT EXISTS (SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) AND "
            + ROW_IS_DELIVERABLE_OF_LONGER_SPEC + "))";

    private static final String MILESTONE_TASK_ARMS = "(h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:' AND "
            + ROW_IS_DELIVERABLE_OF_REF_TASK + " AND "
            + "EXISTS (SELECT 1 FROM task p WHERE p.id = ref.item_id AND p.project_id = ref.project_id) "
            + "AND NOT EXISTS (SELECT 1 FROM task q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(ref.item_id) AND "
            + ROW_IS_DELIVERABLE_OF_LONGER_TASK + "))";

    private static final String CRITERION_ROWS = "h.entity = 'CRITERION_LINK'";

    private static final String MILESTONE_CRITERION_UNKEYED_ARMS = "(SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id "
            + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|') "
            + "AND NOT EXISTS (SELECT 1 FROM milestone_criterion q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id "
            + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|')))";

    private static String inMilestone(String kindLiteral, String directEntityLiteral, String arms, String gate,
            String ownerTable) {
        String items = "SELECT 1 FROM milestone_item ref WHERE ref.project_id = :project "
                + "AND ref.milestone_id = :milestoneId AND ref.item_kind = " + kindLiteral;
        if (ownerTable == null) {
            String direct = "(h.entity = " + directEntityLiteral + " AND h.entity_id IN (SELECT ref.item_id FROM "
                    + "milestone_item ref WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId "
                    + "AND ref.item_kind = " + kindLiteral + "))";
            return "(" + direct + " OR (" + gate + " AND EXISTS (" + items + " AND (" + arms + "))))";
        }
        String owners = "SELECT ref.item_id FROM milestone_item ref JOIN " + ownerTable
                + " p ON p.id = ref.item_id AND p.project_id = ref.project_id WHERE ref.project_id = :project "
                + "AND ref.milestone_id = :milestoneId AND ref.item_kind = " + kindLiteral;
        String direct = "(h.entity = " + directEntityLiteral + " AND h.entity_id IN (" + owners + "))";
        return "(" + direct + " OR (" + gate + " AND (h.owner_key IN (" + owners + ") OR (h.owner_key IS NULL AND EXISTS ("
                + items + " AND (" + arms + "))))))";
    }

    private static String inCriterionMilestone() {
        String ids = "SELECT c.id FROM milestone_criterion c WHERE c.project_id = :project AND c.milestone_id = :milestoneId";
        String direct = "(h.entity = 'CRITERION' AND h.entity_id IN (" + ids + "))";
        String unkeyed = "EXISTS (SELECT 1 FROM milestone_criterion p WHERE p.project_id = :project "
                + "AND p.milestone_id = :milestoneId AND " + MILESTONE_CRITERION_UNKEYED_ARMS + ")";
        return "(" + direct + " OR (" + CRITERION_ROWS + " AND (h.owner_key IN (" + ids
                + ") OR (h.owner_key IS NULL AND " + unkeyed + "))))";
    }

    /** The rows of an issue that are read by the key (issue rows store no owner for the milestone filter). */
    private static final String ISSUE_ROWS = "h.entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_RELATION', 'ISSUE_SPEC', "
            + "'DELIVERABLE')";
    /** The rows that store a spec as their owner: its links to tasks and its deliverables. */
    private static final String SPEC_ROWS = "(h.entity = 'SPEC_TASK' OR (h.entity = 'DELIVERABLE' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:'))";
    /** The rows that store a task as their owner: its deliverables. */
    private static final String TASK_ROWS = "(h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:')";

    private static final String MILESTONE_OWNER_OF_ISSUE = "(ref.item_kind = 'issue' AND ((h.entity = 'ISSUE' "
            + "AND h.entity_id = ref.item_id) OR " + MILESTONE_ISSUE_ARMS + "))";
    private static final String MILESTONE_OWNER_OF_SPEC = "(ref.item_kind = 'spec' AND ((h.entity = 'SPEC' "
            + "AND h.entity_id = ref.item_id) OR (h.owner_key IS NULL AND (" + MILESTONE_SPEC_ARMS + "))"
            + " OR (" + SPEC_ROWS + " AND h.owner_key = ref.item_id AND EXISTS "
            + "(SELECT 1 FROM spec p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))))";
    private static final String MILESTONE_OWNER_OF_TASK = "(ref.item_kind = 'task' AND ((h.entity = 'TASK' "
            + "AND h.entity_id = ref.item_id) OR (h.owner_key IS NULL AND (" + MILESTONE_TASK_ARMS + "))"
            + " OR (" + TASK_ROWS + " AND h.owner_key = ref.item_id AND EXISTS "
            + "(SELECT 1 FROM task p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))))";

    /** The history row belongs to a linkable item of the row {@code ref} of milestone_item. */
    private static final String MILESTONE_OWNER = "(" + MILESTONE_OWNER_OF_ISSUE + " OR " + MILESTONE_OWNER_OF_SPEC
            + " OR " + MILESTONE_OWNER_OF_TASK + ")";

    /** The rows of an architecture decision record of the milestone: its own rows and the rows of its links (by their owner). */
    private static final String IN_ADR_MILESTONE = "((h.entity = 'ADR' AND h.entity_id IN (SELECT ref.item_id FROM "
            + "milestone_item ref WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId "
            + "AND ref.item_kind = 'adr')) OR (h.entity = 'ADR_LINK' AND h.owner_key IN (SELECT ref.item_id FROM "
            + "milestone_item ref WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId "
            + "AND ref.item_kind = 'adr')))";

    /**
     * The rows of the test cases of the milestone: a case linked to it or a waiver asked for it, a run published for it,
     * and a change of the test scope of one of its issues or tasks (written with the issue or task as its owner).
     */
    private static final String IN_TEST_MILESTONE = "(h.project_id = :project AND ("
            + "(h.entity = 'TEST_RUN' AND h.entity_id IN (SELECT tu.id FROM test_run tu "
            + "WHERE tu.project_id = :project AND tu.milestone_id = :milestoneId)) "
            + "OR (h.entity = 'TEST_CASE' AND ("
            + "h.owner_key = :milestoneId "
            + "OR h.owner_key IN (SELECT tw.id FROM test_case_waiver tw "
            + "WHERE tw.project_id = :project AND tw.milestone_id = :milestoneId) "
            + "OR (h.op NOT IN ('LINK', 'UNLINK') "
            + "AND (h.owner_key IS NULL OR h.owner_key = h.entity_id) "
            + "AND (h.entity_id IN (SELECT tcm.case_id FROM test_case_milestone tcm "
            + "WHERE tcm.project_id = :project AND tcm.milestone_id = :milestoneId) "
            + "OR h.entity_id IN (SELECT tc.prior_id FROM test_case tc JOIN test_case_milestone tcm "
            + "ON tcm.project_id = tc.project_id AND tcm.case_id = tc.id "
            + "WHERE tc.project_id = :project AND tcm.milestone_id = :milestoneId AND tc.prior_id IS NOT NULL))))) "
            + "OR (h.entity = 'TEST_SCOPE' AND h.owner_key IN (SELECT ref.item_id FROM milestone_item ref "
            + "WHERE ref.project_id = :project AND ref.milestone_id = :milestoneId AND ref.item_kind IN ('issue', 'task')))))";

    /**
     * The history row belongs to an item or criterion of milestone {@code :milestoneId} of project {@code :project}, is a row
     * of that milestone itself (its creation, rename, description or move), is a row of one of its decision records, or is a
     * row of its test cases.
     */
    static final String IN_MILESTONE = "("
            + inMilestone("'issue'", "'ISSUE'", MILESTONE_ISSUE_ARMS, ISSUE_ROWS, null) + " OR "
            + inMilestone("'spec'", "'SPEC'", MILESTONE_SPEC_ARMS, SPEC_ROWS, "spec") + " OR "
            + inMilestone("'task'", "'TASK'", MILESTONE_TASK_ARMS, TASK_ROWS, "task") + " OR "
            + inCriterionMilestone() + " OR "
            + "(h.entity = 'MILESTONE' AND h.project_id = :project AND h.entity_id = :milestoneId) OR "
            + IN_ADR_MILESTONE + " OR "
            + IN_TEST_MILESTONE
            + ")";

    /** Compile-time constant statement resolving milestones for unkeyed history rows backed by {@code milestone_item}. */
    static final String MILESTONES = "SELECT DISTINCT h.id, m.name FROM history h "
            + "JOIN milestone_item ref ON " + MILESTONE_OWNER
            + " JOIN milestone m ON m.project_id = ref.project_id AND m.id = ref.milestone_id"
            + " WHERE h.id IN (:ids) ORDER BY h.id, m.name";

    /** Compile-time constant statement resolving milestones for unkeyed {@code CRITERION_LINK} history rows. */
    static final String CRITERION_MILESTONES = "SELECT DISTINCT h.id, m.name FROM history h "
            + "JOIN milestone_criterion p ON h.owner_key IS NULL AND " + CRITERION_ROWS
            + " AND " + MILESTONE_CRITERION_UNKEYED_ARMS
            + " JOIN milestone m ON m.id = p.milestone_id"
            + " WHERE h.id IN (:ids) ORDER BY h.id, m.name";

    /**
     * Resolved project IDs and assigned milestone names for a page of history rows, keyed by {@code history.id}.
     */
    public record PageMeta(Map<Long, String> projects, Map<Long, List<String>> milestones) {
        public static final PageMeta EMPTY = new PageMeta(Map.of(), Map.of());
    }

    private record HistoryMetaRow(long id, HistoryEntity entity, String entityId, String ownerKey, String projectId) {}

    private record OwnerTarget(HistoryEntity kind, String itemId) {}

    private static final String CHILD_OF_P = "(SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(p.id)) = p.id "
            + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(p.id) + 1 FOR 1) IN ('@', '|'))";
    private static final String CHILD_OF_Q = "(SUBSTRING(h.entity_id FROM 1 FOR CHAR_LENGTH(q.id)) = q.id "
            + "AND SUBSTRING(h.entity_id FROM CHAR_LENGTH(q.id) + 1 FOR 1) IN ('@', '|'))";
    private static final String KEY_OF_P_SPEC_DELIVERABLE =
            "('spec:' || p.id || '@' || dvp.kind || ':' || dvp.deliverable_ref)";
    private static final String KEY_OF_P_TASK_DELIVERABLE =
            "('task:' || p.id || '@' || dvp.kind || ':' || dvp.deliverable_ref)";
    private static final String ROW_IS_DELIVERABLE_OF_P_SPEC =
            "(SUBSTRING(h.entity_id FROM 6 FOR CHAR_LENGTH(p.id)) = p.id "
            + "AND SUBSTRING(h.entity_id FROM 6 + CHAR_LENGTH(p.id) FOR 1) = '@' "
            + "AND EXISTS (SELECT 1 FROM deliverable dvp WHERE dvp.target_entity = 'SPEC' "
            + "AND dvp.target_id = p.id AND (h.entity_id = " + KEY_OF_P_SPEC_DELIVERABLE
            + " OR (CHAR_LENGTH(" + KEY_OF_P_SPEC_DELIVERABLE + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND SUBSTRING(h.entity_id FROM " + (KEPT_OF_LONG_KEY + 1) + " FOR 1) = '#' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR " + KEPT_OF_LONG_KEY + ") = SUBSTRING("
            + KEY_OF_P_SPEC_DELIVERABLE + " FROM 1 FOR " + KEPT_OF_LONG_KEY + ")))))";
    private static final String ROW_IS_DELIVERABLE_OF_P_TASK =
            "(SUBSTRING(h.entity_id FROM 6 FOR CHAR_LENGTH(p.id)) = p.id "
            + "AND SUBSTRING(h.entity_id FROM 6 + CHAR_LENGTH(p.id) FOR 1) = '@' "
            + "AND EXISTS (SELECT 1 FROM deliverable dvp WHERE dvp.target_entity = 'TASK' "
            + "AND dvp.target_id = p.id AND (h.entity_id = " + KEY_OF_P_TASK_DELIVERABLE
            + " OR (CHAR_LENGTH(" + KEY_OF_P_TASK_DELIVERABLE + ") > " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND CHAR_LENGTH(h.entity_id) = " + HistoryEntry.MAX_ENTITY_ID_LENGTH
            + " AND SUBSTRING(h.entity_id FROM " + (KEPT_OF_LONG_KEY + 1) + " FOR 1) = '#' "
            + "AND SUBSTRING(h.entity_id FROM 1 FOR " + KEPT_OF_LONG_KEY + ") = SUBSTRING("
            + KEY_OF_P_TASK_DELIVERABLE + " FROM 1 FOR " + KEPT_OF_LONG_KEY + ")))))";
    private static final String UNKEYED_SPEC_TASK_PROJECT = "SELECT p.project_id FROM spec p WHERE "
            + CHILD_OF_P + " AND NOT EXISTS (SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) AND "
            + CHILD_OF_Q + ")";
    private static final String UNKEYED_CRITERION_LINK_PROJECT = "SELECT p.project_id FROM milestone_criterion p WHERE "
            + CHILD_OF_P
            + " AND NOT EXISTS (SELECT 1 FROM milestone_criterion q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) AND "
            + CHILD_OF_Q + ")";
    private static final String UNKEYED_DELIVERABLE_SPEC_PROJECT = "SELECT p.project_id FROM spec p WHERE "
            + ROW_IS_DELIVERABLE_OF_P_SPEC
            + " AND NOT EXISTS (SELECT 1 FROM spec q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) AND "
            + ROW_IS_DELIVERABLE_OF_LONGER_SPEC + ")";
    private static final String UNKEYED_DELIVERABLE_TASK_PROJECT = "SELECT p.project_id FROM task p WHERE "
            + ROW_IS_DELIVERABLE_OF_P_TASK
            + " AND NOT EXISTS (SELECT 1 FROM task q WHERE CHAR_LENGTH(q.id) > CHAR_LENGTH(p.id) AND "
            + ROW_IS_DELIVERABLE_OF_LONGER_TASK + ")";
    static final String UNKEYED_PROJECTS = "SELECT h.id, CASE "
            + "WHEN h.entity = 'SPEC_TASK' THEN (" + UNKEYED_SPEC_TASK_PROJECT + ") "
            + "WHEN h.entity = 'CRITERION_LINK' THEN (" + UNKEYED_CRITERION_LINK_PROJECT + ") "
            + "WHEN h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:' THEN ("
            + UNKEYED_DELIVERABLE_SPEC_PROJECT + ") "
            + "WHEN h.entity = 'DELIVERABLE' AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:' THEN ("
            + UNKEYED_DELIVERABLE_TASK_PROJECT + ") "
            + "END AS project_id FROM history h WHERE h.id IN (:ids)";

    /** Current milestones of a page of history targets, including the owners of related records. */
    public Map<Long, List<String>> milestones(List<Long> historyIds) {
        return pageMeta(historyIds).milestones();
    }

    /**
     * Resolves both the owning project ID and current milestones for a page of history rows via indexed primary-key and
     * {@code ix_ms_item_by_item} batch lookups, falling back to prefix SQL only for rows without {@code owner_key}.
     */
    public PageMeta pageMeta(List<Long> historyIds) {
        if (historyIds == null || historyIds.isEmpty()) {
            return PageMeta.EMPTY;
        }
        List<HistoryMetaRow> rows = loadMetaRows(historyIds);
        if (rows.isEmpty()) {
            return PageMeta.EMPTY;
        }
        Map<HistoryMetaRow, OwnerTarget> directTargets = new HashMap<>();
        Map<HistoryEntity, Set<String>> idsByKind = new EnumMap<>(HistoryEntity.class);
        List<Long> unkeyedIds = new ArrayList<>();
        Map<Long, String> milestoneRows = new HashMap<>();
        Map<Long, String> verificationRows = new HashMap<>();
        Map<Long, String> projects = new HashMap<>();
        Map<Long, List<String>> milestones = new HashMap<>();
        for (HistoryMetaRow row : rows) {
            OwnerTarget target = resolveOwnerTarget(row);
            if (target == null) {
                if (row.entity() == HistoryEntity.MILESTONE) {
                    milestoneRows.put(row.id(), row.entityId());
                } else if (row.entity() == HistoryEntity.VERIFICATION) {
                    if (row.projectId() != null) {
                        projects.put(row.id(), row.projectId());
                    } else {
                        verificationRows.put(row.id(), row.entityId());
                    }
                } else if (needsUnkeyedOwnerFallback(row)) {
                    unkeyedIds.add(row.id());
                }
            } else {
                directTargets.put(row, target);
                idsByKind.computeIfAbsent(target.kind(), ignored -> new LinkedHashSet<>()).add(target.itemId());
            }
        }
        resolveDirectMeta(directTargets, idsByKind, projects, milestones);
        resolveUnkeyedMeta(unkeyedIds, projects, milestones);
        resolveMilestoneMeta(milestoneRows, projects, milestones);
        resolveVerificationMeta(verificationRows, projects);
        return new PageMeta(Map.copyOf(projects), milestones.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue()))));
    }

    /** Resolves owning projects for verification history rows whose {@code project_id} was not stored on the row. */
    private void resolveVerificationMeta(Map<Long, String> verificationRows, Map<Long, String> projects) {
        if (verificationRows.isEmpty()) {
            return;
        }
        Map<String, String> found = new HashMap<>();
        for (List<String> chunk : InLists.chunks(new LinkedHashSet<>(verificationRows.values()))) {
            jdbc.sql("SELECT id, project_id FROM verification WHERE id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list()
                    .forEach(entry -> found.put(entry.getKey(), entry.getValue()));
        }
        verificationRows.forEach((historyId, verificationId) -> {
            String projectId = found.get(verificationId);
            if (projectId != null) {
                projects.put(historyId, projectId);
            }
        });
    }

    /** The project and the current name of the milestone of each history row of a milestone (the row is the milestone's). */
    private void resolveMilestoneMeta(Map<Long, String> milestoneRows, Map<Long, String> projects,
            Map<Long, List<String>> milestones) {
        if (milestoneRows.isEmpty()) {
            return;
        }
        Map<String, String[]> found = new HashMap<>();
        for (List<String> chunk : InLists.chunks(new LinkedHashSet<>(milestoneRows.values()))) {
            jdbc.sql("SELECT id, project_id, name FROM milestone WHERE id IN (:ids)").param("ids", chunk)
                    .query(rs -> {
                        found.put(rs.getString(1), new String[] {rs.getString(2), rs.getString(3)});
                    });
        }
        milestoneRows.forEach((historyId, milestoneId) -> {
            String[] milestone = found.get(milestoneId);
            if (milestone != null) {
                projects.put(historyId, milestone[0]);
                milestones.put(historyId, new ArrayList<>(List.of(milestone[1])));
            }
        });
    }

    private List<HistoryMetaRow> loadMetaRows(List<Long> historyIds) {
        List<HistoryMetaRow> out = new ArrayList<>();
        for (List<Long> chunk : InLists.chunks(historyIds)) {
            out.addAll(jdbc.sql("SELECT id, entity, entity_id, owner_key, project_id FROM history WHERE id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, n) -> new HistoryMetaRow(rs.getLong(1), HistoryEntity.valueOf(rs.getString(2)),
                            rs.getString(3), rs.getString(4), rs.getString(5)))
                    .list());
        }
        return out;
    }

    private void resolveDirectMeta(Map<HistoryMetaRow, OwnerTarget> directTargets,
            Map<HistoryEntity, Set<String>> idsByKind, Map<Long, String> projectsOut,
            Map<Long, List<String>> milestonesOut) {
        if (idsByKind.isEmpty()) {
            return;
        }
        Map<HistoryEntity, Map<String, String>> kindProjects = new EnumMap<>(HistoryEntity.class);
        Map<HistoryEntity, Map<String, List<String>>> kindMilestones = new EnumMap<>(HistoryEntity.class);
        for (var entry : idsByKind.entrySet()) {
            HistoryEntity kind = entry.getKey();
            Map<String, String> itemToProject = resolveItemProjects(kind, entry.getValue());
            if (!itemToProject.isEmpty()) {
                kindProjects.put(kind, itemToProject);
                kindMilestones.put(kind, resolveItemMilestones(kind, itemToProject));
            }
        }
        for (var entry : directTargets.entrySet()) {
            HistoryMetaRow row = entry.getKey();
            OwnerTarget target = entry.getValue();
            Map<String, String> itemToProject = kindProjects.get(target.kind());
            if (itemToProject == null) {
                continue;
            }
            String projectId = itemToProject.get(target.itemId());
            if (projectId == null) {
                continue;
            }
            projectsOut.put(row.id(), projectId);
            List<String> rowMilestones = kindMilestones.getOrDefault(target.kind(), Map.of()).get(target.itemId());
            if (rowMilestones != null && !rowMilestones.isEmpty()) {
                milestonesOut.put(row.id(), rowMilestones);
            }
        }
    }

    private void resolveUnkeyedMeta(List<Long> unkeyedIds, Map<Long, String> projectsOut,
            Map<Long, List<String>> milestonesOut) {
        if (unkeyedIds.isEmpty()) {
            return;
        }
        for (List<Long> chunk : InLists.chunks(unkeyedIds)) {
            jdbc.sql(UNKEYED_PROJECTS).param("ids", chunk)
                    .query((rs, n) -> Map.entry(rs.getLong(1), Objects.requireNonNullElse(rs.getString(2), "")))
                    .list().forEach(e -> {
                        if (!e.getValue().isEmpty()) {
                            projectsOut.put(e.getKey(), e.getValue());
                        }
                    });
            jdbc.sql(MILESTONES).param("ids", chunk)
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getString(2)))
                    .list().forEach(e -> appendUniqueName(milestonesOut, e.getKey(), e.getValue()));
            jdbc.sql(CRITERION_MILESTONES).param("ids", chunk)
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getString(2)))
                    .list().forEach(e -> appendUniqueName(milestonesOut, e.getKey(), e.getValue()));
        }
    }

    private static void appendUniqueName(Map<Long, List<String>> target, long id, String name) {
        List<String> names = target.computeIfAbsent(id, ignored -> new ArrayList<>());
        if (!names.contains(name)) {
            names.add(name);
        }
    }

    private Map<String, String> resolveItemProjects(HistoryEntity kind, Collection<String> itemIds) {
        String sql = switch (kind) {
            case ISSUE -> "SELECT id, project_id FROM issue WHERE id IN (:ids)";
            case SPEC -> "SELECT id, project_id FROM spec WHERE id IN (:ids)";
            case TASK -> "SELECT id, project_id FROM task WHERE id IN (:ids)";
            case CRITERION -> "SELECT id, project_id FROM milestone_criterion WHERE id IN (:ids)";
            case ADR -> "SELECT id, project_id FROM adr WHERE id IN (:ids)";
            default -> throw new IllegalArgumentException("Unsupported owner kind: " + kind);
        };
        Map<String, String> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(itemIds)) {
            jdbc.sql(sql).param("ids", chunk)
                    .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list().forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    private Map<String, List<String>> resolveItemMilestones(HistoryEntity kind, Map<String, String> itemToProject) {
        Set<String> projects = new LinkedHashSet<>(itemToProject.values());
        Map<String, List<String>> milestonesByItem = new HashMap<>();
        if (kind == HistoryEntity.CRITERION) {
            for (List<String> projectChunk : InLists.chunks(projects)) {
                for (List<String> itemChunk : InLists.chunks(itemToProject.keySet())) {
                    jdbc.sql("""
                            SELECT c.project_id, c.id, m.name
                            FROM milestone_criterion c
                            JOIN milestone m ON m.id = c.milestone_id
                            WHERE c.project_id IN (:projects) AND c.id IN (:ids)
                            ORDER BY m.name
                            """)
                            .param("projects", projectChunk)
                            .param("ids", itemChunk)
                            .query((rs, n) -> new Object[] { rs.getString(1), rs.getString(2), rs.getString(3) })
                            .list().forEach(r -> addItemMilestone(milestonesByItem, itemToProject,
                                    (String) r[0], (String) r[1], (String) r[2]));
                }
            }
            return milestonesByItem;
        }
        String kindToken = kind.token();
        for (List<String> projectChunk : InLists.chunks(projects)) {
            for (List<String> itemChunk : InLists.chunks(itemToProject.keySet())) {
                jdbc.sql("""
                        SELECT DISTINCT ref.project_id, ref.item_id, m.name
                        FROM milestone_item ref
                        JOIN milestone m ON m.project_id = ref.project_id AND m.id = ref.milestone_id
                        WHERE ref.project_id IN (:projects) AND ref.item_kind = :kind AND ref.item_id IN (:ids)
                        ORDER BY m.name
                        """)
                        .param("projects", projectChunk)
                        .param("kind", kindToken)
                        .param("ids", itemChunk)
                        .query((rs, n) -> new Object[] { rs.getString(1), rs.getString(2), rs.getString(3) })
                        .list().forEach(r -> addItemMilestone(milestonesByItem, itemToProject,
                                (String) r[0], (String) r[1], (String) r[2]));
            }
        }
        return milestonesByItem;
    }

    private static void addItemMilestone(Map<String, List<String>> milestonesByItem,
            Map<String, String> itemToProject, String refProject, String itemId, String milestoneName) {
        if (Objects.equals(refProject, itemToProject.get(itemId))) {
            List<String> names = milestonesByItem.computeIfAbsent(itemId, ignored -> new ArrayList<>());
            if (!names.contains(milestoneName)) {
                names.add(milestoneName);
            }
        }
    }

    private static OwnerTarget resolveOwnerTarget(HistoryMetaRow row) {
        return switch (row.entity()) {
            case ISSUE, SPEC, TASK, CRITERION, ADR -> new OwnerTarget(row.entity(), row.entityId());
            case ADR_LINK -> row.ownerKey() == null ? null : new OwnerTarget(HistoryEntity.ADR, row.ownerKey());
            case ISSUE_CASE, ISSUE_TASK, ISSUE_RELATION, ISSUE_SPEC, ISSUE_RULE_LINK -> issueTarget(
                    row.ownerKey() != null ? row.ownerKey() : beforeFirstSeparatorText(row.entityId()));
            case SPEC_TASK -> row.ownerKey() == null ? null : new OwnerTarget(HistoryEntity.SPEC, row.ownerKey());
            case CRITERION_LINK ->
                row.ownerKey() == null ? null : new OwnerTarget(HistoryEntity.CRITERION, row.ownerKey());
            case DELIVERABLE -> resolveDeliverableTarget(row);
            case MILESTONE, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE,
                    RULE, RULE_PROPOSAL, RULE_ACK -> null;
        };
    }

    private static OwnerTarget resolveDeliverableTarget(HistoryMetaRow row) {
        String key = row.entityId();
        if (key.startsWith("spec:")) {
            return row.ownerKey() == null ? null : new OwnerTarget(HistoryEntity.SPEC, row.ownerKey());
        }
        if (key.startsWith("task:")) {
            return row.ownerKey() == null ? null : new OwnerTarget(HistoryEntity.TASK, row.ownerKey());
        }
        if (key.startsWith("issue:")) {
            return issueTarget(row.ownerKey() != null ? row.ownerKey() : afterPrefixBeforeAtText(key, 6));
        }
        return issueTarget(row.ownerKey() != null ? row.ownerKey() : beforeFirstSeparatorText(key));
    }

    private static OwnerTarget issueTarget(String issueId) {
        return issueId.isEmpty() ? null : new OwnerTarget(HistoryEntity.ISSUE, issueId);
    }

    private static boolean needsUnkeyedOwnerFallback(HistoryMetaRow row) {
        if (row.ownerKey() != null) {
            return false;
        }
        return switch (row.entity()) {
            case SPEC_TASK, CRITERION_LINK -> true;
            case DELIVERABLE -> row.entityId().startsWith("spec:") || row.entityId().startsWith("task:");
            default -> false;
        };
    }

    private static String beforeFirstSeparatorText(String key) {
        int at = key.indexOf('@');
        int bar = key.indexOf('|');
        if (at < 0 && bar < 0) {
            return "";
        }
        int end = (at >= 0 && bar >= 0) ? Math.min(at, bar) : Math.max(at, bar);
        return key.substring(0, end);
    }

    private static String afterPrefixBeforeAtText(String key, int prefixLength) {
        if (key.length() <= prefixLength) {
            return "";
        }
        int at = key.indexOf('@', prefixLength);
        return at < 0 ? "" : key.substring(prefixLength, at);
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
            case ISSUE_CASE, ISSUE_TASK, ISSUE_RELATION, ISSUE_SPEC, ISSUE_RULE_LINK -> ISSUE_CHILD;
            case SPEC_TASK -> SPEC_CHILD;
            case DELIVERABLE -> DELIVERABLE_IN_PROJECT;
            case CRITERION_LINK -> CRITERION_CHILD;
            case MILESTONE -> MILESTONE_DIRECT;
            case ADR -> ADR_DIRECT;
            case ADR_LINK -> ADR_CHILD;
            case VERIFICATION -> VERIFICATION_DIRECT;
            case TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, RULE, RULE_PROPOSAL, RULE_ACK -> TEST_IN_PROJECT;
        };
    }

    private static String inProjectsFor(HistoryEntity entity) {
        return inProjectFor(entity).replace("= :project", "IN (:allowedProjects)");
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int from = 0;
        while ((from = text.indexOf(token, from)) >= 0) {
            count++;
            from += token.length();
        }
        return count;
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

    /** Exact case IDs equivalent to {@code entityId} across v17 canonical {@code id} and pre-v17 {@code prior_id}. */
    public Set<String> equivalentTestCaseIds(String entityId) {
        Set<String> out = new java.util.LinkedHashSet<>();
        out.add(entityId);
        jdbc.sql("SELECT id, prior_id FROM test_case WHERE id = :id OR prior_id = :id")
                .param("id", entityId)
                .query((rs, n) -> {
                    String id = rs.getString(1);
                    String prior = rs.getString(2);
                    if (id != null && (Objects.equals(entityId, id) || Objects.equals(entityId, prior))) {
                        out.add(id);
                        if (prior != null) {
                            out.add(prior);
                        }
                    }
                    return null;
                }).list();
        return out;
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
            String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (isEmptyScope(filter)) {
            return new KeysetPage<>(List.of(), false);
        }
        StringBuilder sql = new StringBuilder("SELECT h.id, h.occurred_at ");
        appendMatching(sql, filter, dates, milestoneId);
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
        String limitedSql = sqlBuilder.applyLimit(sql.toString(), ":row_count");
        int limit = maxRows.value() + 1;
        if (filter.project() == null && filter.allowedProjects() != null) {
            List<String> allowedIds = filter.allowedProjects().stream().map(ProjectId::value).sorted().toList();
            int occurrences = Math.max(1, countOccurrences(limitedSql, ":allowedProjects"));
            List<List<String>> chunks = InLists.chunks(allowedIds, occurrences);
            if (chunks.size() == 1) {
                return KeysetPage.of(fetchPositions(limitedSql, limit, filter, dates, after, milestoneId, chunks.getFirst()),
                        maxRows.value());
            }
            List<Position> merged = new ArrayList<>();
            for (List<String> chunk : chunks) {
                merged.addAll(fetchPositions(limitedSql, limit, filter, dates, after, milestoneId, chunk));
            }
            merged.sort(positionOrder(dates));
            return KeysetPage.of(merged.size() > limit ? merged.subList(0, limit) : merged, maxRows.value());
        }
        return KeysetPage.of(fetchPositions(limitedSql, limit, filter, dates, after, milestoneId, null), maxRows.value());
    }

    private List<Position> fetchPositions(String limitedSql, int limit, Filter filter, DateQuery dates, Position after,
            String milestoneId, List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(limitedSql).param("row_count", limit),
                filter, dates, milestoneId, allowedChunk);
        if (after != null) {
            spec = dates.sort() == null ? spec.param("after", after.id())
                    : dates.bindSeek(spec, after.at(), after.id());
        }
        return spec.query((rs, n) -> new Position(rs.getLong("id"), UtcTime.read(rs, "occurred_at"))).list();
    }

    private static Comparator<Position> positionOrder(DateQuery dates) {
        if (dates.sort() == null) {
            return Comparator.comparingLong(Position::id);
        }
        Comparator<Position> byTime = Comparator.comparing(Position::at).thenComparingLong(Position::id);
        return dates.ascending() ? byTime : byTime.reversed();
    }

    public long count(Filter filter, DateQuery dates, String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (isEmptyScope(filter)) {
            return 0L;
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) ");
        appendMatching(sql, filter, dates, milestoneId);
        String countSql = sql.toString();
        if (filter.project() == null && filter.allowedProjects() != null) {
            List<String> allowedIds = filter.allowedProjects().stream().map(ProjectId::value).sorted().toList();
            int occurrences = Math.max(1, countOccurrences(countSql, ":allowedProjects"));
            long total = 0L;
            for (List<String> chunk : InLists.chunks(allowedIds, occurrences)) {
                total += bindMatching(jdbc.sql(countSql), filter, dates, milestoneId, chunk).query(Long.class).single();
            }
            return total;
        }
        return bindMatching(jdbc.sql(countSql), filter, dates, milestoneId, null).query(Long.class).single();
    }

    private static boolean isEmptyScope(Filter filter) {
        return filter.allowedProjects() != null
                && (filter.allowedProjects().isEmpty()
                        || (filter.project() != null && !filter.allowedProjects().contains(filter.project())));
    }

    /** Whether any row in {@code history} still has {@code project_id IS NULL} (pre-V30 or unresolved pre-existing rows). */
    public boolean hasUnkeyedProjectRows() {
        return !jdbc.sql(sqlBuilder.applyLimit("SELECT 1 FROM history WHERE project_id IS NULL ORDER BY id", "1"))
                .query(Integer.class).list().isEmpty();
    }

    private void appendMatching(StringBuilder sql, Filter filter, DateQuery dates, String milestoneId) {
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
            if (filter.entity() == HistoryEntity.TEST_CASE || filter.entity() == null) {
                sql.append(" AND (h.entity_id = :entityId OR (h.entity = 'TEST_CASE' AND ("
                        + "h.entity_id IN (SELECT tc.prior_id FROM test_case tc "
                        + "WHERE tc.id = :entityId AND tc.prior_id IS NOT NULL) "
                        + "OR h.entity_id IN (SELECT tc.id FROM test_case tc WHERE tc.prior_id = :entityId))))");
            } else {
                sql.append(" AND h.entity_id = :entityId");
            }
        }
        if (milestoneId != null) {
            sql.append(" AND ").append(IN_MILESTONE);
        } else if (filter.project() != null) {
            if (!hasUnkeyedProjectRows()) {
                sql.append(" AND h.project_id = :project");
            } else {
                sql.append(" AND (h.project_id = :project OR (h.project_id IS NULL AND ")
                        .append(inProjectFor(filter.entity())).append("))");
            }
        } else if (filter.allowedProjects() != null) {
            if (!hasUnkeyedProjectRows()) {
                sql.append(" AND h.project_id IN (:allowedProjects)");
            } else {
                sql.append(" AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND ")
                        .append(inProjectsFor(filter.entity())).append("))");
            }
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
            String milestoneId, List<String> allowedChunk) {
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
        } else if (allowedChunk != null) {
            spec = spec.param("allowedProjects", allowedChunk);
        }
        spec = MilestoneRepository.bindItemFilter(spec, milestoneId);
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

    // The reads of the entities of one kind at once (the detail of several ids): one select per chunk of the ids,
    // whatever their number. A result is keyed by the entity id as the row holds it.

    /** The transition metadata of each of the entities in id order (the rows {@link #transitionsOfEntity} reads). */
    public Map<String, List<TransitionRow>> transitionsOfEntities(HistoryEntity entity,
            Collection<String> entityIds) {
        Map<String, List<TransitionRow>> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            jdbc.sql("SELECT entity_id, from_state, to_state, author_id FROM history "
                    + "WHERE entity = :entity AND entity_id IN (:entityIds) AND op = 'TRANSITION' "
                    + "ORDER BY entity_id, id")
                    .param("entity", entity.name())
                    .param("entityIds", chunk)
                    .query((rs, n) -> Map.entry(rs.getString("entity_id"), new TransitionRow(
                            rs.getString("from_state"), rs.getString("to_state"),
                            ActorId.ofStored(rs.getString("author_id")))))
                    .list().forEach(row -> out.computeIfAbsent(row.getKey(), key -> new ArrayList<>())
                            .add(row.getValue()));
        }
        return out;
    }

    /**
     * When each of the entities was first created or imported (the row with the lowest id of those operations, as
     * {@link #firstCreationAt} reads it); an entity without such a row is not in the result.
     */
    public Map<String, Instant> firstCreationsAt(HistoryEntity entity, Collection<String> entityIds) {
        Map<String, Instant> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            jdbc.sql("SELECT entity_id, occurred_at FROM history WHERE entity = :entity "
                    + "AND entity_id IN (:entityIds) AND op IN ('CREATE', 'IMPORT') ORDER BY entity_id, id")
                    .param("entity", entity.name())
                    .param("entityIds", chunk)
                    .query((rs, n) -> Map.entry(rs.getString("entity_id"), UtcTime.read(rs, "occurred_at")))
                    .list().forEach(row -> out.putIfAbsent(row.getKey(), row.getValue()));
        }
        return out;
    }

    /** Lightweight transition metadata projection used by review-reversal checks without loading JSON blobs. */
    public record TransitionMeta(long id, String fromState, String toState, String login, String sourceRef) {
    }

    /** Returns the latest {@code TRANSITION} history row for {@code (entity, entityId)} in descending id order. */
    public Optional<TransitionMeta> latestTransition(HistoryEntity entity, String entityId) {
        return jdbc.sql(sqlBuilder.applyLimit(
                "SELECT id, from_state, to_state, login, source_ref FROM history "
                        + "WHERE entity = :entity AND entity_id = :entityId AND op = 'TRANSITION' ORDER BY id DESC",
                "1"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .query((rs, n) -> new TransitionMeta(rs.getLong("id"), rs.getString("from_state"),
                        rs.getString("to_state"), rs.getString("login"), rs.getString("source_ref")))
                .optional();
    }

    /** Whether any history row for {@code (entity, entityId)} after {@code afterId} was written outside the reviewer channel. */
    public boolean hasNonReviewerChangeAfter(HistoryEntity entity, String entityId, long afterId) {
        return hasNonReviewerChangeAfter(entity, entityId, afterId, Channel.REVIEWER.login());
    }

    /** Batch-reads distinct author IDs across all history rows of {@code entity} matching {@code entityIds}. */
    public List<ActorId> authorsOfEntities(HistoryEntity entity, Collection<String> entityIds) {
        if (entityIds == null || entityIds.isEmpty()) {
            return List.of();
        }
        List<ActorId> authors = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            jdbc.sql("SELECT DISTINCT author_id FROM history WHERE entity = :entity AND entity_id IN (:entityIds)")
                    .param("entity", entity.name())
                    .param("entityIds", chunk)
                    .query((rs, n) -> ActorId.ofStored(rs.getString("author_id")))
                    .list()
                    .forEach(authors::add);
        }
        return List.copyOf(authors);
    }

    /** Whether any history row for {@code (entity, entityId)} after {@code afterId} has a login other than {@code reviewerLogin}. */
    public boolean hasNonReviewerChangeAfter(HistoryEntity entity, String entityId, long afterId,
            String reviewerLogin) {
        return !jdbc.sql(sqlBuilder.applyLimit(
                "SELECT 1 FROM history WHERE entity = :entity AND entity_id = :entityId AND id > :afterId "
                        + "AND (login IS NULL OR login <> :reviewerLogin) ORDER BY id",
                "1"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("afterId", afterId)
                .param("reviewerLogin", reviewerLogin)
                .query(Integer.class).list().isEmpty();
    }

    /**
     * Whether any child history row of {@code childEntity} belonging to {@code ownerKey} (or matching {@code entityIds}
     * when {@code owner_key IS NULL}) after {@code afterId} has a login other than {@code reviewerLogin}.
     */
    public boolean hasChildNonReviewerChangeAfter(HistoryEntity childEntity, String ownerKey,
            Collection<String> entityIds, long afterId, String reviewerLogin) {
        if (!jdbc.sql(sqlBuilder.applyLimit(
                "SELECT 1 FROM history WHERE entity = :entity AND owner_key = :ownerKey AND id > :afterId "
                        + "AND (login IS NULL OR login <> :reviewerLogin) ORDER BY id",
                "1"))
                .param("entity", childEntity.name())
                .param("ownerKey", ownerKey)
                .param("afterId", afterId)
                .param("reviewerLogin", reviewerLogin)
                .query(Integer.class).list().isEmpty()) {
            return true;
        }
        if (entityIds == null || entityIds.isEmpty()) {
            return false;
        }
        String unkeyedSql = sqlBuilder.applyLimit(
                "SELECT 1 FROM history WHERE entity = :entity AND owner_key IS NULL AND entity_id IN (:ids) "
                        + "AND id > :afterId AND (login IS NULL OR login <> :reviewerLogin) ORDER BY id",
                "1");
        for (List<String> chunk : InLists.chunks(entityIds)) {
            if (!jdbc.sql(unkeyedSql)
                    .param("entity", childEntity.name())
                    .param("ids", chunk)
                    .param("afterId", afterId)
                    .param("reviewerLogin", reviewerLogin)
                    .query(Integer.class).list().isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
