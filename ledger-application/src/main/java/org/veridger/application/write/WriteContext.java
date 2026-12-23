// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.workrule.WorkRuleHeadCache;
import org.veridger.application.workrule.WorkRuleHeadCache.HeadSnapshot;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * What the body of a write knows: the trusted session, the validated reason, the operation key, and an optional
 * {@link BatchBuffer} when running inside {@link BatchService#batch}.
 */
public record WriteContext(GateSession session, Reason reason, OperationKey operationKey, @Nullable BatchBuffer batch,
        WorkRuleHeadCache workRuleHeads, boolean enforceRulesAck) {

    public WriteContext(GateSession session, Reason reason, OperationKey operationKey) {
        this(session, reason, operationKey, null, new WorkRuleHeadCache(), true);
    }

    WriteContext(GateSession session, Reason reason, OperationKey operationKey, @Nullable BatchBuffer batch) {
        this(session, reason, operationKey, batch, batch != null ? batch.workRuleHeads() : new WorkRuleHeadCache(),
                true);
    }

    WriteContext(GateSession session, Reason reason, OperationKey operationKey, @Nullable BatchBuffer batch,
            boolean enforceRulesAck) {
        this(session, reason, operationKey, batch, batch != null ? batch.workRuleHeads() : new WorkRuleHeadCache(),
                enforceRulesAck);
    }

    public AuthorId author() {
        return session.author();
    }

    public String login() {
        return session.channel().login();
    }

    /** The authenticated CI caller context, or {@code null} for non-CI callers. */
    public @Nullable CiCaller ci() {
        return session.ci();
    }

    boolean isBatched() {
        return batch != null;
    }

    /**
     * Holds the row of the project. Inside a batch the planner pinned what was there when the batch began; of what it did not
     * pin, a row that is not there is not found, and one that is came or changed since. The other pins do the same.
     */
    void pinProject(Rows rows, ProjectId id) {
        if (batch == null) {
            rows.pinProject(id);
        } else if (!batch.hasPinnedProject(id)) {
            rows.project(id);
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", id.value()));
        }
    }

    void requirePinnedIssue(IssueId id) {
        if (batch != null && !batch.hasPinnedIssue(id)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.ISSUE.token(), id.value()));
        }
    }

    /**
     * Holds the row of an issue and returns its project: inside a batch the planner pinned it (Tier 2), else it is pinned
     * here. An issue never moves to another project, so the project read after the pin is the one it stays in.
     */
    ProjectId pinIssue(Rows rows, IssueId id) {
        if (batch == null) {
            if (!rows.pinIssue(id)) {
                throw Rows.notFound(HistoryEntity.ISSUE.token(), id.value());
            }
            return rows.issue(id).projectId();
        }
        ProjectId project = rows.issue(id).projectId();
        requirePinnedIssue(id);
        return project;
    }

    ProjectId pinSpec(Rows rows, SpecId id) {
        if (batch == null) {
            return rows.pinSpec(id);
        }
        ProjectId project = rows.spec(id).projectId();
        if (!batch.hasPinnedSpec(id)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.SPEC.token(), id.value()));
        }
        return project;
    }

    ProjectId pinTask(Rows rows, TaskId id) {
        if (batch == null) {
            return rows.pinTask(id);
        }
        ProjectId project = rows.task(id).projectId();
        if (!batch.hasPinnedTask(id)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.TASK.token(), id.value()));
        }
        return project;
    }

    ProjectId pinCriterion(Rows rows, CriterionId id) {
        if (batch == null) {
            return rows.pinCriterion(id);
        }
        ProjectId project = rows.criterion(id).projectId();
        if (!batch.hasPinnedCriterion(id)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.CRITERION.token(), id.value()));
        }
        return project;
    }

    void markCreatedIssue(IssueId id) {
        if (batch != null) {
            batch.markPinnedIssue(id);
        }
    }

    void markCreatedSpec(SpecId id) {
        if (batch != null) {
            batch.markPinnedSpec(id);
        }
    }

    void markCreatedTask(TaskId id) {
        if (batch != null) {
            batch.markPinnedTask(id);
        }
    }

    void markCreatedCriterion(CriterionId id) {
        if (batch != null) {
            batch.markPinnedCriterion(id);
        }
    }

    /**
     * Authorizes {@code targets} against {@code session_grant}. For single writes, acquires and stamps the grants in
     * canonical ascending order via {@link WriteGate#authorizeAll}. Inside a batch, verifies every target was already
     * locked in Phase 1.5 (refusing missing grants with {@code SESSION_NOT_GRANTED} and never acquiring out-of-order
     * {@code session_grant} locks during Phase 2).
     */
    void authorize(WriteGate gate, Collection<Target> targets) {
        if (session.ci() != null) {
            gate.authorizeCi(session.ci(), targets);
            return;
        }
        if (batch == null) {
            gate.authorizeAll(author(), targets);
        } else {
            for (Target target : targets) {
                if (!batch.isAuthorized(target)) {
                    gate.requireLive(author(), target);
                    throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                            List.of("session_grant", target.project().value() + ":" + target.scope().token()));
                }
            }
        }
        if (enforceRulesAck) {
            gate.requireWorkRulesAcknowledged(author(), session.channel(), session.console(), targets, workRuleHeads);
        }
    }

    /** Returns the per-transaction cached lockless work-rule head snapshot for {@code projectId}. */
    HeadSnapshot workRuleHead(ProjectId projectId, Function<ProjectId, HeadSnapshot> loader) {
        return workRuleHeads.getOrLoad(projectId, loader);
    }

    /**
     * Holds the code of the relation kind in the direction the caller read (see {@link CommonCodeRepository#holdDirection}),
     * after the entities and the grants and before the first number: the last lock of the order of {@code LockOrder}
     * except the numbers. Inside a batch the entry was held in Phase 1.6 (in the order of the codes), never here.
     *
     * @throws ConflictException CONCURRENT_MODIFICATION when the direction is another one now
     */
    void holdRelationDirection(CommonCodeRepository codes, String kind, CodeDirection direction) {
        boolean held = batch == null
                ? codes.holdDirection(CodeGroup.RELATION_KIND, CodeValue.of(kind), direction)
                : batch.hasHeldRelationKind(kind, direction);
        if (!held) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("common_code", kind));
        }
    }

    /** Appends history immediately for a single write, or buffers it for canonical Tier 9 flush in a batch. */
    long appendHistory(HistoryWriter writer, HistoryWriter.Entry entry) {
        return batch == null ? writer.append(this, entry) : batch.deferHistory(this, entry);
    }

    /** Verification record ids retracted earlier in this batch, or empty outside a batch. */
    Set<String> retractedVerifications() {
        return batch == null ? Set.of() : batch.retractedVerifications();
    }

    /** Marks a verification recorded inside this batch so subsequent operations see its exact in-batch ordering. */
    void markRecordedVerification(String id, VerificationVerdict verdict, long verNo,
            List<VerificationRepository.Target> targets, List<VerificationRepository.Item> items) {
        if (batch != null) {
            batch.recordVerification(id, verdict, verNo, targets, items);
        }
    }

    /** The latest verification recorded for {@code (entity, targetId)} earlier in this batch, or empty outside a batch. */
    Optional<VerificationRepository.Latest> latestBatchVerification(DeliverableTarget entity, String targetId) {
        return batch == null ? Optional.empty() : batch.latestRecordedVerification(entity, targetId);
    }

    /** The items of a verification recorded earlier in this batch, or empty when not from this batch. */
    Optional<List<VerificationRepository.Item>> batchVerificationItems(String verificationId) {
        return batch == null ? Optional.empty() : batch.recordedVerificationItems(verificationId);
    }
}
