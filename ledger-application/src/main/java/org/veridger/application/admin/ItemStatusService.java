// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.ConsoleTransitionService.Hold;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the admin web calls to change the state of an issue, specification or task: the console
 * exception of the ledger write workflow, which the admin does not reach directly.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ItemStatusService {

    /**
     * A record at the console: its row version, its state, the states it can move to and the state it reopens to; and, for an
     * issue or task whose completion is held by the verification gate or the test gate, the state of that completion
     * ({@code completion}), why verification is missing ({@code verificationGap}, a {@code VerificationGap} name), and
     * whether the test gate holds completion ({@code testsBlocked}, with the counts of unmet and of all its test cases and their milestone).
     */
    public record Choices(String entity, String id, String state, long version, List<String> targets,
            @Nullable String reopen, @Nullable String completion, @Nullable String verificationGap,
            boolean testsBlocked, int testsUnmet, int testsMembers, @Nullable String testsMilestoneId) {

        public static Choices of(String entity, String id, String state, long version, List<String> targets,
                @Nullable String reopen) {
            return new Choices(entity, id, state, version, targets, reopen, null, null, false, 0, 0, null);
        }

        public static Choices of(String entity, String id, String state, long version, List<String> targets,
                @Nullable String reopen, @Nullable String completion, @Nullable String verificationGap) {
            return new Choices(entity, id, state, version, targets, reopen, completion, verificationGap, false, 0, 0, null);
        }

        /** These choices with the verification state of the record: a gap is kept only when the completion is offered. */
        public Choices withVerification(@Nullable String completionState, @Nullable String gap) {
            boolean offered = completionState != null && targets.contains(completionState);
            return new Choices(entity, id, state, version, targets, reopen, offered ? completionState : null,
                    offered ? gap : null, testsBlocked, testsUnmet, testsMembers, testsMilestoneId);
        }

        /** These choices with the test gate state of the record: kept only when the completion is offered and blocked. */
        public Choices withTests(@Nullable String completionState, boolean blocked, int unmet, int members,
                @Nullable String milestoneId) {
            boolean offered = completionState != null && targets.contains(completionState);
            if (!offered || !blocked) {
                return this;
            }
            return new Choices(entity, id, state, version, targets, reopen, completionState, verificationGap, true,
                    unmet, members, milestoneId);
        }
    }

    private final ConsoleTransitionService transitions;

    @Transactional(readOnly = true)
    public Choices choices(String entity, String id) {
        var found = transitions.choices(entity, id);
        return Choices.of(found.entity(), found.id(), found.state(), found.version(), found.targets(),
                found.reopen());
    }

    /** As {@link #choices(String, String)}, reusing already-loaded entity state, version, and deliverable flag. */
    @Transactional(readOnly = true)
    public Choices choices(String entity, String id, String state, long version, boolean delivered) {
        var found = transitions.choicesForLoaded(entity, id, state, version, delivered);
        return Choices.of(found.entity(), found.id(), found.state(), found.version(), found.targets(),
                found.reopen());
    }

    /** As {@link ConsoleTransitionService#rulesCheckStatus}. */
    @Transactional(readOnly = true)
    public RuleCheckStatus rulesCheckStatus(String entity, String id, String project, @Nullable String passedVerification) {
        return transitions.rulesCheckStatus(entity, id, project, passedVerification);
    }

    /**
     * What holds the completion of the record besides the test gate and takes the same waiver reason
     * ({@link ConsoleTransitionService#completionHolds}).
     */
    @Transactional(readOnly = true)
    public List<Hold> completionHolds(String entity, String id, String project, String state) {
        return transitions.completionHolds(entity, id, project, state);
    }

    /**
     * Moves the record as the signed-in owner, for the reason given.
     *
     * @param version the version the form was rendered with
     */
    public void change(OwnerIdentity owner, String operationKey, String entity, String id, @Nullable Long version,
            @Nullable String to, @Nullable String reason, @Nullable String verificationWaivedReason) {
        change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason, null);
    }

    /**
     * Moves the record as the signed-in owner, with the waiver reasons of the completion gates.
     *
     * @param version the version the form was rendered with
     */
    public void change(OwnerIdentity owner, String operationKey, String entity, String id, @Nullable Long version,
            @Nullable String to, @Nullable String reason, @Nullable String verificationWaivedReason,
            @Nullable String testsWaivedReason) {
        transitions.change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason,
                testsWaivedReason, null);
    }

    /**
     * Moves the record as the signed-in owner, with the waiver reasons of the completion gates, and returns the required
     * work rules that the completion went past; {@code RULE_GATE_OVERRIDE} audits them.
     */
    public List<MissingRule> changeWithRuleWarning(OwnerIdentity owner, String operationKey, String entity, String id,
            @Nullable Long version, @Nullable String to, @Nullable String reason,
            @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
            @Nullable String rulesWaivedReason) {
        return transitions.change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason,
                testsWaivedReason, rulesWaivedReason).waivedRules();
    }
}
