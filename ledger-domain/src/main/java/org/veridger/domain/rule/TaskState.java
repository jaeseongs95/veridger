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

/** State of a task, with its transition policy. */
public enum TaskState implements LifecycleState {
    UNKNOWN, PLANNED, ACTIVE, BLOCKED, COMPLETED, VERIFIED, CANCELLED;

    /** The states in which the record counts as finished: it takes no further work. */
    public static final Set<TaskState> CLOSED = Collections.unmodifiableSet(EnumSet.of(VERIFIED, CANCELLED));

    /**
     * Whether the two names alone allow a move to {@code to}; evidence, deliverables and the independence of the
     * reviewer are checked by the transition itself.
     */
    public boolean allows(TaskState to) {
        return this != to && to != UNKNOWN && (to != VERIFIED || this == COMPLETED);
    }

    @Override
    public boolean verification() {
        return this == VERIFIED;
    }

    public void requireTransitionTo(TaskState to, Evidence evidence, SessionKey actor, TaskReports reports) {
        requireTransition(to, evidence, actor, false, reports);
    }

    public void requireTransitionTo(TaskState to, Evidence evidence, SessionKey actor, List<SessionKey> registrants,
            TaskReports reports) {
        requireTransition(to, evidence, actor, registrants.contains(actor), reports);
    }

    private void requireTransition(TaskState to, Evidence evidence, SessionKey actor, boolean actorRegisteredTask,
            TaskReports reports) {
        if (this == to || to == UNKNOWN) {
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
            if (actorRegisteredTask || reports.reportedBy(actor)) {
                throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
            }
        }
    }

    private static TransitionException evidenceRequired(TaskState to) {
        return new TransitionException(TransitionCode.EVIDENCE_REQUIRED, List.of(to.name()));
    }
}
