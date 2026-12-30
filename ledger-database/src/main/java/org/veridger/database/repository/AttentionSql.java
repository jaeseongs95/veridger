// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;

/**
 * What each kind of attention means in SQL, in one place: the condition on the row of the issue, spec, or task
 * that makes it an item of the kind. Every state and kind it compares is a parameter of {@link StateParameters}:
 * a statement that holds a fragment binds them with {@link StateParameters#binding}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class AttentionSql {

    private static final String HAS_DELIVERABLE = "EXISTS (SELECT 1 FROM deliverable x "
            + "WHERE x.target_entity = " + text(DeliverableTarget.ISSUE) + " AND x.target_id = issue.id)";

    /** An issue that nobody has reported as resolved: not started, or started. */
    private static final String UNRESOLVED_ISSUE = "status IN (" + text(IssueStatus.OPEN, IssueStatus.ACTIVE) + ")";

    private static final String ISSUE = text(HistoryEntity.ISSUE);
    private static final String TASK = text(HistoryEntity.TASK);
    private static final String FAILED = text(TestOutcome.FAIL, TestOutcome.ERROR);
    /** The states of a completion and of its verdict. */
    private static final String REPORTED = text(IssueStatus.RESOLVED, IssueStatus.VERIFIED, TaskState.COMPLETED,
            TaskState.VERIFIED);

    /** The parameters of {@code constants} (see {@link StateParameters}); the statement binds them. */
    private static String text(Enum<?>... constants) {
        return StateParameters.of(constants);
    }

    /**
     * The latest move of the issue or task (the newest of its history rows that set a state, a move between a completion and its
     * verdict left aside) is a completion whose test gate the completion waived with a reason.
     */
    private static String testsWaived(String entity, String table) {
        // a waiver is the row of a move, so it stands while no later move follows it; asked this way, only the history of a
        // waived record is read
        return "EXISTS (SELECT 1 FROM test_completion_waiver tw WHERE tw.target_entity = " + entity
                + " AND tw.target_id = " + table + ".id AND NOT EXISTS (SELECT 1 FROM history th "
                + "WHERE th.entity = " + entity + " AND th.entity_id = tw.target_id AND th.id > tw.history_id "
                + "AND th.to_state IS NOT NULL AND (th.from_state IS NULL OR th.from_state NOT IN (" + REPORTED
                + ") OR th.to_state NOT IN (" + REPORTED + "))))";
    }

    /**
     * Whether a flag attribute is on in effect for the project that the rows {@code tm} of the test scope name: the value of the
     * project, else the default of the definition, as {@code ProjectAttributes.flag} reads it. Each of the two is one row of a primary key.
     */
    private static String flagOn(String attribute) {
        return "EXISTS (SELECT 1 FROM project_attr_def pd LEFT JOIN project_attr pa ON pa.project_id = tm.project_id "
                + "AND pa.attr_name = pd.attr_name WHERE pd.attr_name = " + StateParameters.flag(attribute)
                + " AND COALESCE(pa.val_text, pd.default_val) = " + StateParameters.ON + ")";
    }

    /**
     * A case of the test scope of the issue or task, active and enabled in the milestone and not waived by a reviewer,
     * failed or errored in a result published after the case was linked to the milestone and after the latest completion
     * of the issue or task: a failure that came after the completion, which the gate could not have seen. The latest result
     * of the case is read from its state row (with CI runs when the project's gate counts them, else its latest non-CI
     * result), so the check costs one row a case whatever the number of runs. A project that has test cases off has no such
     * failure, as {@code ProjectAttributes.testCiGate} has no gate there: nobody could give it a result that meets the case.
     */
    private static String failedAfterCompletion(String entity, String table, String completedState) {
        String completedAt = "(SELECT MAX(tc.occurred_at) FROM history tc WHERE tc.entity = " + entity
                + " AND tc.entity_id = " + table + ".id AND tc.to_state = " + completedState + ")";
        String ciGateOn = flagOn(ProjectAttrDef.TEST_CI_GATE);
        return "EXISTS (SELECT 1 FROM test_scope_member tm "
                + "JOIN test_case_milestone tcm ON tcm.project_id = tm.project_id "
                + "AND tcm.milestone_id = tm.milestone_id AND tcm.case_id = tm.case_id AND tcm.disabled_flag = 0 "
                + "JOIN test_case tc ON tc.project_id = tm.project_id AND tc.id = tm.case_id AND tc.state = "
                + text(TestCaseState.ACTIVE) + " "
                + "JOIN test_case_state ts ON ts.project_id = tm.project_id AND ts.milestone_id = tm.milestone_id "
                + "AND ts.case_id = tm.case_id "
                + "WHERE tm.owner_entity = " + entity + " AND tm.owner_id = " + table + ".id "
                + "AND " + flagOn(ProjectAttrDef.TEST_CASES) + " AND ((" + ciGateOn + " AND ts.publish_seq > tcm.linked_seq "
                + "AND ts.outcome IN (" + FAILED + ") AND ts.result_at > " + completedAt + ") "
                + "OR (NOT " + ciGateOn + " AND ts.non_ci_publish_seq > tcm.linked_seq "
                + "AND ts.non_ci_outcome IN (" + FAILED + ") AND ts.non_ci_result_at > " + completedAt + ")))";
    }

    /** The condition on one row of the table the kind is about (an issue, spec, or task). */
    static String condition(AttentionKind kind) {
        return switch (kind) {
            case OPEN_WITH_DELIVERABLE -> UNRESOLVED_ISSUE + " AND " + HAS_DELIVERABLE;
            case RESOLVED_WITHOUT_DELIVERABLE -> "status IN (" + text(IssueStatus.RESOLVED, IssueStatus.VERIFIED)
                    + ") AND NOT " + HAS_DELIVERABLE;
            case OPEN_NO_OWNER -> UNRESOLVED_ISSUE + " AND owner_actor_id IS NULL";
            case RESOLVED_TESTS_WAIVED -> "status = " + text(IssueStatus.RESOLVED) + " AND " + testsWaived(ISSUE, "issue");
            case RESOLVED_THEN_FAILED -> "status IN (" + text(IssueStatus.RESOLVED, IssueStatus.VERIFIED) + ") AND "
                    + failedAfterCompletion(ISSUE, "issue", text(IssueStatus.RESOLVED));
            case SPEC_COMPLETED_NOT_VERIFIED -> "status = " + text(SpecStatus.COMPLETED);
            case TASK_UNKNOWN -> "state = " + text(TaskState.UNKNOWN);
            case DONE_NOT_VERIFIED -> "state = " + text(TaskState.COMPLETED);
            case DONE_TESTS_WAIVED -> "state = " + text(TaskState.COMPLETED) + " AND " + testsWaived(TASK, "task");
            case DONE_THEN_FAILED -> "state IN (" + text(TaskState.COMPLETED, TaskState.VERIFIED) + ") AND "
                    + failedAfterCompletion(TASK, "task", text(TaskState.COMPLETED));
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

    /**
     * The condition of a list narrowed to any of {@code kinds}, with the {@code AND} before it; nothing when there is none.
     */
    static String anyOf(List<AttentionKind> kinds, HistoryEntity entity) {
        if (kinds.isEmpty()) {
            return "";
        }
        if (kinds.size() == 1) {
            return " AND " + condition(kinds.getFirst(), entity);
        }
        return kinds.stream().map(kind -> "(" + condition(kind, entity) + ")")
                .collect(Collectors.joining(" OR ", " AND (", ")"));
    }

    /**
     * The count of the rows of {@code from} (a {@code FROM} clause with every other condition of the list) that are of any of
     * {@code kinds}. Kinds that each look into another table are counted as a union, so that each is found by its own index
     * instead of being asked of every row; those that only compare columns of the row stay one branch.
     */
    static String count(String from, List<AttentionKind> kinds, HistoryEntity entity) {
        List<String> own = new ArrayList<>();
        List<String> branches = new ArrayList<>();
        for (AttentionKind kind : kinds) {
            (comparesColumnsOnly(kind) ? own : branches).add("(" + condition(kind, entity) + ")");
        }
        if (!own.isEmpty()) {
            branches.add("(" + String.join(" OR ", own) + ")");
        }
        if (branches.size() < 2) {
            return "SELECT COUNT(*) " + from + anyOf(kinds, entity);
        }
        return branches.stream().map(branch -> "SELECT id " + from + " AND " + branch)
                .collect(Collectors.joining(" UNION ", "SELECT COUNT(*) FROM (", ") counted"));
    }

    private static boolean comparesColumnsOnly(AttentionKind kind) {
        return switch (kind) {
            case OPEN_NO_OWNER, SPEC_COMPLETED_NOT_VERIFIED, TASK_UNKNOWN, DONE_NOT_VERIFIED -> true;
            case OPEN_WITH_DELIVERABLE, RESOLVED_WITHOUT_DELIVERABLE, RESOLVED_TESTS_WAIVED, RESOLVED_THEN_FAILED,
                    DONE_TESTS_WAIVED, DONE_THEN_FAILED -> false;
        };
    }

    enum ProjectScope {
        ALL, SINGLE, IN_SET
    }

    /** Single-kind SELECT of {@code kind, id, project_id} with optional {@code project}, {@code milestone}, and {@code afterId} filters. */
    static String branch(AttentionKind kind, ProjectScope projectScope, boolean withMilestone, boolean withAfterId) {
        StringBuilder sql = new StringBuilder(String.format("SELECT '%s' AS kind, id, project_id FROM %s WHERE %s",
                kind.name(), kind.entity().token(), condition(kind)));
        appendProjectScope(sql, projectScope);
        if (withMilestone) {
            sql.append(milestoneFilter(kind));
        }
        if (withAfterId) {
            // a number grows longer after 9999: the longer id is the later one
            sql.append(" AND (LENGTH(id) > :afterLength OR (LENGTH(id) = :afterLength AND id > :afterId))");
        }
        return sql.toString();
    }

    /** Single-kind SELECT of {@code id} only with optional milestone filter, for bounded count queries. */
    static String idsBranch(AttentionKind kind, ProjectScope projectScope, boolean withMilestone) {
        StringBuilder sql = new StringBuilder(String.format("SELECT id FROM %s WHERE %s",
                kind.entity().token(), condition(kind)));
        appendProjectScope(sql, projectScope);
        if (withMilestone) {
            sql.append(milestoneFilter(kind));
        }
        return sql.toString();
    }

    /** Bounded single-kind row count SQL limited to {@code :row_count} rows with optional milestone filter. */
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

    private static String milestoneFilter(AttentionKind kind) {
        return switch (kind.entity()) {
            case ISSUE, SPEC, TASK -> " AND id IN (SELECT mi.item_id FROM milestone_item mi WHERE mi.project_id = :project"
                    + " AND mi.item_kind = " + StateParameters.token(kind.entity()) + " AND mi.milestone_id = :milestoneId)";
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK, PURPOSE ->
                throw new IllegalArgumentException("Unsupported attention entity: " + kind.entity());
        };
    }
}
