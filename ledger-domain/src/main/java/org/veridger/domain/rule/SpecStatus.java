// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.SessionKey;

/**
 * Lifecycle status of a specification ({@code spec}): covers drafting, planning, active work, completion reporting,
 * independent verification, and cancellation in any domain (engineering, media, documentation, operations).
 */
public enum SpecStatus implements LifecycleState {
    DRAFT, PLANNED, ACTIVE, BLOCKED, COMPLETED, VERIFIED, CANCELLED;

    /** The states in which the record counts as finished: it takes no further work. */
    public static final Set<SpecStatus> CLOSED = Collections.unmodifiableSet(EnumSet.of(VERIFIED, CANCELLED));

    /**
     * Whether the two names alone allow a move to {@code to}; evidence, deliverables and the independence of the
     * reviewer are checked by the transition itself.
     */
    public boolean allows(SpecStatus to) {
        return this != to && (to != VERIFIED || this == COMPLETED);
    }

    @Override
    public boolean verification() {
        return this == VERIFIED;
    }

    /**
     * Checks a move from this status to {@code to}: moving to {@link #COMPLETED} requires completion evidence,
     * leaving {@link #VERIFIED} requires evidence, and moving to {@link #VERIFIED} requires prior {@link #COMPLETED}
     * status, evidence, and an independent session different from any creator, owner, deliverable recorder, or
     * completion reporter.
     */
    public void requireTransitionTo(SpecStatus to, Evidence evidence, SessionKey actor, List<SessionKey> contributors,
            SpecReports reports) {
        if (this == to) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(name(), to.name()));
        }
        if (to == COMPLETED && !evidence.provided()) {
            throw evidenceRequired(to);
        }
        if (this == VERIFIED && !evidence.provided()) {
            throw evidenceRequired(to);
        }
        if (to == VERIFIED) {
            if (!allows(to)) {
                throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(name(), to.name()));
            }
            if (!evidence.provided()) {
                throw evidenceRequired(to);
            }
            if (contributors.contains(actor) || reports.completedBy(actor)) {
                throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
            }
        }
    }

    private static TransitionException evidenceRequired(SpecStatus to) {
        return new TransitionException(TransitionCode.EVIDENCE_REQUIRED, List.of(to.name()));
    }
}
