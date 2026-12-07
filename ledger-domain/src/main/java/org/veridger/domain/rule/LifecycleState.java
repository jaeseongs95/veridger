// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Optional;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;

/** A state of an issue, spec, task, or milestone criterion. Verification states can only be entered or left by a reviewer. */
public sealed interface LifecycleState extends Token
        permits IssueStatus, SpecStatus, TaskState, CriterionState {

    String name();

    /** True for VERIFIED, MET and NOT_MET: moving into or out of such a state is an independent verification. */
    boolean verification();

    /** An independent reviewer may return a reported outcome to the working state. */
    static boolean isReviewReturn(String from, String to) {
        return ("RESOLVED".equals(from) && "OPEN".equals(to))
                || ("COMPLETED".equals(from) && "ACTIVE".equals(to));
    }

    /**
     * An independent reviewer may undo a return of reported work while nobody has changed the record since: the move
     * from the working state back to the reported state ({@code OPEN} to {@code RESOLVED}, {@code ACTIVE} to
     * {@code COMPLETED}) or straight to {@code VERIFIED}. Whether the return stands is a fact of the history, not of
     * the two names, so this only says which moves are candidates.
     */
    static boolean isReviewReversal(String from, String to) {
        return ("OPEN".equals(from) && ("RESOLVED".equals(to) || "VERIFIED".equals(to)))
                || ("ACTIVE".equals(from) && ("COMPLETED".equals(to) || "VERIFIED".equals(to)));
    }

    /** The reported state a return from {@code returned} left: {@code OPEN} came from {@code RESOLVED}, {@code ACTIVE} from {@code COMPLETED}. */
    static String reportedStateOf(String returned) {
        return "OPEN".equals(returned) ? "RESOLVED" : "COMPLETED";
    }

    @Override
    default String token() {
        return name();
    }

    static Optional<LifecycleState> of(HistoryEntity entity, String stored) {
        return switch (entity) {
            case ISSUE -> Tokens.find(stored, IssueStatus.values()).map(state -> state);
            case SPEC -> Tokens.find(stored, SpecStatus.values()).map(state -> state);
            case TASK -> Tokens.find(stored, TaskState.values()).map(state -> state);
            case CRITERION -> Tokens.find(stored, CriterionState.values()).map(state -> state);
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK, VERIFICATION ->
                Optional.empty();
        };
    }

    static boolean isVerification(HistoryEntity entity, String stored) {
        return of(entity, stored).map(LifecycleState::verification).orElse(false);
    }
}
