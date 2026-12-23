// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The state change of an issue, specification, task, or milestone criterion that the signed-in owner makes at the admin
 * console. It goes through the same transition operation, the same rules of the states and the same
 * transaction as the {@code ledger_review} of an agent; it differs in three things the owner decided. The owner holds
 * no grant and is no session of the work, so the independent-session rule does not apply to the owner at the console
 * and a verification is allowed (the exception of the console; an agent session keeps the rule). The owner needs no
 * attachment (the console has no upload). The evidence of the move is the sign-in of the owner, which the history keeps
 * as the evidence address {@link #EVIDENCE_PREFIX} followed by the owner identity, next to the reason and the reviewer
 * login. A move that the rules refuse is refused as it is for an agent.
 */
@Service
@Transactional
public class ConsoleTransitionService {

    /** What the evidence address of a console move starts with; the rest is the identity the owner signed in with. */
    public static final String EVIDENCE_PREFIX = "admin-console:";

    private static final HistoryEntity[] STATEFUL = {
        HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK, HistoryEntity.CRITERION
    };

    /**
     * The state of a record at the console: its row version (the {@code expected_version} of the form) and the states
     * the owner may move it to. {@code reopen} is the state of the work that a verified record goes back to when the
     * owner opens it again (what a reviewer withdrawing the verdict returns it to): {@code OPEN} for an issue,
     * {@code ACTIVE} for the others; it is null while the record holds no verdict.
     */
    public record Choices(String entity, String id, String state, long version, List<String> targets,
            @Nullable String reopen) {
    }

    private final TransitionOperation operation;
    private final Rows rows;
    private final DeliverableRepository deliverables;
    private final ReviewReversals reversals;
    private final WorkRuleCheckGate workRuleCheckGate;
    private final OwnerAuditWriter audit;

    ConsoleTransitionService(TransitionOperation operation, Rows rows, DeliverableRepository deliverables,
            ReviewReversals reversals, WorkRuleCheckGate workRuleCheckGate, OwnerAuditWriter audit) {
        this.operation = operation;
        this.rows = rows;
        this.deliverables = deliverables;
        this.reversals = reversals;
        this.workRuleCheckGate = workRuleCheckGate;
        this.audit = audit;
    }

    /** Returns the non-blocking work-rule CHECK warning status for an issue or task in the admin console. */
    @Transactional(readOnly = true)
    public RuleCheckStatus rulesCheckStatus(String entity, String id) {
        HistoryEntity kind = Tokens.parse("entity", entity, STATEFUL);
        if (kind == HistoryEntity.ISSUE) {
            ProjectId project = IssueId.parse(id).flatMap(rows::findIssue)
                    .orElseThrow(() -> notFound(kind, id)).projectId();
            return workRuleCheckGate.status(kind, id, project);
        }
        if (kind == HistoryEntity.TASK) {
            ProjectId project = TaskId.parse(id).flatMap(rows::findTask)
                    .orElseThrow(() -> notFound(kind, id)).projectId();
            return workRuleCheckGate.status(kind, id, project);
        }
        return new RuleCheckStatus(false, 0L, List.of());
    }

    /**
     * The states the record can be moved to from where it is: every state of the entity but the one it is in, except
     * that {@code VERIFIED} is offered only from the reported state ({@code RESOLVED}, {@code COMPLETED}) or from the
     * working state that a standing return of a reviewer left, {@code RESOLVED} only when a deliverable is
     * recorded, {@code MERGED} never (a merge needs the issue it goes into, which the console does not ask for) and a
     * task never goes back to {@code UNKNOWN}. A verified record can always be opened again, so that the worker may write
     * and report it again. The rest of the rules is checked when the move is made.
     */
    @Transactional(readOnly = true)
    public Choices choices(String entity, String id) {
        HistoryEntity kind = Tokens.parse("entity", entity, STATEFUL);
        return switch (kind) {
            case ISSUE -> {
                var row = IssueId.parse(id).flatMap(rows::findIssue).orElseThrow(() -> notFound(kind, id));
                boolean delivered = !deliverables
                        .findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, row.id().value()).isEmpty();
                yield issueChoices(row.id().value(), row.status(), row.version(), delivered);
            }
            case SPEC -> {
                var row = SpecId.parse(id).flatMap(rows::findSpec).orElseThrow(() -> notFound(kind, id));
                yield specChoices(row.id().value(), row.status(), row.version());
            }
            case TASK -> {
                var row = TaskId.parse(id).flatMap(rows::findTask).orElseThrow(() -> notFound(kind, id));
                yield taskChoices(row.id().value(), row.state(), row.version());
            }
            case CRITERION -> {
                var row = CriterionId.parse(id).flatMap(rows::findCriterion).orElseThrow(() -> notFound(kind, id));
                yield criterionChoices(row.id().value(), row.state(), row.version());
            }
            default -> throw new IllegalStateException("STATEFUL has no such entity");
        };
    }

    /**
     * As {@link #choices(String, String)}, reusing the already-loaded entity state, version, and deliverable flag so
     * detail screen rendering does not re-query the entity row or its deliverables.
     */
    @Transactional(readOnly = true)
    public Choices choicesForLoaded(String entity, String id, String state, long version, boolean delivered) {
        HistoryEntity kind = Tokens.parse("entity", entity, STATEFUL);
        return switch (kind) {
            case ISSUE -> issueChoices(id, Tokens.parseName("state", state, IssueStatus.values()), version, delivered);
            case SPEC -> specChoices(id, Tokens.parseName("state", state, SpecStatus.values()), version);
            case TASK -> taskChoices(id, Tokens.parseName("state", state, TaskState.values()), version);
            case CRITERION -> criterionChoices(id, Tokens.parseName("state", state, CriterionState.values()), version);
            default -> throw new IllegalStateException("STATEFUL has no such entity");
        };
    }

    private Choices issueChoices(String id, IssueStatus status, long version, boolean delivered) {
        return new Choices(HistoryEntity.ISSUE.token(), id, status.name(), version,
                targets(IssueStatus.values(), status, HistoryEntity.ISSUE, id, IssueStatus.RESOLVED,
                        IssueStatus.VERIFIED,
                        to -> to != IssueStatus.MERGED && (to != IssueStatus.RESOLVED || delivered)),
                status.verification() ? IssueStatus.OPEN.name() : null);
    }

    private Choices specChoices(String id, SpecStatus status, long version) {
        return new Choices(HistoryEntity.SPEC.token(), id, status.name(), version,
                targets(SpecStatus.values(), status, HistoryEntity.SPEC, id, SpecStatus.COMPLETED, SpecStatus.VERIFIED,
                        _ -> true),
                status.verification() ? SpecStatus.ACTIVE.name() : null);
    }

    private Choices taskChoices(String id, TaskState state, long version) {
        return new Choices(HistoryEntity.TASK.token(), id, state.name(), version,
                targets(TaskState.values(), state, HistoryEntity.TASK, id, TaskState.COMPLETED, TaskState.VERIFIED,
                        to -> to != TaskState.UNKNOWN),
                state.verification() ? TaskState.ACTIVE.name() : null);
    }

    private static Choices criterionChoices(String id, CriterionState state, long version) {
        return new Choices(HistoryEntity.CRITERION.token(), id, state.name(), version,
                Stream.of(CriterionState.values()).filter(to -> to != state).map(CriterionState::name).toList(),
                state.verification() ? CriterionState.ACTIVE.name() : null);
    }

    private <S extends Enum<S> & LifecycleState> List<String> targets(S[] states, S current, HistoryEntity kind,
            String id, S reported, S verified, Predicate<S> allowed) {
        boolean reversible = LifecycleState.isReviewReversal(current.name(), verified.name())
                && reversals.standingReturn(kind, id, current).isPresent();
        List<String> targets = new ArrayList<>();
        for (S to : states) {
            if (to != current && allowed.test(to) && (to != verified || current == reported || reversible)) {
                targets.add(to.name());
            }
        }
        return targets;
    }

    /**
     * Moves the record to {@code to}, as the owner who is named in the history, for {@code reason} (required).
     *
     * @param version the {@code version} the form was rendered with: a move of a record that changed since is refused
     */
    public TransitionResult change(OwnerIdentity owner, String operationKey, String entity, String id,
            @Nullable Long version, @Nullable String to, @Nullable String reason) {
        return change(owner, operationKey, entity, id, version, to, reason, null);
    }

    /**
     * As {@link #change(OwnerIdentity, String, String, String, Long, String, String)}, with the waiver reason of a completion that
     * has no passing verification record in a project that requires one ({@link VerificationGate}): the same rule as for an
     * agent, so the console refuses such a completion without it and records it with it.
     */
    public TransitionResult change(OwnerIdentity owner, String operationKey, String entity, String id,
            @Nullable Long version, @Nullable String to, @Nullable String reason,
            @Nullable String verificationWaivedReason) {
        return change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason, null);
    }

    /**
     * As {@link #change(OwnerIdentity, String, String, String, Long, String, String, String)}, with the waiver reason of a
     * completion whose test scope is not met in a project whose test gate is on ({@link TestGate}).
     */
    public TransitionResult change(OwnerIdentity owner, String operationKey, String entity, String id,
            @Nullable Long version, @Nullable String to, @Nullable String reason,
            @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason) {
        Objects.requireNonNull(owner);
        if (to == null || to.isBlank()) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (reason == null || reason.isBlank()) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
        RuleCheckStatus ruleWarning = checkWarningBeforeConsoleCompletion(entity, id, to);
        TransitionResult result = operation.runAsConsole(new TransitionCommand(operationKey, entity, id, version, to,
                reason, EVIDENCE_PREFIX + owner.value(), null, null, null, verificationWaivedReason, testsWaivedReason,
                null));
        if (ruleWarning != null && ruleWarning.hasMissing()) {
            String missing = ruleWarning.missing().stream()
                    .map(m -> m.ruleId() + "@v" + m.verNo())
                    .reduce((a, b) -> a + "," + b).orElse("");
            audit.record(owner, OwnerAction.RULE_GATE_OVERRIDE, id,
                    "entity=" + entity + ", to=" + to + ", rules_rev=" + ruleWarning.rulesRev() + ", missing="
                            + missing);
        }
        return result;
    }

    private @Nullable RuleCheckStatus checkWarningBeforeConsoleCompletion(String entity, String id, String to) {
        Optional<HistoryEntity> kindOpt = Tokens.find(entity, STATEFUL);
        if (kindOpt.isEmpty()) {
            return null;
        }
        HistoryEntity kind = kindOpt.orElseThrow();
        if (kind == HistoryEntity.ISSUE && Objects.equals(IssueStatus.RESOLVED.name(), to)) {
            return IssueId.parse(id).flatMap(rows::findIssue)
                    .map(row -> workRuleCheckGate.status(kind, id, row.projectId()))
                    .orElse(new RuleCheckStatus(false, 0L, List.of()));
        }
        if (kind == HistoryEntity.TASK && Objects.equals(TaskState.COMPLETED.name(), to)) {
            return TaskId.parse(id).flatMap(rows::findTask)
                    .map(row -> workRuleCheckGate.status(kind, id, row.projectId()))
                    .orElse(new RuleCheckStatus(false, 0L, List.of()));
        }
        return null;
    }

    private static LookupException notFound(HistoryEntity kind, @Nullable String id) {
        return new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), Optional.ofNullable(id).orElse("")));
    }
}
