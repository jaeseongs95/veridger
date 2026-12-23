// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.VerificationGap;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Component;

/**
 * The one rule of a completion that needs a verification record: an issue that moves to {@code RESOLVED} and a task
 * that moves to {@code COMPLETED}, in a project whose {@code verify_required} is on, needs a latest standing verification record
 * of that issue or task that passed and that is not older than the last return of the work by a reviewer; otherwise the
 * completion is refused with {@code VERIFICATION_REQUIRED}, unless the caller gives a waiver reason, which is then recorded with
 * the completion. Every completion path asks this class: {@link TransitionOperation} (the transition tool, the batch, the owner
 * at the admin console) and {@link RecordDeliverableOperation} (a deliverable recorded with {@code mark_done}, alone or in a
 * batch).
 *
 * <p>The caller asks after it holds the row of the issue or task (a verification record of it is written only while its writer
 * holds the same row), so a record that is being written either committed before the question (and is seen) or waits for the
 * completion to commit (and is a check after the completion): the answer never misses a failed record that committed first.
 * The undoing of a reviewer's return and an import are not completions of new work and are never asked about.
 */
@Component
public class VerificationGate {

    /** The latest standing record of a target and the gap of a completion ({@code missing}, null when there is none). */
    public record Status(boolean required, @Nullable VerificationGap missing, @Nullable String latestId,
            @Nullable String latestVerdict) {

        /** The gap of a completion, empty when the latest standing record passed and is current. */
        public Optional<VerificationGap> gap() {
            return Optional.ofNullable(missing);
        }

        /** Whether a completion is refused without a waiver reason. */
        public boolean blocks() {
            return required && missing != null;
        }
    }

    private final VerificationRepository verifications;
    private final Clock clock;

    public VerificationGate(VerificationRepository verifications, Clock clock) {
        this.verifications = verifications;
        this.clock = clock;
    }

    /** Whether moving {@code entity} to {@code to} is no completion that the rule covers. */
    public static boolean isExempt(HistoryEntity entity, LifecycleState to) {
        return (entity != HistoryEntity.ISSUE || to != IssueStatus.RESOLVED)
                && (entity != HistoryEntity.TASK || to != TaskState.COMPLETED);
    }

    /** The status of the completion of an issue or task of {@code project} as it is now (the console shows it before a move). */
    public Status status(HistoryEntity entity, String id, ProjectId project) {
        return status(entity, id, project, null);
    }

    Status status(HistoryEntity entity, String id, ProjectId project, @Nullable WriteContext ctx) {
        boolean required = verifications.verifyRequired(project.value());
        DeliverableTarget kind = DeliverableTarget.of(entity);
        Optional<VerificationRepository.Latest> inBatch = ctx == null
                ? Optional.empty()
                : ctx.latestBatchVerification(kind, id);
        if (inBatch.isPresent()) {
            VerificationRepository.Latest found = inBatch.orElseThrow();
            if (found.verdict() == VerificationVerdict.FAIL) {
                return new Status(required, VerificationGap.LATEST_FAILED, found.id(), found.verdict().name());
            }
            return new Status(required, null, found.id(), found.verdict().name());
        }
        Optional<VerificationRepository.Latest> latest = ctx == null
                ? verifications.latestStanding(kind, id)
                : verifications.latestStanding(kind, id, ctx.retractedVerifications());
        if (latest.isEmpty()) {
            return new Status(required, VerificationGap.NONE, null, null);
        }
        VerificationRepository.Latest found = latest.orElseThrow();
        if (found.verdict() == VerificationVerdict.FAIL) {
            return new Status(required, VerificationGap.LATEST_FAILED, found.id(), found.verdict().name());
        }
        OptionalLong returned = verifications.lastReturn(kind, id);
        if (returned.isPresent()) {
            OptionalLong created = verifications.creation(found.id());
            if (created.isPresent() && created.getAsLong() < returned.getAsLong()) {
                return new Status(required, VerificationGap.STALE_AFTER_RETURN, found.id(), found.verdict().name());
            }
        }
        return new Status(required, null, found.id(), found.verdict().name());
    }

    /**
     * Decides a completion of {@code entity} {@code id} (the caller holds its row): passes when the rule does not cover the move,
     * when the project does not require verification records, or when the latest standing record passed; otherwise returns the
     * waiver reason to record with the completion, or refuses the completion when there is none.
     *
     * @param waiverReason the validated waiver reason of the call, or null
     * @return the waiver reason to record with the completion, or empty when nothing is waived
     * @throws TransitionException VERIFICATION_REQUIRED when the completion needs a passing record and has no waiver reason
     */
    Optional<String> requireForCompletion(WriteContext ctx, HistoryEntity entity, String id, ProjectId project,
            LifecycleState to, @Nullable String waiverReason) {
        return Optional.ofNullable(waiverOf(ctx, entity, id, project, to, waiverReason));
    }

    /**
     * As {@link #requireForCompletion}, for a caller that keeps the answer in a field: the waiver reason to record with the
     * completion, or null when nothing is waived.
     */
    @Nullable String waiverOf(WriteContext ctx, HistoryEntity entity, String id, ProjectId project, LifecycleState to,
            @Nullable String waiverReason) {
        if (isExempt(entity, to)) {
            return null;
        }
        Status status = status(entity, id, project, ctx);
        if (!status.blocks()) {
            return null;
        }
        if (waiverReason == null) {
            String gap = Objects.requireNonNull(status.missing()).name();
            Map<String, List<String>> details = new LinkedHashMap<>();
            details.put("gap", List.of(gap));
            details.put("target", List.of(entity.token(), id));
            String latestId = status.latestId();
            if (latestId != null) {
                details.put("latest_verification", List.of(latestId));
            }
            throw new TransitionException(TransitionCode.VERIFICATION_REQUIRED, List.of(entity.token(), id, gap,
                    latestId == null ? "-" : latestId), details);
        }
        return waiverReason;
    }

    /**
     * Records the waiver of a completion once its transition history row is known: at once for a single write, after the history
     * of the batch is written for a batch (the waiver row refers to the history row).
     */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String id, ProjectId project, String toState,
            String reason) {
        java.time.Instant now = clock.instant();
        String by = ctx.author().value();
        DeliverableTarget kind = DeliverableTarget.of(entity);
        BatchBuffer batch = ctx.batch();
        if (batch != null) {
            batch.afterHistory(historyId, realId -> verifications.insertWaiver(new VerificationRepository.Waiver(realId,
                    project.value(), kind, id, toState, reason, by, now)));
        } else {
            verifications.insertWaiver(new VerificationRepository.Waiver(historyId, project.value(), kind, id, toState,
                    reason, by, now));
        }
    }
}
