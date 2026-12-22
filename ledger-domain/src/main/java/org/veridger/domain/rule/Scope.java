// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.List;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Token;

/** What a session grant allows on a project. */
public enum Scope implements Token {
    /** Reading a project and its issues, specs, tasks, criteria, ADRs, verifications, tests, work rules, and attachments. */
    READ("read"),
    ISSUE_CREATE("issue_create"),
    ISSUE_UPDATE("issue_update"),
    SPEC_CREATE("spec_create"),
    SPEC_UPDATE("spec_update"),
    TASK_CREATE("task_create"),
    TASK_UPDATE("task_update"),
    CRITERION_CREATE("criterion_create"),
    CRITERION_UPDATE("criterion_update"),
    DELIVERABLE_ADD("deliverable_create"),
    DELIVERABLE_EDIT("deliverable_update"),
    MILESTONE_CREATE("milestone_create"),
    MILESTONE_UPDATE("milestone_update"),
    ADR_CREATE("adr_create"),
    ADR_UPDATE("adr_update"),
    /** Recording a verification; the stored name fits the 16 characters of {@code session_grant.grant_scope}. */
    VERIFICATION_REC("verification_record"),
    VERIFY("verify"),
    /** Syncing the plan of test cases of a milestone from a manifest. */
    TEST_SYNC("test_sync"),
    /** Uploading the results of a run of test cases. */
    TEST_UPLOAD("test_upload"),
    /** Setting the selectors that pick the test cases of an issue or a task. */
    TEST_SCOPE("test_scope"),
    /** Deciding a held revision of a plan of test cases and the waivers of single cases. */
    TEST_REVIEW("test_review"),
    /** Proposing additions, changes or retirements of work rules. */
    RULE_PROPOSE("rule_propose"),
    /** Delegated review and publication of a project's own PROJECT work rule set. */
    RULE_PUBLISH("rule_publish");

    private static final List<Scope> ASSIGNABLE = List.of(values());

    private final String token;

    Scope(String token) {
        this.token = token;
    }

    /** Every scope, in the order the choices show them: each is granted by itself. */
    public static List<Scope> assignable() {
        return ASSIGNABLE;
    }

    /** True for scopes that authorize writes/reviews rather than read-only inspection. */
    public boolean isWriteScope() {
        return this != READ;
    }

    @Override
    public String token() {
        return token;
    }

    /**
     * The scope a state change needs: VERIFY when entering or leaving a verification state, otherwise the write scope
     * of the entity.
     */
    public static Scope forTransition(HistoryEntity entity, LifecycleState from, LifecycleState to) {
        if (from.verification() || to.verification()) {
            return VERIFY;
        }
        return switch (entity) {
            case ISSUE, SPEC, TASK, CRITERION, ADR -> entity.updateScope();
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                throw ValidationException.invalid("entity", ValidationReason.HAS_NO_STATE, entity.token());
        };
    }
}
