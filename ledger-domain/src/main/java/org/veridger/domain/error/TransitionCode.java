// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Error tokens of category TRANSITION. */
@RequiredArgsConstructor
public enum TransitionCode implements ErrorCode {
    TRANSITION_INVALID("error.TRANSITION_INVALID"),
    DELIVERABLE_REQUIRED("error.DELIVERABLE_REQUIRED"),
    DELIVERABLE_ALREADY_RECORDED("error.DELIVERABLE_ALREADY_RECORDED"),
    EVIDENCE_REQUIRED("error.EVIDENCE_REQUIRED"),
    MERGE_TARGET_INVALID("error.MERGE_TARGET_INVALID"),
    MERGED_ISSUE("error.MERGED_ISSUE"),
    /** {@code record_deliverable}, {@code save}, or {@code record_case} on a VERIFIED item: a reviewer must reopen it first. Argument: the item id. */
    VERIFIED_ENTITY("error.VERIFIED_ENTITY"),
    SAME_SESSION("error.SAME_SESSION"),
    PROJECT_MOVE_FORBIDDEN("error.PROJECT_MOVE_FORBIDDEN"),
    MILESTONE_NOT_ACTIVE("error.MILESTONE_NOT_ACTIVE"),
    MILESTONE_NOT_READY("error.MILESTONE_NOT_READY"),
    NOTHING_CHANGES("error.NOTHING_CHANGES"),
    /** The title or text of a decided architecture decision record is changed. Arguments: the record id, its status. */
    ADR_DECIDED("error.ADR_DECIDED"),
    /**
     * A record that is not accepted is named to be superseded, or a record that is itself superseded is named to supersede.
     * Arguments: the record id, its status.
     */
    ADR_NOT_ACCEPTED("error.ADR_NOT_ACCEPTED"),
    /**
     * The completion of an issue (RESOLVED) or a task (COMPLETED) in a project that requires verification records has no
     * passing latest verification and no waiver reason. Arguments: the entity, the id, the gap ({@code NONE},
     * {@code LATEST_FAILED}, {@code STALE_AFTER_RETURN}), and the latest verification id or {@code -}.
     */
    VERIFICATION_REQUIRED("error.VERIFICATION_REQUIRED"),
    /**
     * The completion of an issue (RESOLVED) or a task (COMPLETED) that has a test scope, in a project with test cases and the
     * test gate on, fails when no waiver reason is given. The scope is either empty or holds cases that are not met. Arguments: the entity, the
     * id, the counts of the unmet cases ({@code not_run=N, fail=N, error=N, skip=N, unstable=N}, or {@code members=0} for an
     * empty scope), and the milestone whose results were counted.
     */
    TESTS_INCOMPLETE("error.TESTS_INCOMPLETE"),
    /**
     * The completion of an issue (RESOLVED) or a task (COMPLETED) that a reviewer returned while asking for test cases back, and one
     * of these cases is not in its test scope again or is not met there. Arguments: the entity, the id, the cases.
     */
    CASES_NOT_RETURNED("error.CASES_NOT_RETURNED"),
    /**
     * A specification or a task is completed while a reviewer who returned it asked for items of its text back, and one of them is
     * not in the text again or has no test case linked to it. Arguments: the entity, the id, the texts of the items.
     */
    ITEMS_NOT_RETURNED("error.ITEMS_NOT_RETURNED"),
    /**
     * The coverage gate of the project is on and the record is not checked by its test cases in one of its milestones. Arguments:
     * the entity, the id, the milestone, the standing, the items without a case, the items taken out of the text.
     */
    COVERAGE_INCOMPLETE("error.COVERAGE_INCOMPLETE"),
    /** A test case tool or operation is used in a project whose attribute {@code test_cases} is off. Argument: the project. */
    TESTS_DISABLED("error.TESTS_DISABLED"),
    /**
     * An author MCP write targeted a project with {@code rules_enforce} set to {@code ACK} or {@code CHECK} and at least
     * one active rule before the author acknowledged the current revision. Arguments: project id, current revision,
     * rules SHA-256, minimum hook version.
     */
    RULES_NOT_ACKNOWLEDGED("error.RULES_NOT_ACKNOWLEDGED"),
    /**
     * A completion ({@code RESOLVED} or {@code COMPLETED}) in a {@code CHECK} project did not check every required
     * {@code MUST}/{@code BEFORE_COMPLETE} rule at its current version in the standing passing verification record,
     * and the owner gave no reason for it at the admin console. Arguments: entity, id, missing rule count, rules revision.
     */
    RULES_UNCHECKED("error.RULES_UNCHECKED"),
    /** Publishing a work rule set produced the exact same canonical ruleset hash as the latest revision. */
    NO_CHANGE("error.NO_CHANGE");

    @Getter
    private final String messageKey;

    @Override
    public ErrorCategory category() {
        return ErrorCategory.TRANSITION;
    }
}
