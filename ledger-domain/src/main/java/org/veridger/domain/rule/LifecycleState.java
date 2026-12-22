// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;

/** A state of an issue, spec, task, or milestone criterion. Verification states can only be entered or left by a reviewer. */
public sealed interface LifecycleState extends Token
        permits IssueStatus, SpecStatus, TaskState, CriterionState {

    String name();

    /** True for VERIFIED, MET and NOT_MET: moving into or out of such a state is an independent verification. */
    boolean verification();

    /** An independent reviewer may return a reported outcome to the working state. */
    static boolean isReviewReturn(@Nullable String from, @Nullable String to) {
        return (Objects.equals(IssueStatus.RESOLVED.name(), from) && Objects.equals(IssueStatus.OPEN.name(), to))
                || (Objects.equals(TaskState.COMPLETED.name(), from) && Objects.equals(TaskState.ACTIVE.name(), to));
    }

    /**
     * An independent reviewer may undo a return of reported work while nobody has changed the record since: the move
     * from the working state back to the reported state ({@code OPEN} to {@code RESOLVED}, {@code ACTIVE} to
     * {@code COMPLETED}) or straight to {@code VERIFIED}. Whether the return stands is a fact of the history, not of
     * the two names, so this only says which moves are candidates.
     */
    static boolean isReviewReversal(@Nullable String from, @Nullable String to) {
        return (Objects.equals(IssueStatus.OPEN.name(), from)
                && (Objects.equals(IssueStatus.RESOLVED.name(), to) || Objects.equals(IssueStatus.VERIFIED.name(), to)))
                || (Objects.equals(TaskState.ACTIVE.name(), from)
                && (Objects.equals(TaskState.COMPLETED.name(), to) || Objects.equals(TaskState.VERIFIED.name(), to)));
    }

    /**
     * The reported state a return from {@code returned} left: {@code OPEN} came from {@code RESOLVED}, {@code ACTIVE}
     * from {@code COMPLETED}.
     *
     * @throws IllegalArgumentException when {@code returned} is not a review-returned working state
     */
    static String reportedStateOf(@Nullable String returned) {
        if (Objects.equals(IssueStatus.OPEN.name(), returned)) {
            return IssueStatus.RESOLVED.name();
        }
        if (Objects.equals(TaskState.ACTIVE.name(), returned)) {
            return TaskState.COMPLETED.name();
        }
        throw new IllegalArgumentException("not a review-returned working state: " + returned);
    }

    @Override
    default String token() {
        return name();
    }

    static Optional<LifecycleState> of(HistoryEntity entity, @Nullable String stored) {
        return switch (entity) {
            case ISSUE -> Tokens.find(stored, IssueStatus.values()).map(state -> state);
            case SPEC -> Tokens.find(stored, SpecStatus.values()).map(state -> state);
            case TASK -> Tokens.find(stored, TaskState.values()).map(state -> state);
            case CRITERION -> Tokens.find(stored, CriterionState.values()).map(state -> state);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                Optional.empty();
        };
    }

    static boolean isVerification(HistoryEntity entity, @Nullable String stored) {
        return of(entity, stored).map(LifecycleState::verification).orElse(false);
    }
}
