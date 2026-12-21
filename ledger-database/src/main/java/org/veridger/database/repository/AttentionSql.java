// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestWaiverState;

/**
 * What each kind of attention means in SQL, in one place: the condition on the row of the issue, spec, task, or
 * criterion that makes it an item of the kind. Every state and kind it compares is a parameter of {@link StateParameters}:
 * a statement that holds a fragment binds them with {@link StateParameters#bind}.
 */
final class AttentionSql {

    private static final String HAS_DELIVERABLE = "EXISTS (SELECT 1 FROM deliverable x "
            + "WHERE x.target_entity = " + text(DeliverableTarget.ISSUE) + " AND x.target_id = issue.id)";

    private static final String CRITERION_NOT_ARCHIVED = "NOT EXISTS (SELECT 1 FROM milestone m "
            + "WHERE m.id = milestone_criterion.milestone_id AND m.status = " + text(MilestoneStatus.ARCHIVED) + ")";

    private static final String ISSUE = text(HistoryEntity.ISSUE);
    private static final String TASK = text(HistoryEntity.TASK);
    private static final String FAILED = text(TestOutcome.FAIL, TestOutcome.ERROR);

    private AttentionSql() {
    }

    /** The parameters of {@code constants} (see {@link StateParameters}); the statement binds them. */
    private static String text(Enum<?>... constants) {
        return StateParameters.of(constants);
    }

    /**
     * The latest move of the issue or task (the newest of its history rows that set a state) is a completion whose test gate the
     * author waived with {@code tests_waived_reason}.
     */
    private static String testsWaived(String entity, String table) {
        return "EXISTS (SELECT 1 FROM test_completion_waiver tw WHERE tw.target_entity = " + entity
                + " AND tw.target_id = " + table + ".id AND tw.history_id = (SELECT MAX(th.id) FROM history th "
                + "WHERE th.entity = " + entity + " AND th.entity_id = " + table + ".id AND th.to_state IS NOT NULL))";
    }

    /**
     * A case of the test scope of the issue or task, active and enabled in the milestone and not waived by a reviewer,
     * failed or errored in a result published after the case was linked to the milestone and after the latest completion
     * of the issue or task: a failure that came after the completion, which the gate could not have seen. The latest result
     * of the case is read from its state row (with CI runs when the project's gate counts them, else its latest non-CI
     * result), so the check costs one row a case whatever the number of runs.
     */
    private static String failedAfterCompletion(String entity, String table, String completedState) {
        String completedAt = "(SELECT MAX(tc.occurred_at) FROM history tc WHERE tc.entity = " + entity
                + " AND tc.entity_id = " + table + ".id AND tc.to_state = " + completedState + ")";
        String ciGateOn = "EXISTS (SELECT 1 FROM project_attr pa WHERE pa.project_id = tm.project_id "
                + "AND pa.attr_name = 'test_ci_gate' AND pa.val_text = 'Y')";
        return "EXISTS (SELECT 1 FROM test_scope_member tm "
                + "JOIN test_case_milestone tcm ON tcm.project_id = tm.project_id "
                + "AND tcm.milestone_id = tm.milestone_id AND tcm.case_id = tm.case_id AND tcm.disabled_flag = 0 "
                + "JOIN test_case tc ON tc.project_id = tm.project_id AND tc.id = tm.case_id AND tc.state = "
                + text(TestCaseState.ACTIVE) + " "
                + "JOIN test_case_state ts ON ts.project_id = tm.project_id AND ts.milestone_id = tm.milestone_id "
                + "AND ts.case_id = tm.case_id "
                + "WHERE tm.owner_entity = " + entity + " AND tm.owner_id = " + table + ".id "
                + "AND NOT EXISTS (SELECT 1 FROM test_case_waiver tcw WHERE tcw.project_id = tm.project_id "
                + "AND tcw.milestone_id = tm.milestone_id AND tcw.case_id = tm.case_id AND tcw.state = "
                + text(TestWaiverState.APPROVED) + ") "
                + "AND ((" + ciGateOn + " AND ts.publish_seq > tcm.linked_seq "
                + "AND ts.outcome IN (" + FAILED + ") AND ts.result_at > " + completedAt + ") "
                + "OR (NOT " + ciGateOn + " AND ts.non_ci_publish_seq > tcm.linked_seq "
                + "AND ts.non_ci_outcome IN (" + FAILED + ") AND ts.non_ci_result_at > " + completedAt + ")))";
    }

    /** The condition on one row of the table the kind is about (an issue, spec, task, or criterion). */
    static String condition(AttentionKind kind) {
        return condition(kind, false);
    }

    /**
     * The condition on one row of the table; when {@code includeArchivedCriteria} is {@code true} (explicit milestone
     * scope), archived-milestone criteria are included just like {@code ledger_stats} and {@code ledger_criteria}.
     */
    static String condition(AttentionKind kind, boolean includeArchivedCriteria) {
        return switch (kind) {
            case OPEN_WITH_DELIVERABLE -> "status = " + text(IssueStatus.OPEN) + " AND " + HAS_DELIVERABLE;
            case RESOLVED_WITHOUT_DELIVERABLE -> "status IN (" + text(IssueStatus.RESOLVED, IssueStatus.VERIFIED)
                    + ") AND NOT " + HAS_DELIVERABLE;
            case OPEN_NO_OWNER -> "status = " + text(IssueStatus.OPEN) + " AND owner_actor_id IS NULL";
            case RESOLVED_TESTS_WAIVED -> "status = " + text(IssueStatus.RESOLVED) + " AND " + testsWaived(ISSUE, "issue");
            case RESOLVED_THEN_FAILED -> "status IN (" + text(IssueStatus.RESOLVED, IssueStatus.VERIFIED) + ") AND "
                    + failedAfterCompletion(ISSUE, "issue", text(IssueStatus.RESOLVED));
            case SPEC_COMPLETED_NOT_VERIFIED -> "status = " + text(SpecStatus.COMPLETED);
            case TASK_UNKNOWN -> "state = " + text(TaskState.UNKNOWN);
            case DONE_NOT_VERIFIED -> "state = " + text(TaskState.COMPLETED);
            case DONE_TESTS_WAIVED -> "state = " + text(TaskState.COMPLETED) + " AND " + testsWaived(TASK, "task");
            case DONE_THEN_FAILED -> "state IN (" + text(TaskState.COMPLETED, TaskState.VERIFIED) + ") AND "
                    + failedAfterCompletion(TASK, "task", text(TaskState.COMPLETED));
            case CRITERION_NOT_MET -> criterion(CriterionState.NOT_MET, includeArchivedCriteria);
            case CRITERION_COMPLETED_NOT_VERIFIED -> criterion(CriterionState.COMPLETED, includeArchivedCriteria);
        };
    }

    /** A criterion in {@code state}, of a milestone that is not archived unless archived ones are asked for too. */
    private static String criterion(CriterionState state, boolean includeArchivedCriteria) {
        String inState = "state = " + text(state);
        return includeArchivedCriteria ? inState : inState + " AND " + CRITERION_NOT_ARCHIVED;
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

    enum ProjectScope {
        ALL, SINGLE, IN_SET
    }

    /** Single-kind SELECT of {@code kind, id, project_id} with optional {@code project}, {@code milestone}, and {@code afterId} filters. */
    static String branch(AttentionKind kind, boolean withProject, boolean withMilestone, boolean withAfterId) {
        return branch(kind, withProject ? ProjectScope.SINGLE : ProjectScope.ALL, withMilestone, withAfterId);
    }

    static String branch(AttentionKind kind, ProjectScope projectScope, boolean withMilestone, boolean withAfterId) {
        StringBuilder sql = new StringBuilder(String.format("SELECT '%s' AS kind, id, project_id FROM %s WHERE %s",
                kind.name(), table(kind.entity()), condition(kind, withMilestone)));
        appendProjectScope(sql, projectScope);
        if (withMilestone) {
            sql.append(milestoneFilter(kind));
        }
        if (withAfterId) {
            sql.append(" AND id > :afterId");
        }
        return sql.toString();
    }

    /** Single-kind SELECT of {@code id} only with optional milestone filter, for bounded count queries. */
    static String idsBranch(AttentionKind kind, boolean withProject, boolean withMilestone) {
        return idsBranch(kind, withProject ? ProjectScope.SINGLE : ProjectScope.ALL, withMilestone);
    }

    static String idsBranch(AttentionKind kind, ProjectScope projectScope, boolean withMilestone) {
        StringBuilder sql = new StringBuilder(String.format("SELECT id FROM %s WHERE %s",
                table(kind.entity()), condition(kind, withMilestone)));
        appendProjectScope(sql, projectScope);
        if (withMilestone) {
            sql.append(milestoneFilter(kind));
        }
        return sql.toString();
    }

    /** Bounded single-kind row count SQL limited to {@code :row_count} rows with optional milestone filter. */
    static String countLimited(SqlBuilder sqlBuilder, AttentionKind kind, boolean withProject,
            boolean withMilestone) {
        return countLimited(sqlBuilder, kind, withProject ? ProjectScope.SINGLE : ProjectScope.ALL, withMilestone);
    }

    static String countLimited(SqlBuilder sqlBuilder, AttentionKind kind, ProjectScope projectScope,
            boolean withMilestone) {
        String inner = sqlBuilder.applyLimit(idsBranch(kind, projectScope, withMilestone) + " ORDER BY id",
                ":row_count");
        return "SELECT COUNT(*) FROM (" + inner + ") c";
    }

    private static void appendProjectScope(StringBuilder sql, ProjectScope projectScope) {
        if (projectScope == ProjectScope.SINGLE) {
            sql.append(" AND project_id = :project");
        } else if (projectScope == ProjectScope.IN_SET) {
            sql.append(" AND project_id IN (:allowedProjects)");
        }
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
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                throw new IllegalArgumentException("Unsupported attention entity: " + kind.entity());
        };
    }
}
