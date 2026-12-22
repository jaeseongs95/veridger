// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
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
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * History lists. The ids come in order from a keyset query ({@code id > ?}, ascending); the rows are read through
 * {@link HistoryRepository}. The project of a row is the one it stores ({@code history.project_id}, which the writes
 * store); a row without one (written before migration V30, or whose owner V30 could not find) is of the project of the
 * entity it is about. A case, link or deliverable row belongs to the entity whose id it stores as its owner
 * ({@code history.owner_key}): each write of such a row stores it from its command, and migration V28 (with the import
 * of an older ledger, {@code HistoryOwnerKeyFill}) stored it in the rows written before, wherever exactly one entity can
 * be the owner. A row without an owner is read from its key only where the key names its owner one way, as
 * {@code HistoryKey} reads it: the id of an issue has a fixed syntax without {@code |} or {@code @}, so the text before
 * the first separator is the issue. The id of a spec, task or criterion is free text, so a spec_task, criterion_link or
 * spec or task deliverable row without an owner is one that two entities could own (or none): it belongs to no project,
 * and only a read that is not limited to projects lists it. Its key is never compared with the ids of the entities to
 * pick one.
 */
@Repository
public class HistoryQueryRepository {

    /**
     * Optional criteria, all combined with AND; null (or an empty id list) means no limit. When {@code allowedProjects} is
     * non-null, results are restricted to projects in that set (empty returns no rows).
     */
    public record Filter(@Nullable List<Long> ids, @Nullable Long idFrom, @Nullable Long idTo,
            @Nullable HistoryEntity entity, @Nullable String entityId, @Nullable ProjectId project,
            @Nullable HistoryOp op, @Nullable String author, @Nullable Instant atFrom, @Nullable Instant atTo,
            @Nullable Set<ProjectId> allowedProjects) {

        public static final Filter NONE = new Filter(List.of(), null, null, null, null, null, null, null, null,
                null, null);

        public Filter(@Nullable List<Long> ids, @Nullable Long idFrom, @Nullable Long idTo,
                @Nullable HistoryEntity entity, @Nullable String entityId, @Nullable ProjectId project,
                @Nullable HistoryOp op, @Nullable String author, @Nullable Instant atFrom, @Nullable Instant atTo) {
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

    private static final int ISSUE_PREFIX_LENGTH = "issue:".length();

    /** The text of {@code h.entity_id} after the {@code issue:} prefix and before the next {@code @}. */
    private static String afterPrefixBeforeAt() {
        String rest = "SUBSTRING(h.entity_id FROM " + (ISSUE_PREFIX_LENGTH + 1) + ")";
        return "SUBSTRING(" + rest + " FROM 1 FOR CASE WHEN POSITION('@' IN " + rest + ") = 0 THEN 0 ELSE POSITION('@' IN "
                + rest + ") - 1 END)";
    }

    /** The row of {@code key} is about an issue whose id is {@code issueId} (a key text) in the project. */
    private static String issueOfInProject(String issueId) {
        return "EXISTS (SELECT 1 FROM issue p WHERE p.id = " + issueId + " AND p.project_id = :project)";
    }

    /**
     * The row stores as its owner ({@code owner_key}, written by the application from the command) an entity of {@code table}
     * in the project: the ids of the entities of the project are looked up in the index of {@code (entity, owner_key, id)}.
     */
    private static String storedOwnerInProject(String table) {
        return "h.owner_key IN (SELECT p.id FROM " + table + " p WHERE p.project_id = :project)";
    }

    /**
     * The row is of an issue of the project: by the owner it stores, or, for a row that stores none, by {@code byKey}, which
     * reads the issue from the key by the fixed syntax of an issue id. Only an issue is read so: the owner of a row whose
     * owner is a spec, task or criterion is never read from the key ({@link #storedOwnerInProject}).
     *
     * @param byKey the condition that reads the issue of the row from its key
     */
    private static String ownedByIssueInProject(String byKey) {
        return "(" + storedOwnerInProject("issue") + " OR (h.owner_key IS NULL AND " + byKey + "))";
    }

    /** The row is about an entity of {@code kind}. */
    private static String isOf(HistoryEntity kind) {
        return "h.entity = " + StateParameters.of(kind);
    }

    /** The row is about an entity of one of {@code kinds}. */
    private static String isOfAny(HistoryEntity... kinds) {
        return "h.entity IN (" + StateParameters.of(kinds) + ")";
    }

    /** Prefixed deliverable condition gated on the literal prefix before evaluating the table subquery. */
    private static String deliverableOf(String prefixLiteral, String predicate) {
        int length = prefixLiteral.length() - 2;
        return "(SUBSTRING(h.entity_id FROM 1 FOR " + length + ") = " + prefixLiteral + " AND " + predicate + ")";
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
    private static final String ISSUE_CHILD = ownedByIssueInProject(issueOfInProject(beforeFirstSeparator("h.entity_id")));
    private static final String SPEC_CHILD = storedOwnerInProject("spec");
    private static final String CRITERION_CHILD = storedOwnerInProject("milestone_criterion");
    /**
     * A deliverable row of a spec or task belongs to the spec or task it stores as its owner, and to nothing else: its key
     * {@code <target>:<id>@<kind>:<ref>} holds two free texts with {@code @} in them (the id and the reference), so the key
     * alone does not tell where the id ends. A deliverable row of an issue (a key {@code issue:<issue id>@...}, or
     * {@code <issue id>@...} without the prefix) is read by the fixed syntax of the issue id when it stores no owner.
     */
    private static final String DELIVERABLE_IN_PROJECT = "("
            + deliverableOf("'issue:'", ownedByIssueInProject(issueOfInProject(afterPrefixBeforeAt())))
            + " "
            + "OR " + ISSUE_CHILD + " "
            + "OR " + deliverableOf("'spec:'", storedOwnerInProject("spec")) + " "
            + "OR " + deliverableOf("'task:'", storedOwnerInProject("task"))
            + ")";

    private static final String IN_PROJECT = "("
            + "(" + isOf(HistoryEntity.ISSUE) + " AND " + ISSUE_DIRECT + ") "
            + "OR (" + isOf(HistoryEntity.SPEC) + " AND " + SPEC_DIRECT + ") "
            + "OR (" + isOf(HistoryEntity.TASK) + " AND " + TASK_DIRECT + ") "
            + "OR (" + isOf(HistoryEntity.CRITERION) + " AND " + CRITERION_DIRECT + ") "
            + "OR (" + isOfAny(HistoryEntity.ISSUE_CASE, HistoryEntity.ISSUE_TASK, HistoryEntity.ISSUE_RELATION,
                    HistoryEntity.ISSUE_SPEC, HistoryEntity.ISSUE_RULE_LINK) + " AND " + ISSUE_CHILD + ") "
            + "OR (" + isOf(HistoryEntity.SPEC_TASK) + " AND " + SPEC_CHILD + ") "
            + "OR (" + isOf(HistoryEntity.DELIVERABLE) + " AND " + DELIVERABLE_IN_PROJECT + ") "
            + "OR (" + isOf(HistoryEntity.CRITERION_LINK) + " AND " + CRITERION_CHILD + ") "
            + "OR (" + isOf(HistoryEntity.MILESTONE) + " AND " + MILESTONE_DIRECT + ") "
            + "OR (" + isOf(HistoryEntity.ADR) + " AND " + ADR_DIRECT + ") "
            + "OR (" + isOf(HistoryEntity.ADR_LINK) + " AND " + ADR_CHILD + ") "
            + "OR (" + isOf(HistoryEntity.VERIFICATION) + " AND " + VERIFICATION_DIRECT + ") "
            + "OR (" + isOfAny(HistoryEntity.TEST_CASE, HistoryEntity.TEST_PLAN, HistoryEntity.TEST_RUN,
                    HistoryEntity.TEST_SCOPE, HistoryEntity.RULE, HistoryEntity.RULE_PROPOSAL, HistoryEntity.RULE_ACK)
            + " AND " + TEST_IN_PROJECT + "))";

    /**
     * The first history row that carries the attachment and is about an entity of one of the projects: by the project the
     * row stores, else by the owner it stores, else, for a row of an issue, by the issue that the key names
     * ({@link #beforeFirstSeparator}); a spec_task or criterion_link row without an owner is about no project. The answer is
     * whether a row exists: the query stops at the first one in the order of the id instead of counting them all.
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
                      WHEN %s THEN (SELECT p.project_id FROM issue p WHERE p.id = h.entity_id)
                      WHEN %s THEN (SELECT p.project_id FROM spec p WHERE p.id = h.entity_id)
                      WHEN %s THEN (SELECT p.project_id FROM task p WHERE p.id = h.entity_id)
                      WHEN %s THEN (SELECT p.project_id FROM milestone_criterion p WHERE p.id = h.entity_id)
                      WHEN %s THEN (SELECT p.project_id FROM spec p WHERE p.id = h.owner_key)
                      WHEN %s THEN (SELECT p.project_id FROM milestone_criterion p WHERE p.id = h.owner_key)
                      ELSE CASE WHEN %s THEN (
                        SELECT p.project_id FROM issue p WHERE p.id = COALESCE(h.owner_key, %s)
                      ) END
                    END)
                )
              )
            ORDER BY h.id
            """.formatted(StateParameters.of(HistoryEntity.ISSUE), StateParameters.of(HistoryEntity.SPEC),
            StateParameters.of(HistoryEntity.TASK), StateParameters.of(HistoryEntity.CRITERION),
            StateParameters.of(HistoryEntity.SPEC_TASK), StateParameters.of(HistoryEntity.CRITERION_LINK),
            isOfAny(HistoryEntity.ISSUE_CASE, HistoryEntity.ISSUE_TASK, HistoryEntity.ISSUE_RELATION,
                    HistoryEntity.ISSUE_SPEC, HistoryEntity.ISSUE_RULE_LINK),
            beforeFirstSeparator("h.entity_id"));

    private static final String VERIFICATION_EVIDENCE_IN_PROJECTS = """
            SELECT 1 FROM verification_evidence ve
            JOIN verification v ON v.id = ve.verification_id
            WHERE ve.attachment_id = :attachmentId
              AND v.project_id IN (:projects)
            ORDER BY ve.verification_id
            """;

    /** Checks project access for attachments linked through non-deliverable history or verification evidence. */
    public boolean attachmentInProjects(String attachmentId, @Nullable List<String> projectIds) {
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

    public record DeliverableAttachmentOrigin(String changes, @Nullable String beforeData) {}

    /** Resolve deliverable history by its stored record data, since free-form IDs can resemble composite keys. */
    public List<DeliverableAttachmentOrigin> deliverableAttachmentOrigins(String attachmentId) {
        return jdbc.sql("""
                SELECT original.changes, original.before_data
                FROM history h
                JOIN history original ON original.id = COALESCE(h.corrects_id, h.id)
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
            if (jdbc.sql(query).param("id", id).param("projects", chunk).query(Long.class).single() > 0) {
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
            jdbc.sql("SELECT entity_id, attachment_id FROM history WHERE entity = :entity "
                    + "AND op = :operation AND attachment_id IS NOT NULL AND entity_id IN (:caseKeys)")
                    .param("entity", HistoryEntity.ISSUE_CASE.name()).param("operation", HistoryOp.CREATE.name())
                    .param("caseKeys", chunk)
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2)))
                    .list().forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return Map.copyOf(out);
    }

    // A row of the milestone filter is a direct row of an item or criterion of the milestone, or a case, link or deliverable
    // row whose stored owner is one: the issue, spec or task (on the alias ref of milestone_item) or the criterion (whose
    // milestone_id is in milestone_criterion). An issue id has the fixed syntax without ':', '@' or '|', so the issue of a
    // row of an issue is also read by the id before the first separator of its key (the primary key of the issue and the
    // item of the milestone); the owner of a row of a spec, task or criterion is never read from the key.

    /** The rows of an issue: the milestone filter reads the issue from the key by the fixed syntax of its id. */
    private static final String ISSUE_ROWS = isOfAny(HistoryEntity.ISSUE_CASE, HistoryEntity.ISSUE_TASK,
            HistoryEntity.ISSUE_RELATION, HistoryEntity.ISSUE_SPEC, HistoryEntity.DELIVERABLE);

    private static final String MILESTONE_ISSUE_ARMS = "(" + ISSUE_ROWS + " AND ref.item_id = "
            + beforeFirstSeparator("h.entity_id")
            + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id)) "
            + "OR (" + isOf(HistoryEntity.DELIVERABLE)
            + " AND SUBSTRING(h.entity_id FROM 1 FOR 6) = 'issue:' AND ref.item_id = "
            + afterPrefixBeforeAt()
            + " AND EXISTS (SELECT 1 FROM issue p WHERE p.id = ref.item_id AND p.project_id = ref.project_id))";

    /** The rows of the issues of the milestone: their own rows, and the rows that name one of them by the key. */
    private static String inIssueMilestone() {
        String items = "SELECT 1 FROM milestone_item ref WHERE ref.project_id = :project "
                + "AND ref.milestone_id = :milestoneId AND ref.item_kind = " + StateParameters.token(HistoryEntity.ISSUE);
        String direct = "(" + isOf(HistoryEntity.ISSUE) + " AND h.entity_id IN (" + itemsOfMilestone(HistoryEntity.ISSUE) + "))";
        return "(" + direct + " OR (" + ISSUE_ROWS + " AND EXISTS (" + items + " AND (" + MILESTONE_ISSUE_ARMS + "))))";
    }

    /** The ids of the items of {@code kinds} of the milestone. */
    private static String itemsOfMilestone(HistoryEntity... kinds) {
        return "SELECT ref.item_id FROM milestone_item ref WHERE ref.project_id = :project "
                + "AND ref.milestone_id = :milestoneId AND ref.item_kind IN (" + StateParameters.token(kinds) + ")";
    }

    /**
     * The rows of the specs or tasks of the milestone: their own rows, and the {@code rows} that store one of them as their
     * owner.
     */
    private static String inOwnerMilestone(HistoryEntity kind, String rows, String ownerTable) {
        String owners = "SELECT ref.item_id FROM milestone_item ref JOIN " + ownerTable
                + " p ON p.id = ref.item_id AND p.project_id = ref.project_id WHERE ref.project_id = :project "
                + "AND ref.milestone_id = :milestoneId AND ref.item_kind = " + StateParameters.token(kind);
        String direct = "(" + isOf(kind) + " AND h.entity_id IN (" + owners + "))";
        return "(" + direct + " OR (" + rows + " AND h.owner_key IN (" + owners + ")))";
    }

    /** The rows of the criteria of the milestone: their own rows, and the link rows that store one of them as their owner. */
    private static String inCriterionMilestone() {
        String ids = "SELECT c.id FROM milestone_criterion c WHERE c.project_id = :project AND c.milestone_id = :milestoneId";
        return "((" + isOf(HistoryEntity.CRITERION) + " AND h.entity_id IN (" + ids + ")) OR ("
                + isOf(HistoryEntity.CRITERION_LINK) + " AND h.owner_key IN (" + ids + ")))";
    }

    /** The rows that store a spec as their owner: its links to tasks and its deliverables. */
    private static final String SPEC_ROWS = "(" + isOf(HistoryEntity.SPEC_TASK) + " OR (" + isOf(HistoryEntity.DELIVERABLE)
            + " AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'spec:'))";
    /** The rows that store a task as their owner: its deliverables. */
    private static final String TASK_ROWS = "(" + isOf(HistoryEntity.DELIVERABLE)
            + " AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:')";

    /** The rows of an architecture decision record of the milestone: its own rows and the rows of its links (by their owner). */
    private static final String IN_ADR_MILESTONE = "((" + isOf(HistoryEntity.ADR) + " AND h.entity_id IN ("
            + itemsOfMilestone(HistoryEntity.ADR) + ")) OR (" + isOf(HistoryEntity.ADR_LINK) + " AND h.owner_key IN ("
            + itemsOfMilestone(HistoryEntity.ADR) + ")))";

    /**
     * The rows of the test cases of the milestone, each by the milestone the row stores and never by the links of today: a
     * link or unlink of a case (the milestone is its owner), a waiver asked or decided for it (by the waiver), a sync that
     * changed which cases it holds (the milestone is its owner), a run published for it, and a change of the test scope of one of its
     * issues or tasks (written with the issue or task as its owner). A change of a case itself (its text, its retirement) is
     * of the case and of no milestone, so a case linked to two milestones does not bring the rows of one into the other.
     */
    private static final String IN_TEST_MILESTONE = "(h.project_id = :project AND ("
            + "(" + isOf(HistoryEntity.TEST_RUN) + " AND h.entity_id IN (SELECT tu.id FROM test_run tu "
            + "WHERE tu.project_id = :project AND tu.milestone_id = :milestoneId)) "
            + "OR (" + isOf(HistoryEntity.TEST_CASE) + " AND ("
            + "h.owner_key = :milestoneId "
            + "OR h.owner_key IN (SELECT tw.id FROM test_case_waiver tw "
            + "WHERE tw.project_id = :project AND tw.milestone_id = :milestoneId))) "
            + "OR (" + isOf(HistoryEntity.TEST_PLAN) + " AND h.owner_key = :milestoneId) "
            + "OR (" + isOf(HistoryEntity.TEST_SCOPE) + " AND h.owner_key IN ("
            + itemsOfMilestone(HistoryEntity.ISSUE, HistoryEntity.TASK) + "))))";

    /**
     * The rows of the plan revisions that a ledger kept before test cases were linked to milestones: they name their
     * milestone only in their changes, so the revisions of the milestone are resolved first ({@link #earlierPlanRevisions})
     * and bound in the chunks of {@link MilestoneFilter#parts}.
     */
    private static final String IN_EARLIER_PLANS = "(h.project_id = :project AND " + isOf(HistoryEntity.TEST_PLAN)
            + " AND h.entity_id IN (:earlierPlans))";

    private static final String COUNT_PREFIX = "SELECT COUNT(*) FROM history h WHERE h.id > 0";
    private static final String COUNT_IDS = " AND h.id IN (:ids)";
    private static final String COUNT_SCALARS =
            " AND (CAST(:idFrom AS BIGINT) IS NULL OR h.id >= :idFrom)"
                    + " AND (CAST(:idTo AS BIGINT) IS NULL OR h.id <= :idTo)"
                    + " AND (CAST(:entity AS VARCHAR) IS NULL OR h.entity = :entity)"
                    + " AND (CAST(:entityId AS VARCHAR) IS NULL OR h.entity_id = :entityId"
                    + " OR (:expandTestCase = 1 AND " + isOf(HistoryEntity.TEST_CASE) + " AND ("
                    + "h.entity_id IN (SELECT tc.prior_id FROM test_case tc WHERE tc.id = :entityId AND tc.prior_id IS NOT NULL)"
                    + " OR h.entity_id IN (SELECT tc.id FROM test_case tc WHERE tc.prior_id = :entityId))))"
                    + " AND (CAST(:op AS VARCHAR) IS NULL OR h.op = :op)"
                    + " AND (CAST(:author AS VARCHAR) IS NULL OR h.author_id = :author)"
                    + " AND (CAST(:atFrom AS TIMESTAMP) IS NULL OR h.occurred_at >= :atFrom)"
                    + " AND (CAST(:atTo AS TIMESTAMP) IS NULL OR h.occurred_at <= :atTo)"
                    + " AND (CAST(:dateFrom AS TIMESTAMP) IS NULL OR h.occurred_at >= :dateFrom)"
                    + " AND (CAST(:dateUntil AS TIMESTAMP) IS NULL OR h.occurred_at < :dateUntil)";

    private enum CountScope {
        ALL("", ""),
        MILESTONE(" AND " + IN_MILESTONE, " AND " + IN_MILESTONE),
        MILESTONE_PLANS(" AND (" + IN_MILESTONE + " OR " + IN_EARLIER_PLANS + ")",
                " AND (" + IN_MILESTONE + " OR " + IN_EARLIER_PLANS + ")"),
        /** The rows of further plan revisions that {@link #MILESTONE_PLANS} did not count with the milestone. */
        FURTHER_PLANS(" AND " + IN_EARLIER_PLANS + " AND " + IN_MILESTONE + " IS NOT TRUE",
                " AND " + IN_EARLIER_PLANS + " AND " + IN_MILESTONE + " IS NOT TRUE"),
        PROJECT_KEYED(" AND h.project_id = :project", " AND h.project_id = :project"),
        ALLOWED_KEYED(" AND h.project_id IN (:allowedProjects)", " AND h.project_id IN (:allowedProjects)"),
        PROJECT_UNKEYED_ANY(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + IN_PROJECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + IN_PROJECT + "))"),
        PROJECT_UNKEYED_ISSUE(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + ISSUE_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + ISSUE_DIRECT + "))"),
        PROJECT_UNKEYED_SPEC(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + SPEC_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + SPEC_DIRECT + "))"),
        PROJECT_UNKEYED_TASK(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + TASK_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + TASK_DIRECT + "))"),
        PROJECT_UNKEYED_CRITERION(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + CRITERION_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + CRITERION_DIRECT + "))"),
        PROJECT_UNKEYED_ISSUE_CHILD(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + ISSUE_CHILD + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + ISSUE_CHILD + "))"),
        PROJECT_UNKEYED_SPEC_CHILD(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + SPEC_CHILD + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + SPEC_CHILD + "))"),
        PROJECT_UNKEYED_DELIVERABLE(
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + DELIVERABLE_IN_PROJECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + DELIVERABLE_IN_PROJECT + "))"),
        PROJECT_UNKEYED_CRITERION_CHILD(
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + CRITERION_CHILD + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + CRITERION_CHILD + "))"),
        PROJECT_UNKEYED_MILESTONE(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + MILESTONE_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + MILESTONE_DIRECT + "))"),
        PROJECT_UNKEYED_ADR(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + ADR_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + ADR_DIRECT + "))"),
        PROJECT_UNKEYED_ADR_CHILD(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + ADR_CHILD + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + ADR_CHILD + "))"),
        PROJECT_UNKEYED_VERIFICATION(
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + VERIFICATION_DIRECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + VERIFICATION_DIRECT + "))"),
        PROJECT_UNKEYED_TEST(" AND (h.project_id = :project OR (h.project_id IS NULL AND " + TEST_IN_PROJECT + "))",
                " AND (h.project_id = :project OR (h.project_id IS NULL AND " + TEST_IN_PROJECT + "))"),
        ALLOWED_UNKEYED_ANY(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + IN_PROJECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + IN_PROJECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_ISSUE(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ISSUE_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ISSUE_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_SPEC(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + SPEC_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + SPEC_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_TASK(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + TASK_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + TASK_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_CRITERION(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + CRITERION_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + CRITERION_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_ISSUE_CHILD(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ISSUE_CHILD.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ISSUE_CHILD.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_SPEC_CHILD(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + SPEC_CHILD.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + SPEC_CHILD.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_DELIVERABLE(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + DELIVERABLE_IN_PROJECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + DELIVERABLE_IN_PROJECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_CRITERION_CHILD(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + CRITERION_CHILD.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + CRITERION_CHILD.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_MILESTONE(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + MILESTONE_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + MILESTONE_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_ADR(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ADR_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ADR_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_ADR_CHILD(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ADR_CHILD.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + ADR_CHILD.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_VERIFICATION(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + VERIFICATION_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + VERIFICATION_DIRECT.replace("= :project", "IN (:allowedProjects)") + "))"),
        ALLOWED_UNKEYED_TEST(
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + TEST_IN_PROJECT.replace("= :project", "IN (:allowedProjects)") + "))",
                " AND (h.project_id IN (:allowedProjects) OR (h.project_id IS NULL AND "
                        + TEST_IN_PROJECT.replace("= :project", "IN (:allowedProjects)") + "))");

        final String sql;
        final String sqlWithIds;

        CountScope(String clause, String clauseForIds) {
            this.sql = COUNT_PREFIX + clause + COUNT_SCALARS;
            this.sqlWithIds = COUNT_PREFIX + COUNT_IDS + clauseForIds + COUNT_SCALARS;
        }

        static CountScope projectUnkeyed(@Nullable HistoryEntity entity) {
            if (entity == null) {
                return PROJECT_UNKEYED_ANY;
            }
            return switch (entity) {
                case ISSUE -> PROJECT_UNKEYED_ISSUE;
                case SPEC -> PROJECT_UNKEYED_SPEC;
                case TASK -> PROJECT_UNKEYED_TASK;
                case CRITERION -> PROJECT_UNKEYED_CRITERION;
                case ISSUE_CASE, ISSUE_TASK, ISSUE_RELATION, ISSUE_SPEC, ISSUE_RULE_LINK -> PROJECT_UNKEYED_ISSUE_CHILD;
                case SPEC_TASK -> PROJECT_UNKEYED_SPEC_CHILD;
                case DELIVERABLE -> PROJECT_UNKEYED_DELIVERABLE;
                case CRITERION_LINK -> PROJECT_UNKEYED_CRITERION_CHILD;
                case MILESTONE -> PROJECT_UNKEYED_MILESTONE;
                case ADR -> PROJECT_UNKEYED_ADR;
                case ADR_LINK -> PROJECT_UNKEYED_ADR_CHILD;
                case VERIFICATION -> PROJECT_UNKEYED_VERIFICATION;
                case TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, RULE, RULE_PROPOSAL, RULE_ACK -> PROJECT_UNKEYED_TEST;
            };
        }

        static CountScope allowedUnkeyed(@Nullable HistoryEntity entity) {
            if (entity == null) {
                return ALLOWED_UNKEYED_ANY;
            }
            return switch (entity) {
                case ISSUE -> ALLOWED_UNKEYED_ISSUE;
                case SPEC -> ALLOWED_UNKEYED_SPEC;
                case TASK -> ALLOWED_UNKEYED_TASK;
                case CRITERION -> ALLOWED_UNKEYED_CRITERION;
                case ISSUE_CASE, ISSUE_TASK, ISSUE_RELATION, ISSUE_SPEC, ISSUE_RULE_LINK -> ALLOWED_UNKEYED_ISSUE_CHILD;
                case SPEC_TASK -> ALLOWED_UNKEYED_SPEC_CHILD;
                case DELIVERABLE -> ALLOWED_UNKEYED_DELIVERABLE;
                case CRITERION_LINK -> ALLOWED_UNKEYED_CRITERION_CHILD;
                case MILESTONE -> ALLOWED_UNKEYED_MILESTONE;
                case ADR -> ALLOWED_UNKEYED_ADR;
                case ADR_LINK -> ALLOWED_UNKEYED_ADR_CHILD;
                case VERIFICATION -> ALLOWED_UNKEYED_VERIFICATION;
                case TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, RULE, RULE_PROPOSAL, RULE_ACK -> ALLOWED_UNKEYED_TEST;
            };
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The operations that bring an entity into the ledger. */
    private static final List<String> CREATIONS = List.of(HistoryOp.CREATE.name(), HistoryOp.IMPORT.name());
    private static final String NOT_IMPORTED = " AND op <> " + StateParameters.of(HistoryOp.IMPORT);

    /**
     * The history row belongs to an item or criterion of milestone {@code :milestoneId} of project {@code :project}, is a row
     * of that milestone itself (its creation, rename, description or move), is a row of one of its decision records, or is a
     * row of its test cases.
     */
    static final String IN_MILESTONE = "("
            + inIssueMilestone() + " OR "
            + inOwnerMilestone(HistoryEntity.SPEC, SPEC_ROWS, "spec") + " OR "
            + inOwnerMilestone(HistoryEntity.TASK, TASK_ROWS, "task") + " OR "
            + inCriterionMilestone() + " OR "
            + "(" + isOf(HistoryEntity.MILESTONE) + " AND h.project_id = :project AND h.entity_id = :milestoneId) OR "
            + IN_ADR_MILESTONE + " OR "
            + IN_TEST_MILESTONE
            + ")";

    /**
     * Resolved project IDs and assigned milestone names for a page of history rows, keyed by {@code history.id}.
     */
    public record PageMeta(Map<Long, String> projects, Map<Long, List<String>> milestones) {
        public static final PageMeta EMPTY = new PageMeta(Map.of(), Map.of());
    }

    private record HistoryMetaRow(long id, HistoryEntity entity, String entityId, @Nullable String ownerKey,
            @Nullable String projectId) {}

    private record OwnerTarget(HistoryEntity kind, String itemId) {}

    /** Current milestones of a page of history targets, including the owners of related records. */
    public Map<Long, List<String>> milestones(List<Long> historyIds) {
        return pageMeta(historyIds).milestones();
    }

    /**
     * Resolves both the owning project ID and current milestones for a page of history rows via indexed primary-key and
     * {@code ix_ms_item_by_item} batch lookups of the entity each row is about. A spec_task, criterion_link or spec or task
     * deliverable row without {@code owner_key} is about no entity (its key does not name one), so it has neither.
     */
    public PageMeta pageMeta(@Nullable List<Long> historyIds) {
        if (historyIds == null || historyIds.isEmpty()) {
            return PageMeta.EMPTY;
        }
        List<HistoryMetaRow> rows = loadMetaRows(historyIds);
        if (rows.isEmpty()) {
            return PageMeta.EMPTY;
        }
        Map<HistoryMetaRow, OwnerTarget> directTargets = new HashMap<>();
        Map<HistoryEntity, Set<String>> idsByKind = new EnumMap<>(HistoryEntity.class);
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
                }
            } else {
                directTargets.put(row, target);
                idsByKind.computeIfAbsent(target.kind(), ignored -> new LinkedHashSet<>()).add(target.itemId());
            }
        }
        resolveDirectMeta(directTargets, idsByKind, projects, milestones);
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
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2)))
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
                    .query((rs, _) -> new HistoryMetaRow(rs.getLong(1), HistoryEntity.valueOf(rs.getString(2)),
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
                    .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2)))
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
                            .query((rs, _) -> new Object[] { rs.getString(1), rs.getString(2), rs.getString(3) })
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
                        .query((rs, _) -> new Object[] { rs.getString(1), rs.getString(2), rs.getString(3) })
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

    private static @Nullable OwnerTarget resolveOwnerTarget(HistoryMetaRow row) {
        String ownerKey = row.ownerKey();
        return switch (row.entity()) {
            case ISSUE, SPEC, TASK, CRITERION, ADR -> new OwnerTarget(row.entity(), row.entityId());
            case ADR_LINK -> ownerKey == null ? null : new OwnerTarget(HistoryEntity.ADR, ownerKey);
            case ISSUE_CASE, ISSUE_TASK, ISSUE_RELATION, ISSUE_SPEC, ISSUE_RULE_LINK -> issueTarget(
                    ownerKey != null ? ownerKey : beforeFirstSeparatorText(row.entityId()));
            case SPEC_TASK -> ownerKey == null ? null : new OwnerTarget(HistoryEntity.SPEC, ownerKey);
            case CRITERION_LINK ->
                ownerKey == null ? null : new OwnerTarget(HistoryEntity.CRITERION, ownerKey);
            case DELIVERABLE -> resolveDeliverableTarget(row);
            case MILESTONE, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE,
                    RULE, RULE_PROPOSAL, RULE_ACK -> null;
        };
    }

    private static @Nullable OwnerTarget resolveDeliverableTarget(HistoryMetaRow row) {
        String key = row.entityId();
        String ownerKey = row.ownerKey();
        if (key.startsWith("spec:")) {
            return ownerKey == null ? null : new OwnerTarget(HistoryEntity.SPEC, ownerKey);
        }
        if (key.startsWith("task:")) {
            return ownerKey == null ? null : new OwnerTarget(HistoryEntity.TASK, ownerKey);
        }
        if (key.startsWith("issue:")) {
            return issueTarget(ownerKey != null ? ownerKey : afterPrefixBeforeAtText(key));
        }
        return issueTarget(ownerKey != null ? ownerKey : beforeFirstSeparatorText(key));
    }

    private static @Nullable OwnerTarget issueTarget(String issueId) {
        return issueId.isEmpty() ? null : new OwnerTarget(HistoryEntity.ISSUE, issueId);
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

    private static String afterPrefixBeforeAtText(String key) {
        if (key.length() <= ISSUE_PREFIX_LENGTH) {
            return "";
        }
        int at = key.indexOf('@', ISSUE_PREFIX_LENGTH);
        return at < 0 ? "" : key.substring(ISSUE_PREFIX_LENGTH, at);
    }

    /** Narrows the project ownership predicate to the single requested entity branch when {@code entity} is fixed. */
    private static String inProjectFor(@Nullable HistoryEntity entity) {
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

    private static String inProjectsFor(@Nullable HistoryEntity entity) {
        return inProjectFor(entity).replace("= :project", "IN (:allowedProjects)");
    }

    private static int countAllowedProjectsOccurrences(String text) {
        String token = ":allowedProjects";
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
        this.jdbc = StateParameters.binding(jdbc);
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
                .query((rs, _) -> rs.getLong(1)).list(), maxRows.value());
    }

    /** Exact case IDs equivalent to {@code entityId} across v17 canonical {@code id} and pre-v17 {@code prior_id}. */
    public Set<String> equivalentTestCaseIds(String entityId) {
        Set<String> out = new java.util.LinkedHashSet<>();
        out.add(entityId);
        jdbc.sql("SELECT id, prior_id FROM test_case WHERE id = :id OR prior_id = :id")
                .param("id", entityId)
                .query(rs -> {
                    String id = rs.getString(1);
                    String prior = rs.getString(2);
                    if (id != null && (Objects.equals(entityId, id) || Objects.equals(entityId, prior))) {
                        out.add(id);
                        if (prior != null) {
                            out.add(prior);
                        }
                    }
                });
        return out;
    }

    /** The ids matching the filter in id order, after {@code afterId} (use 0 for the first page). */
    public KeysetPage<Long> page(Filter filter, long afterId, MaxRows maxRows) {
        var page = positions(filter, maxRows, DateQuery.NONE, new Position(afterId, null));
        return new KeysetPage<>(page.rows().stream().map(Position::id).toList(), page.truncated());
    }

    public record Position(long id, @Nullable Instant at) {
    }

    /** Ordered row keys. The service loads the full history rows only after applying the page limit. */
    public KeysetPage<Position> positions(Filter filter, MaxRows maxRows, DateQuery dates, @Nullable Position after) {
        return positions(filter, maxRows, dates, after, null);
    }

    public KeysetPage<Position> positions(Filter filter, MaxRows maxRows, DateQuery dates, @Nullable Position after,
            @Nullable String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return new KeysetPage<>(List.of(), false);
        }
        MilestoneFilter milestone = milestoneFilter(filter, milestoneId);
        StringBuilder sql = new StringBuilder("SELECT h.id, h.occurred_at ");
        appendMatching(sql, filter, dates, milestone);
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
        if (ProjectScope.spansAllowed(filter.project(), filter.allowedProjects())) {
            // across the allowed projects there is no project, and a milestone filter needs one (refused above)
            List<List<String>> chunks = ProjectScope.chunks(Objects.requireNonNull(filter.allowedProjects()),
                    ProjectId::value, Math.max(1, countAllowedProjectsOccurrences(limitedSql)));
            return KeysetPage.of(InLists.firstRows(chunks,
                    chunk -> fetchPositions(limitedSql, limit, filter, dates, after, null, chunk),
                    positionOrder(dates), limit), maxRows.value());
        }
        if (milestone == null) {
            return KeysetPage.of(fetchPositions(limitedSql, limit, filter, dates, after, null, null), maxRows.value());
        }
        // every part reads the rows of the milestone, so a row can come from two of them
        return KeysetPage.of(InLists.firstRows(milestone.parts(),
                part -> fetchPositions(limitedSql, limit, filter, dates, after, part, null), Position::id,
                positionOrder(dates), limit), maxRows.value());
    }

    private List<Position> fetchPositions(String limitedSql, int limit, Filter filter, DateQuery dates,
            @Nullable Position after, @Nullable MilestoneFilter milestone, @Nullable List<String> allowedChunk) {
        JdbcClient.StatementSpec spec = bindMatching(jdbc.sql(limitedSql).param("row_count", limit),
                filter, dates, milestone, allowedChunk);
        if (after != null) {
            spec = dates.sort() == null ? spec.param("after", after.id())
                    : dates.bindSeek(spec, after.at(), after.id());
        }
        return spec.query((rs, _) -> new Position(rs.getLong("id"),
                Objects.requireNonNull(UtcTime.read(rs, "occurred_at")))).list();
    }

    private static Comparator<Position> positionOrder(DateQuery dates) {
        if (dates.sort() == null) {
            return Comparator.comparingLong(Position::id);
        }
        Comparator<Position> byTime = Comparator.comparing((Position p) -> Objects.requireNonNull(p.at()))
                .thenComparingLong(Position::id);
        return dates.ascending() ? byTime : byTime.reversed();
    }

    public long count(Filter filter, DateQuery dates, @Nullable String milestoneId) {
        if (milestoneId != null && filter.project() == null) {
            throw new IllegalArgumentException("milestone filter requires a project");
        }
        if (ProjectScope.excludesAll(filter.project(), filter.allowedProjects())) {
            return 0L;
        }
        MilestoneFilter milestone = milestoneFilter(filter, milestoneId);
        if (milestone != null) {
            List<MilestoneFilter> parts = milestone.parts();
            MilestoneFilter first = parts.getFirst();
            return countPart(first.earlierPlans().isEmpty() ? CountScope.MILESTONE : CountScope.MILESTONE_PLANS, filter, dates,
                    first) + InLists.sum(parts.subList(1, parts.size()),
                    part -> countPart(CountScope.FURTHER_PLANS, filter, dates, part));
        }
        String countSql = countSql(countScope(filter), filter);
        if (ProjectScope.spansAllowed(filter.project(), filter.allowedProjects())) {
            // across the allowed projects there is no project, and a milestone filter needs one (refused above)
            return InLists.sum(ProjectScope.chunks(Objects.requireNonNull(filter.allowedProjects()), ProjectId::value,
                    Math.max(1, countAllowedProjectsOccurrences(countSql))),
                    chunk -> bindCount(jdbc.sql(countSql), filter, dates, null, chunk).query(Long.class).single());
        }
        return bindCount(jdbc.sql(countSql), filter, dates, null, null).query(Long.class).single();
    }

    private long countPart(CountScope scope, Filter filter, DateQuery dates, MilestoneFilter part) {
        return bindCount(jdbc.sql(countSql(scope, filter)), filter, dates, part, null).query(Long.class).single();
    }

    private static String countSql(CountScope scope, Filter filter) {
        return Objects.requireNonNullElse(filter.ids(), List.of()).isEmpty() ? scope.sql : scope.sqlWithIds;
    }

    private CountScope countScope(Filter filter) {
        if (filter.project() != null) {
            return hasUnkeyedProjectRows() ? CountScope.projectUnkeyed(filter.entity()) : CountScope.PROJECT_KEYED;
        }
        if (filter.allowedProjects() != null) {
            return hasUnkeyedProjectRows() ? CountScope.allowedUnkeyed(filter.entity()) : CountScope.ALLOWED_KEYED;
        }
        return CountScope.ALL;
    }

    private static JdbcClient.StatementSpec bindCount(JdbcClient.StatementSpec spec, Filter filter, DateQuery dates,
            @Nullable MilestoneFilter milestone, @Nullable List<String> allowedChunk) {
        if ((dates.from() != null || dates.until() != null) && dates.field() != DateQuery.Column.OCCURRED) {
            throw new IllegalArgumentException("unsupported history date column: " + dates.field());
        }
        HistoryEntity entity = filter.entity();
        HistoryOp op = filter.op();
        ProjectId project = filter.project();
        List<Long> ids = Objects.requireNonNullElse(filter.ids(), List.of());
        int expandTestCase = entity == null || entity == HistoryEntity.TEST_CASE ? 1 : 0;
        spec = spec.param("idFrom", filter.idFrom(), Types.BIGINT)
                .param("idTo", filter.idTo(), Types.BIGINT)
                .param("entity", entity == null ? null : entity.name(), Types.VARCHAR)
                .param("entityId", filter.entityId(), Types.VARCHAR)
                .param("expandTestCase", expandTestCase, Types.INTEGER)
                .param("op", op == null ? null : op.name(), Types.VARCHAR)
                .param("author", filter.author(), Types.VARCHAR)
                .param("atFrom", UtcTime.toDb(filter.atFrom()), Types.TIMESTAMP)
                .param("atTo", UtcTime.toDb(filter.atTo()), Types.TIMESTAMP)
                .param("dateFrom", UtcTime.toDb(dates.from()), Types.TIMESTAMP)
                .param("dateUntil", UtcTime.toDb(dates.until()), Types.TIMESTAMP);
        if (!ids.isEmpty()) {
            spec = spec.param("ids", ids);
        }
        if (project != null) {
            spec = spec.param("project", project.value());
        } else if (allowedChunk != null) {
            spec = spec.param("allowedProjects", allowedChunk);
        }
        spec = MilestoneRepository.bindItemFilter(spec, milestone == null ? null : milestone.milestoneId());
        if (milestone != null && !milestone.earlierPlans().isEmpty()) {
            spec = spec.param("earlierPlans", milestone.earlierPlans());
        }
        return spec;
    }

    /** A milestone filter: the milestone, and the plan revisions that named it before cases were linked to milestones. */
    private record MilestoneFilter(String milestoneId, List<String> earlierPlans) {

        /** The filter cut so that each part binds one chunk of the plan revisions; one part when there are none. */
        List<MilestoneFilter> parts() {
            return earlierPlans.isEmpty() ? List.of(this) : InLists.chunks(earlierPlans).stream()
                    .map(chunk -> new MilestoneFilter(milestoneId, chunk)).toList();
        }
    }

    private @Nullable MilestoneFilter milestoneFilter(Filter filter, @Nullable String milestoneId) {
        return milestoneId == null ? null
                : new MilestoneFilter(milestoneId,
                        earlierPlanRevisions(Objects.requireNonNull(filter.project()).value(), milestoneId));
    }

    /**
     * The ids of the plan revisions of milestone {@code milestoneId} that a ledger published before test cases were linked
     * to milestones. Such a revision stored its own id as its owner and named its milestone in its changes, by the name the
     * milestone had then; the names of the milestone are its name now and every name its own rows recorded. A revision whose
     * milestone cannot be told (a name that no row of the milestone ever held) is of no milestone.
     */
    List<String> earlierPlanRevisions(String project, String milestoneId) {
        Set<String> names = new LinkedHashSet<>(jdbc.sql("SELECT name FROM milestone WHERE project_id = :project "
                + "AND id = :milestoneId").param("project", project).param("milestoneId", milestoneId)
                .query((rs, _) -> rs.getString(1)).list());
        jdbc.sql("SELECT changes FROM history WHERE project_id = :project AND entity = :entity "
                + "AND entity_id = :milestoneId").param("project", project).param("milestoneId", milestoneId)
                .param("entity", HistoryEntity.MILESTONE.name())
                .query((rs, _) -> rs.getString(1)).list()
                .forEach(changes -> names.addAll(changedValues(changes, "name")));
        if (names.isEmpty()) {
            return List.of();
        }
        List<String> revisions = new ArrayList<>();
        jdbc.sql("SELECT entity_id, changes FROM history WHERE project_id = :project AND entity = :entity "
                + "AND op = :operation AND owner_key = entity_id ORDER BY id").param("project", project)
                .param("entity", HistoryEntity.TEST_PLAN.name()).param("operation", HistoryOp.CREATE.name())
                .query(rs -> {
                    List<String> milestone = changedValues(rs.getString("changes"), "milestone");
                    if (!milestone.isEmpty() && names.contains(milestone.getLast())) {
                        revisions.add(rs.getString("entity_id"));
                    }
                });
        return List.copyOf(revisions);
    }

    /** The values a history row records for {@code field} (its changes map a field to [before, after]), nulls left out. */
    private static List<String> changedValues(String changes, String field) {
        Map<String, Object> fields = JSON.readerForMapOf(Object.class).readValue(changes);
        List<String> values = new ArrayList<>(2);
        if (fields.get(field) instanceof List<?> pair) {
            for (Object value : pair) {
                if (value instanceof String text) {
                    values.add(text);
                }
            }
        }
        return values;
    }

    /** Whether any row in {@code history} still has {@code project_id IS NULL} (pre-V30 or unresolved pre-existing rows). */
    public boolean hasUnkeyedProjectRows() {
        return !jdbc.sql(sqlBuilder.applyLimit("SELECT 1 FROM history WHERE project_id IS NULL ORDER BY id", "1"))
                .query(Integer.class).list().isEmpty();
    }

    private void appendMatching(StringBuilder sql, Filter filter, DateQuery dates, @Nullable MilestoneFilter milestone) {
        sql.append("FROM history h WHERE h.id > 0");
        List<Long> ids = Objects.requireNonNullElse(filter.ids(), List.of());
        if (!ids.isEmpty()) {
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
                sql.append(" AND (h.entity_id = :entityId OR (").append(isOf(HistoryEntity.TEST_CASE)).append(" AND ("
                        + "h.entity_id IN (SELECT tc.prior_id FROM test_case tc "
                        + "WHERE tc.id = :entityId AND tc.prior_id IS NOT NULL) "
                        + "OR h.entity_id IN (SELECT tc.id FROM test_case tc WHERE tc.prior_id = :entityId))))");
            } else {
                sql.append(" AND h.entity_id = :entityId");
            }
        }
        if (milestone != null) {
            sql.append(" AND ").append(milestone.earlierPlans().isEmpty() ? IN_MILESTONE
                    : "(" + IN_MILESTONE + " OR " + IN_EARLIER_PLANS + ")");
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
            @Nullable MilestoneFilter milestone, @Nullable List<String> allowedChunk) {
        List<Long> ids = Objects.requireNonNullElse(filter.ids(), List.of());
        if (!ids.isEmpty()) {
            spec = spec.param("ids", ids);
        }
        if (filter.idFrom() != null) {
            spec = spec.param("idFrom", filter.idFrom());
        }
        if (filter.idTo() != null) {
            spec = spec.param("idTo", filter.idTo());
        }
        HistoryEntity entity = filter.entity();
        if (entity != null) {
            spec = spec.param("entity", entity.name());
        }
        if (filter.entityId() != null) {
            spec = spec.param("entityId", filter.entityId());
        }
        ProjectId project = filter.project();
        if (project != null) {
            spec = spec.param("project", project.value());
        } else if (allowedChunk != null) {
            spec = spec.param("allowedProjects", allowedChunk);
        }
        spec = MilestoneRepository.bindItemFilter(spec, milestone == null ? null : milestone.milestoneId());
        if (milestone != null && !milestone.earlierPlans().isEmpty()) {
            spec = spec.param("earlierPlans", milestone.earlierPlans());
        }
        HistoryOp op = filter.op();
        if (op != null) {
            spec = spec.param("op", op.name());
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

    public @Nullable Instant firstCreationAt(HistoryEntity entity, String entityId) {
        List<Instant> matches = jdbc.sql(sqlBuilder.applyLimit("SELECT occurred_at FROM history WHERE entity = :entity "
                + "AND entity_id = :entityId AND op IN (:creations) ORDER BY id", "1"))
                .param("entity", entity.name()).param("entityId", entityId).param("creations", CREATIONS)
                .query((rs, _) -> Objects.<Instant>requireNonNull(UtcTime.read(rs, "occurred_at"))).list();
        return matches.isEmpty() ? null : matches.getFirst();
    }

    /**
     * The newest history ids of one entity, newest first, without the rows imported from another ledger when
     * {@code withoutImport} is set; at most {@code count} ids.
     */
    public List<Long> newestOfEntity(HistoryEntity entity, String entityId, boolean withoutImport, int count) {
        return jdbc.sql(sqlBuilder.applyLimit(
                "SELECT id FROM history WHERE entity = :entity AND entity_id = :entityId"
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
                + "WHERE entity = :entity AND entity_id = :entityId AND op = :transition ORDER BY id")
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
                + "FROM history WHERE entity = :entity AND entity_id = :entityId"
                + (withoutImport ? NOT_IMPORTED : "") + " ORDER BY occurred_at DESC, id DESC", ":row_count"))
                .param("entity", entity.name())
                .param("entityId", entityId)
                .param("row_count", count)
                .query((rs, _) -> new SummaryRow(rs.getLong("id"),
                        Objects.requireNonNull(UtcTime.read(rs, "occurred_at")),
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
                    + "WHERE entity = :entity AND entity_id IN (:entityIds) AND op = :transition "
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
     * When each of the entities was first created or imported (the row with the lowest id of those operations, as
     * {@link #firstCreationAt} reads it); an entity without such a row is not in the result.
     */
    public Map<String, Instant> firstCreationsAt(HistoryEntity entity, Collection<String> entityIds) {
        Map<String, Instant> out = new HashMap<>();
        for (List<String> chunk : InLists.chunks(entityIds)) {
            jdbc.sql("SELECT entity_id, occurred_at FROM history WHERE entity = :entity "
                    + "AND entity_id IN (:entityIds) AND op IN (:creations) ORDER BY entity_id, id")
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

    /** Returns the latest {@code TRANSITION} history row for {@code (entity, entityId)} in descending id order. */
    public Optional<TransitionMeta> latestTransition(HistoryEntity entity, String entityId) {
        return jdbc.sql(sqlBuilder.applyLimit(
                "SELECT id, from_state, to_state, login, source_ref FROM history "
                        + "WHERE entity = :entity AND entity_id = :entityId AND op = :transition ORDER BY id DESC",
                "1"))
                .param("entity", entity.name()).param("transition", HistoryOp.TRANSITION.name())
                .param("entityId", entityId)
                .query((rs, _) -> new TransitionMeta(rs.getLong("id"), rs.getString("from_state"),
                        rs.getString("to_state"), rs.getString("login"), rs.getString("source_ref")))
                .optional();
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
            authors.addAll(jdbc.sql("SELECT DISTINCT author_id FROM history WHERE entity = :entity AND entity_id IN (:entityIds)")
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
            @Nullable Collection<String> entityIds, long afterId, String reviewerLogin) {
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
