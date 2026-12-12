// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** The kind of row a history entry is about. */
public enum HistoryEntity implements Token {
    ISSUE("issue"),
    SPEC("spec"),
    TASK("task"),
    CRITERION("criterion"),
    DELIVERABLE("deliverable"),
    ISSUE_TASK("issue_task"),
    ISSUE_SPEC("issue_spec"),
    SPEC_TASK("spec_task"),
    ISSUE_RELATION("issue_relation"),
    CRITERION_LINK("criterion_link"),
    ISSUE_CASE("issue_case"),
    /** A milestone: its creation, a change of its name or description, and a move in the order of its project. */
    MILESTONE("milestone"),
    ADR("adr"),
    ADR_LINK("adr_link"),
    VERIFICATION("verification"),
    /** A test case of a project: its first sight, its retirement, a rename, and the waivers asked and decided for it. */
    TEST_CASE("test_case"),
    /** A revision of the plan of test cases of a milestone: its publication, its hold, and the decision of a reviewer. */
    TEST_PLAN("test_plan"),
    /** A run of test cases: its opening, its publication, and its abandonment. */
    TEST_RUN("test_run"),
    /** The selectors that pick the test cases of an issue or a task from the plan of its milestone. */
    TEST_SCOPE("test_scope");

    private final String token;

    HistoryEntity(String token) {
        this.token = token;
    }

    @Override
    public String token() {
        return token;
    }

    public Scope createScope() {
        return switch (this) {
            case ISSUE -> Scope.ISSUE_CREATE;
            case SPEC -> Scope.SPEC_CREATE;
            case TASK -> Scope.TASK_CREATE;
            case CRITERION -> Scope.CRITERION_CREATE;
            case DELIVERABLE -> Scope.DELIVERABLE_ADD;
            case MILESTONE -> Scope.MILESTONE_CREATE;
            case ADR -> Scope.ADR_CREATE;
            case VERIFICATION -> Scope.VERIFICATION_REC;
            case TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE -> updateScope();
            case ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, ADR_LINK -> updateScope();
        };
    }

    /** Updates to relationships and observations belong to their owning record. */
    public Scope updateScope() {
        return switch (this) {
            case ISSUE, ISSUE_TASK, ISSUE_RELATION, ISSUE_CASE -> Scope.ISSUE_UPDATE;
            case SPEC, ISSUE_SPEC, SPEC_TASK -> Scope.SPEC_UPDATE;
            case TASK -> Scope.TASK_UPDATE;
            case CRITERION, CRITERION_LINK -> Scope.CRITERION_UPDATE;
            case DELIVERABLE -> Scope.DELIVERABLE_EDIT;
            case MILESTONE -> Scope.MILESTONE_UPDATE;
            case ADR, ADR_LINK -> Scope.ADR_UPDATE;
            case VERIFICATION -> Scope.VERIFICATION_REC;
            case TEST_CASE, TEST_PLAN -> Scope.TEST_SYNC;
            case TEST_RUN -> Scope.TEST_UPLOAD;
            case TEST_SCOPE -> Scope.TEST_SCOPE;
        };
    }
}
