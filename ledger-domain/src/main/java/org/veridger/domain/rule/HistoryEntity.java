// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/** The kind of row a history entry is about. */
@RequiredArgsConstructor
public enum HistoryEntity implements Token {
    ISSUE("issue"),
    SPEC("spec"),
    TASK("task"),
    /** A release criterion of a milestone, which releases before 18.2.0 had: only their history names it. */
    CRITERION("criterion"),
    DELIVERABLE("deliverable"),
    ISSUE_TASK("issue_task"),
    ISSUE_SPEC("issue_spec"),
    SPEC_TASK("spec_task"),
    ISSUE_RELATION("issue_relation"),
    /** A link of a release criterion ({@link #CRITERION}). */
    CRITERION_LINK("criterion_link"),
    ISSUE_CASE("issue_case"),
    /** A milestone: its creation, a change of its name or description, and a move in the order of its project. */
    MILESTONE("milestone"),
    ADR("adr"),
    ADR_LINK("adr_link"),
    VERIFICATION("verification"),
    /**
     * A test case of a project (the row's id is the case id): its first sight, its retirement, a rename, a link to a milestone
     * or its removal (the milestone is the owner). Rows from before 18.0.1 also tell of waivers of the case (the waiver is the owner).
     */
    TEST_CASE("test_case"),
    /**
     * The plan of test cases of a milestone: a sync that changed it (the milestone is the row's id and owner), or the catalog
     * of a project changed by a sync without a milestone (the project is the row's id). Before test cases were linked to
     * milestones, a revision of the plan: its publication, its hold, and the decision of a reviewer.
     */
    TEST_PLAN("test_plan"),
    /** A run of test cases: its opening, its publication, and its abandonment. */
    TEST_RUN("test_run"),
    /** The selectors that pick the test cases of an issue or a task from the plan of its milestone. */
    TEST_SCOPE("test_scope"),
    /** A tag of the test cases of a project: its creation, a change of its name, and its retirement and return. */
    TEST_TAG("test_tag"),
    /** A published work rule of a project set. */
    RULE("rule"),
    /** A proposal to add, change or retire a work rule. */
    RULE_PROPOSAL("rule_proposal"),
    /** An author's acknowledgement of a project's published work rules revision. */
    RULE_ACK("rule_ack"),
    /** A link recording an issue as a violation of a work rule. */
    ISSUE_RULE_LINK("issue_rule_link"),
    /** A purpose of a project: what the product must let its users do, which end-to-end test cases check. */
    PURPOSE("purpose");

    @Getter
    private final String token;

    public Scope createScope() {
        return switch (this) {
            case ISSUE -> Scope.ISSUE_CREATE;
            case SPEC, PURPOSE -> Scope.SPEC_CREATE;
            case TASK -> Scope.TASK_CREATE;
            case DELIVERABLE -> Scope.DELIVERABLE_ADD;
            case MILESTONE -> Scope.MILESTONE_CREATE;
            case ADR -> Scope.ADR_CREATE;
            case VERIFICATION -> Scope.VERIFICATION_REC;
            case TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK,
                    ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, ADR_LINK, ISSUE_RULE_LINK -> updateScope();
            case RULE -> Scope.RULE_PUBLISH;
            case RULE_PROPOSAL, RULE_ACK -> Scope.RULE_PROPOSE;
        };
    }

    /** Updates to relationships and observations belong to their owning record. */
    public Scope updateScope() {
        return switch (this) {
            case ISSUE, ISSUE_TASK, ISSUE_RELATION, ISSUE_CASE, ISSUE_RULE_LINK -> Scope.ISSUE_UPDATE;
            case SPEC, ISSUE_SPEC, SPEC_TASK -> Scope.SPEC_UPDATE;
            case PURPOSE -> Scope.SPEC_CREATE;
            case TASK -> Scope.TASK_UPDATE;
            case DELIVERABLE -> Scope.DELIVERABLE_EDIT;
            case MILESTONE, CRITERION, CRITERION_LINK -> Scope.MILESTONE_UPDATE;
            case ADR, ADR_LINK -> Scope.ADR_UPDATE;
            case VERIFICATION -> Scope.VERIFICATION_REC;
            case TEST_CASE, TEST_PLAN, TEST_TAG -> Scope.TEST_SYNC;
            case TEST_RUN -> Scope.TEST_UPLOAD;
            case TEST_SCOPE -> Scope.TEST_SCOPE;
            case RULE, RULE_PROPOSAL -> Scope.RULE_PUBLISH;
            case RULE_ACK -> Scope.RULE_PROPOSE;
        };
    }
}
