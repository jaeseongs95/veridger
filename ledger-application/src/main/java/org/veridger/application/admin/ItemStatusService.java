// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the admin web calls to change the state of an issue, specification, task or criterion: the console
 * exception of the ledger write workflow, which the admin does not reach directly.
 */
@Service
@Transactional
public class ItemStatusService {

    /**
     * A record at the console: its row version, its state, the states it can move to and the state it reopens to; and, for an
     * issue or task whose completion is held by the verification gate or the test gate, the state of that completion
     * ({@code completion}), why verification is missing ({@code verificationGap}, a {@code VerificationGap} name), and
     * whether the test gate holds completion ({@code testsBlocked}, with unmet/member counts and head plan revision).
     */
    public record Choices(String entity, String id, String state, long version, List<String> targets,
            String reopen, String completion, String verificationGap, boolean testsBlocked, int testsUnmet,
            int testsMembers, String testsPlanRevId) {

        public Choices(String entity, String id, String state, long version, List<String> targets, String reopen) {
            this(entity, id, state, version, targets, reopen, null, null, false, 0, 0, null);
        }

        public Choices(String entity, String id, String state, long version, List<String> targets, String reopen,
                String completion, String verificationGap) {
            this(entity, id, state, version, targets, reopen, completion, verificationGap, false, 0, 0, null);
        }

        /** These choices with the verification state of the record: a gap is kept only when the completion is offered. */
        public Choices withVerification(String completionState, String gap) {
            boolean offered = completionState != null && targets.contains(completionState);
            return new Choices(entity, id, state, version, targets, reopen, offered ? completionState : null,
                    offered ? gap : null, testsBlocked, testsUnmet, testsMembers, testsPlanRevId);
        }

        /** These choices with the test gate state of the record: kept only when the completion is offered and blocked. */
        public Choices withTests(String completionState, boolean blocked, int unmet, int members, String planRevId) {
            boolean offered = completionState != null && targets.contains(completionState);
            if (!offered || !blocked) {
                return this;
            }
            return new Choices(entity, id, state, version, targets, reopen, completionState, verificationGap, true,
                    unmet, members, planRevId);
        }
    }

    private final ConsoleTransitionService transitions;

    public ItemStatusService(ConsoleTransitionService transitions) {
        this.transitions = transitions;
    }

    @Transactional(readOnly = true)
    public Choices choices(String entity, String id) {
        var found = transitions.choices(entity, id);
        return new Choices(found.entity(), found.id(), found.state(), found.version(), found.targets(),
                found.reopen());
    }

    /** As {@link #choices(String, String)}, reusing already-loaded entity state, version, and deliverable flag. */
    @Transactional(readOnly = true)
    public Choices choices(String entity, String id, String state, long version, boolean delivered) {
        var found = transitions.choicesForLoaded(entity, id, state, version, delivered);
        return new Choices(found.entity(), found.id(), found.state(), found.version(), found.targets(),
                found.reopen());
    }

    /**
     * Moves the record as the signed-in owner, for the reason given.
     *
     * @param version the version the form was rendered with
     */
    public void change(OwnerIdentity owner, String operationKey, String entity, String id, Long version, String to,
            String reason, String verificationWaivedReason) {
        change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason, null);
    }

    /**
     * Moves the record as the signed-in owner, with optional verification and test gate waiver reasons.
     *
     * @param version the version the form was rendered with
     */
    public void change(OwnerIdentity owner, String operationKey, String entity, String id, Long version, String to,
            String reason, String verificationWaivedReason, String testsWaivedReason) {
        transitions.change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason,
                testsWaivedReason);
    }
}
