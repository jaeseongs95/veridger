// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Token;

/** What a session grant allows on a project. */
public enum Scope implements Token {
    ISSUE("issue"),
    SPEC("spec"),
    TASK("task"),
    DELIVERABLE("deliverable"),
    /** Reading a project and its issues, specs, tasks, criteria, ADRs, verifications, tests, work rules, and attachments. */
    READ("read"),
    ISSUE_CREATE("issue_create", ISSUE),
    ISSUE_UPDATE("issue_update", ISSUE),
    SPEC_CREATE("spec_create", SPEC),
    SPEC_UPDATE("spec_update", SPEC),
    TASK_CREATE("task_create", TASK),
    TASK_UPDATE("task_update", TASK),
    CRITERION_CREATE("criterion_create", TASK),
    CRITERION_UPDATE("criterion_update", TASK),
    DELIVERABLE_ADD("deliverable_create", DELIVERABLE),
    DELIVERABLE_EDIT("deliverable_update", DELIVERABLE),
    MILESTONE_CREATE("milestone_create", ISSUE),
    MILESTONE_UPDATE("milestone_update", ISSUE),
    ADR_CREATE("adr_create", SPEC),
    ADR_UPDATE("adr_update", SPEC),
    /** Recording a verification; the stored name fits the 16 characters of {@code session_grant.grant_scope}. */
    VERIFICATION_REC("verification_record", DELIVERABLE),
    VERIFY("verify"),
    /** Syncing the plan of test cases of a milestone from a manifest; granted only on its own (outside bundles). */
    TEST_SYNC("test_sync"),
    /** Uploading the results of a run of test cases; granted only on its own (outside bundles). */
    TEST_UPLOAD("test_upload"),
    /** Setting the selectors that pick the test cases of an issue or a task; granted only on its own (outside bundles). */
    TEST_SCOPE("test_scope"),
    /**
     * Deciding a held revision of a plan of test cases and the waivers of single cases; like {@link #VERIFY} it is
     * granted only on its own, to a reviewer.
     */
    TEST_REVIEW("test_review"),
    /** Proposing additions, changes or retirements of work rules; granted only on its own (outside bundles). */
    RULE_PROPOSE("rule_propose"),
    /** Delegated review and publication of a project's own PROJECT work rule set; granted only on its own. */
    RULE_PUBLISH("rule_publish");

    private final String token;

    private final @Nullable Scope bundledScope;

    Scope(String token) {
        this(token, null);
    }

    Scope(String token, @Nullable Scope bundledScope) {
        this.token = token;
        this.bundledScope = bundledScope;
    }

    /** Older grants cover the same actions they covered before the split. */
    public @Nullable Scope bundledScope() {
        return bundledScope;
    }

    public static List<Scope> assignable() {
        return Arrays.stream(values()).filter(scope -> scope.bundledScope != null || scope == READ || scope == VERIFY
                || scope == TEST_SYNC || scope == TEST_UPLOAD || scope == TEST_SCOPE || scope == TEST_REVIEW
                || scope == RULE_PROPOSE || scope == RULE_PUBLISH).toList();
    }

    /** True for scopes that authorize writes/reviews rather than read-only inspection. */
    public boolean isWriteScope() {
        return this != READ;
    }

    public List<Scope> effectiveScopes() {
        return switch (this) {
            case ISSUE, SPEC, TASK, DELIVERABLE ->
                assignable().stream().filter(scope -> scope.bundledScope == this).toList();
            default -> List.of(this);
        };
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
