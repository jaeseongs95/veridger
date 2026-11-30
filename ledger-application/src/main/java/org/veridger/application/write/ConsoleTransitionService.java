// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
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
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The state change of an issue, specification, task, or milestone criterion that the signed-in owner makes at the admin
 * console (S-0008). It goes through the same transition operation, the same rules of the states and the same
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
            String reopen) {
    }

    private final TransitionOperation operation;
    private final Rows rows;
    private final DeliverableRepository deliverables;
    private final ReviewReversals reversals;

    public ConsoleTransitionService(TransitionOperation operation, Rows rows, DeliverableRepository deliverables,
            ReviewReversals reversals) {
        this.operation = operation;
        this.rows = rows;
        this.deliverables = deliverables;
        this.reversals = reversals;
    }

    /**
     * The states the record can be moved to from where it is: every state of the entity but the one it is in, except
     * that {@code VERIFIED} is offered only from the reported state ({@code RESOLVED}, {@code COMPLETED}) or from the
     * working state that a standing return of a reviewer left (S-0007), {@code RESOLVED} only when a deliverable is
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
                yield new Choices(kind.token(), row.id().value(), row.status().name(), row.version(),
                        targets(IssueStatus.values(), row.status(), kind, row.id().value(), IssueStatus.RESOLVED,
                                IssueStatus.VERIFIED,
                                to -> to != IssueStatus.MERGED && (to != IssueStatus.RESOLVED || delivered)),
                        row.status().verification() ? IssueStatus.OPEN.name() : null);
            }
            case SPEC -> {
                var row = SpecId.parse(id).flatMap(rows::findSpec).orElseThrow(() -> notFound(kind, id));
                yield new Choices(kind.token(), row.id().value(), row.status().name(), row.version(),
                        targets(SpecStatus.values(), row.status(), kind, row.id().value(), SpecStatus.COMPLETED,
                                SpecStatus.VERIFIED, to -> true),
                        row.status().verification() ? SpecStatus.ACTIVE.name() : null);
            }
            case TASK -> {
                var row = TaskId.parse(id).flatMap(rows::findTask).orElseThrow(() -> notFound(kind, id));
                yield new Choices(kind.token(), row.id().value(), row.state().name(), row.version(),
                        targets(TaskState.values(), row.state(), kind, row.id().value(), TaskState.COMPLETED,
                                TaskState.VERIFIED, to -> to != TaskState.UNKNOWN),
                        row.state().verification() ? TaskState.ACTIVE.name() : null);
            }
            case CRITERION -> {
                var row = CriterionId.parse(id).flatMap(rows::findCriterion).orElseThrow(() -> notFound(kind, id));
                yield new Choices(kind.token(), row.id().value(), row.state().name(), row.version(),
                        List.of(CriterionState.values()).stream().filter(to -> to != row.state())
                                .map(CriterionState::name).toList(),
                        row.state().verification() ? CriterionState.ACTIVE.name() : null);
            }
            default -> throw new IllegalStateException("STATEFUL has no such entity");
        };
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
    public TransitionResult change(OwnerIdentity owner, String operationKey, String entity, String id, Long version,
            String to, String reason) {
        Objects.requireNonNull(owner);
        if (to == null || to.isBlank()) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (reason == null || reason.isBlank()) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
        return operation.runAsConsole(new TransitionCommand(operationKey, entity, id, version, to, reason,
                EVIDENCE_PREFIX + owner.value(), null, null, null));
    }

    private static LookupException notFound(HistoryEntity kind, String id) {
        return new LookupException(LookupCode.NOT_FOUND, List.of(kind.token(), Optional.ofNullable(id).orElse("")));
    }
}
