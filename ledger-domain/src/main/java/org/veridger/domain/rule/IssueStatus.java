// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SessionKey;

/** Status of an issue, with the transition policy as a pure function of the facts handed in. */
public enum IssueStatus implements LifecycleState {
    OPEN, ACTIVE, RESOLVED, VERIFIED, NOT_AN_ISSUE, DISPUTED, MERGED;

    /** The states in which the record counts as finished: it takes no further work. */
    public static final Set<IssueStatus> CLOSED = Collections.unmodifiableSet(EnumSet.of(VERIFIED, NOT_AN_ISSUE, MERGED));

    /**
     * Whether the two names alone allow a move to {@code to}; evidence, deliverables and the independence of the
     * reviewer are checked by the transition itself.
     */
    public boolean allows(IssueStatus to) {
        return this != to && switch (to) {
            case ACTIVE -> this == OPEN;
            case VERIFIED -> this == RESOLVED;
            case OPEN, RESOLVED, NOT_AN_ISSUE, DISPUTED, MERGED -> true;
        };
    }

    @Override
    public boolean verification() {
        return this == VERIFIED;
    }

    /**
     * Checks a move from this status to {@code to}: same state is refused, ACTIVE (the work has started) is reached from
     * OPEN only, so a return of reported work goes to OPEN, RESOLVED requires at least one recorded
     * deliverable, and leaving VERIFIED requires evidence. Entering VERIFIED requires the issue to be RESOLVED, with
     * evidence, deliverables, and an independent reviewer session.
     *
     * @param self   the issue being moved
     * @param target the merge target, or {@code null}
     */
    public void requireTransitionTo(IssueStatus to, Evidence evidence, DeliverableHistory deliverables, SessionKey actor,
            IssueId self, @Nullable MergeTarget target) {
        if (this == to) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(name(), to.name()));
        }
        if (to == RESOLVED && !deliverables.hasDeliverable()) {
            throw new TransitionException(TransitionCode.DELIVERABLE_REQUIRED, List.of(to.name()));
        }
        if (this == VERIFIED && !evidence.provided()) {
            throw evidenceRequired(to);
        }
        switch (to) {
            case ACTIVE -> {
                if (!allows(to)) {
                    throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(name(), to.name()));
                }
            }
            case VERIFIED -> {
                if (!allows(to)) {
                    throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(name(), to.name()));
                }
                if (!evidence.provided()) {
                    throw evidenceRequired(to);
                }
                if (!deliverables.hasDeliverable()) {
                    throw new TransitionException(TransitionCode.DELIVERABLE_REQUIRED, List.of(to.name()));
                }
                if (deliverables.involves(actor)) {
                    throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
                }
            }
            case NOT_AN_ISSUE, DISPUTED -> {
                if (!evidence.provided()) {
                    throw evidenceRequired(to);
                }
            }
            case MERGED -> {
                if (target == null || Objects.equals(target.id(), self)
                        || target.status() == MERGED || target.status() == VERIFIED) {
                    throw new TransitionException(TransitionCode.MERGE_TARGET_INVALID, List.of());
                }
            }
            case OPEN, RESOLVED -> {
                // OPEN is allowed from any state (with evidence when leaving VERIFIED); RESOLVED checked deliverable above
            }
        }
    }

    private static TransitionException evidenceRequired(IssueStatus to) {
        return new TransitionException(TransitionCode.EVIDENCE_REQUIRED, List.of(to.name()));
    }
}
