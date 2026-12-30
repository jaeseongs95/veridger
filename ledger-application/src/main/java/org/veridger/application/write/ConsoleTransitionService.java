// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.WorkRuleReadRepository.WaiverRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The state change of an issue, specification, or task that the signed-in owner makes at the admin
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
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class ConsoleTransitionService {

    /** What the evidence address of a console move starts with; the rest is the identity the owner signed in with. */
    public static final String EVIDENCE_PREFIX = "admin-console:";

    private static final HistoryEntity[] STATEFUL = {
        HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK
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

    /** What can hold a completion that the owner lets through with the reason why the tests are waived. */
    public enum Held {
        /** Items that a reviewer asked back and that the text lacks, or that have no test case for them. */
        ITEMS,
        /** Milestones of the record that do not check it under the coverage gate. */
        COVERAGE
    }

    /** One thing that holds a completion, with the items or the milestones it names. */
    public record Hold(Held held, String names) {
    }

    /** A move and the required work rules that this very call went past with it: none when it was sent before. */
    public record Moved(TransitionResult result, List<MissingRule> waivedRules) {
    }

    private final TransitionOperation operation;
    private final Rows rows;
    private final DeliverableRepository deliverables;
    private final ReviewReversals reversals;
    private final WorkRuleCheckGate workRuleCheckGate;
    private final OwnerAuditWriter audit;
    private final CompletionGates gates;

    /** The required work rules that the verification of an issue or task has not checked; its completion needs a reason. */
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
     * What holds the completion of the record besides the test gate ({@link CompletionGates#holds}). Nothing while a return of a
     * reviewer stands: moving the record back to its reported state then undoes the return, which no gate holds.
     */
    @Transactional(readOnly = true)
    public List<Hold> completionHolds(String entity, String id) {
        HistoryEntity kind = Tokens.parse("entity", entity, STATEFUL);
        record Located(ProjectId project, LifecycleState state) {
        }
        Located located = switch (kind) {
            case ISSUE -> IssueId.parse(id).flatMap(rows::findIssue).map(row -> new Located(row.projectId(), row.status()))
                    .orElseThrow(() -> notFound(kind, id));
            case SPEC -> SpecId.parse(id).flatMap(rows::findSpec).map(row -> new Located(row.projectId(), row.status()))
                    .orElseThrow(() -> notFound(kind, id));
            case TASK -> TaskId.parse(id).flatMap(rows::findTask).map(row -> new Located(row.projectId(), row.state()))
                    .orElseThrow(() -> notFound(kind, id));
            default -> throw new IllegalStateException("STATEFUL has no such entity");
        };
        if (reversals.standingReturn(kind, id, located.state()).isPresent()) {
            return List.of();
        }
        return gates.holds(kind, id, located.project());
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
            default -> throw new IllegalStateException("STATEFUL has no such entity");
        };
    }

    private Choices issueChoices(String id, IssueStatus status, long version, boolean delivered) {
        return new Choices(HistoryEntity.ISSUE.token(), id, status.name(), version,
                targets(IssueStatus.values(), status, HistoryEntity.ISSUE, id, IssueStatus.RESOLVED,
                        IssueStatus.VERIFIED,
                        to -> to != IssueStatus.MERGED && (to != IssueStatus.RESOLVED || delivered)
                                && (to != IssueStatus.ACTIVE || status == IssueStatus.OPEN)),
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
     * has no passing verification record in a project that requires one ({@link VerificationGate}): the console refuses such a
     * completion without it and records it with it.
     */
    public TransitionResult change(OwnerIdentity owner, String operationKey, String entity, String id,
            @Nullable Long version, @Nullable String to, @Nullable String reason,
            @Nullable String verificationWaivedReason) {
        return change(owner, operationKey, entity, id, version, to, reason, verificationWaivedReason, null, null).result();
    }

    /**
     * As {@link #change(OwnerIdentity, String, String, String, Long, String, String, String)}, with the waiver reasons of a
     * completion whose test scope is not met in a project whose test gate is on ({@link TestGate}), and of one whose
     * verification did not check every required work rule ({@link WorkRuleCheckGate}). A completion that went past such rules is one
     * {@code RULE_GATE_OVERRIDE} row of the owner's audit trail; the same call sent again writes no other.
     */
    public Moved change(OwnerIdentity owner, String operationKey, String entity, String id,
            @Nullable Long version, @Nullable String to, @Nullable String reason,
            @Nullable String verificationWaivedReason, @Nullable String testsWaivedReason,
            @Nullable String rulesWaivedReason) {
        Objects.requireNonNull(owner);
        if (VisibleText.isBlank("to", to)) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (VisibleText.token(reason).isEmpty()) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
        WriteOperation.Answer<TransitionResult> answer = operation.answerAsConsole(new TransitionCommand(operationKey, entity, id,
                version, to, reason, EVIDENCE_PREFIX + owner.value(), null, null, null, verificationWaivedReason, testsWaivedReason,
                rulesWaivedReason, null, null));
        // the waiver was decided while the move held the row; a move that needed none (all rules checked, a return undone) has none
        Optional<WaiverRow> waiver = answer.replayed() ? Optional.empty() : workRuleCheckGate.waiver(answer.result().historyId());
        waiver.ifPresent(row -> audit.record(owner, OwnerAction.RULE_GATE_OVERRIDE, id, "entity=" + entity + ", to=" + to
                + ", rules_rev=" + row.rulesRev() + ", missing=" + row.missingRules()));
        return new Moved(answer.result(), waiver.map(workRuleCheckGate::waivedRules).orElse(List.of()));
    }

    private static LookupException notFound(HistoryEntity kind, @Nullable String id) {
        return new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), Optional.ofNullable(id).orElse("")));
    }
}
