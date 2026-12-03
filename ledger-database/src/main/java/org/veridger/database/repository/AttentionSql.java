// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Arrays;
import java.util.stream.Collectors;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;

/**
 * What each kind of attention means in SQL, in one place: the condition on the row of the issue, spec, task, or
 * criterion that makes it an item of the kind.
 */
final class AttentionSql {

    private static final String HAS_DELIVERABLE = "EXISTS (SELECT 1 FROM deliverable x "
            + "WHERE x.target_entity = 'ISSUE' AND x.target_id = issue.id)";

    private static final String CRITERION_NOT_ARCHIVED = "NOT EXISTS (SELECT 1 FROM milestone m "
            + "WHERE m.id = milestone_criterion.milestone_id AND m.status = 'ARCHIVED')";

    private AttentionSql() {
    }

    /** The condition on one row of the table the kind is about (an issue, spec, task, or criterion). */
    static String condition(AttentionKind kind) {
        return switch (kind) {
            case OPEN_WITH_DELIVERABLE -> "status = 'OPEN' AND " + HAS_DELIVERABLE;
            case RESOLVED_WITHOUT_DELIVERABLE -> "status IN ('RESOLVED', 'VERIFIED') AND NOT " + HAS_DELIVERABLE;
            case OPEN_NO_OWNER -> "status = 'OPEN' AND owner_actor_id IS NULL";
            case SPEC_COMPLETED_NOT_VERIFIED -> "status = 'COMPLETED'";
            case TASK_UNKNOWN -> "state = 'UNKNOWN'";
            case DONE_NOT_VERIFIED -> "state = 'COMPLETED'";
            case CRITERION_NOT_MET -> "state = 'NOT_MET' AND " + CRITERION_NOT_ARCHIVED;
            case CRITERION_COMPLETED_NOT_VERIFIED -> "state = 'COMPLETED' AND " + CRITERION_NOT_ARCHIVED;
        };
    }

    /**
     * The condition of a kind that must be about {@code entity}.
     *
     * @throws IllegalArgumentException when the kind is about another entity (a programming error of the caller)
     */
    static String condition(AttentionKind kind, HistoryEntity entity) {
        if (kind.entity() != entity) {
            throw new IllegalArgumentException("not a " + entity.token() + " attention kind: " + kind);
        }
        return condition(kind);
    }

    /** Single-kind SELECT of {@code kind, id, project_id} with optional {@code project} and {@code afterId} filters. */
    static String branch(AttentionKind kind, boolean withProject, boolean withAfterId) {
        return branch(kind, withProject, false, withAfterId);
    }

    /** Single-kind SELECT of {@code kind, id, project_id} with optional {@code project}, {@code milestone}, and {@code afterId} filters. */
    static String branch(AttentionKind kind, boolean withProject, boolean withMilestone, boolean withAfterId) {
        StringBuilder sql = new StringBuilder(String.format("SELECT '%s' AS kind, id, project_id FROM %s WHERE %s",
                kind.name(), table(kind.entity()), condition(kind)));
        if (withProject) {
            sql.append(" AND project_id = :project");
        }
        if (withMilestone) {
            sql.append(milestoneFilter(kind));
        }
        if (withAfterId) {
            sql.append(" AND id > :afterId");
        }
        return sql.toString();
    }

    /** Single-kind SELECT of {@code id} only, for bounded count queries without row hydration. */
    static String idsBranch(AttentionKind kind, boolean withProject) {
        return idsBranch(kind, withProject, false);
    }

    /** Single-kind SELECT of {@code id} only with optional milestone filter, for bounded count queries. */
    static String idsBranch(AttentionKind kind, boolean withProject, boolean withMilestone) {
        StringBuilder sql = new StringBuilder(String.format("SELECT id FROM %s WHERE %s",
                table(kind.entity()), condition(kind)));
        if (withProject) {
            sql.append(" AND project_id = :project");
        }
        if (withMilestone) {
            sql.append(milestoneFilter(kind));
        }
        return sql.toString();
    }

    /** Bounded single-kind row count SQL limited to {@code :row_count} rows so large tables remain O(cap). */
    static String countLimited(SqlBuilder sqlBuilder, AttentionKind kind, boolean withProject) {
        return countLimited(sqlBuilder, kind, withProject, false);
    }

    /** Bounded single-kind row count SQL limited to {@code :row_count} rows with optional milestone filter. */
    static String countLimited(SqlBuilder sqlBuilder, AttentionKind kind, boolean withProject,
            boolean withMilestone) {
        String inner = sqlBuilder.applyLimit(idsBranch(kind, withProject, withMilestone) + " ORDER BY id",
                ":row_count");
        return "SELECT COUNT(*) FROM (" + inner + ") c";
    }

    /** All kinds as one union of {@code kind, id, project_id}, in declaration order. */
    static String items() {
        return Arrays.stream(AttentionKind.values())
                .map(kind -> branch(kind, false, false, false))
                .collect(Collectors.joining(" UNION ALL "));
    }

    private static String table(HistoryEntity entity) {
        return entity == HistoryEntity.CRITERION ? "milestone_criterion" : entity.token();
    }

    private static String milestoneFilter(AttentionKind kind) {
        return switch (kind.entity()) {
            case CRITERION -> " AND milestone_id = :milestoneId";
            case ISSUE -> " AND id IN (SELECT mi.item_id FROM milestone_item mi WHERE mi.project_id = :project"
                    + " AND mi.item_kind = 'issue' AND mi.milestone_id = :milestoneId)";
            case SPEC -> " AND id IN (SELECT mi.item_id FROM milestone_item mi WHERE mi.project_id = :project"
                    + " AND mi.item_kind = 'spec' AND mi.milestone_id = :milestoneId)";
            case TASK -> " AND id IN (SELECT mi.item_id FROM milestone_item mi WHERE mi.project_id = :project"
                    + " AND mi.item_kind = 'task' AND mi.milestone_id = :milestoneId)";
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE ->
                throw new IllegalArgumentException("Unsupported attention entity: " + kind.entity());
        };
    }
}
