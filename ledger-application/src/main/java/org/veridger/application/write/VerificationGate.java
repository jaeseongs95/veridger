// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.model.HistoryEntry;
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
 * of that issue or task that passed and that is not older than the last return of the work by a reviewer that was not undone; otherwise the
 * completion is refused with {@code VERIFICATION_REQUIRED}. A retracted pass does not stand; a retracted failure does, until a
 * newer record passes, so nobody completes work by taking back the check that failed. Only the owner at the admin console can
 * complete without such a record, for a reason that is recorded with the completion; the reason of an agent changes nothing.
 * Every completion path asks this class: {@link TransitionOperation} (the transition tool, the batch, the owner at the admin
 * console) and {@link RecordDeliverableOperation} (a deliverable recorded with {@code mark_done}, alone or in a batch).
 *
 * <p>The caller asks after it holds the row of the issue or task (a verification record of it is written only while its writer
 * holds the same row), so a record that is being written either committed before the question (and is seen) or waits for the
 * completion to commit (and is a check after the completion): the answer never misses a failed record that committed first.
 * The undoing of a reviewer's return and an import are not completions of new work and are never asked about.
 */
@Component
@RequiredArgsConstructor
public class VerificationGate {

    /** The latest standing record of a target and the gap of a completion ({@code missing}, null when there is none). */
    public record Status(boolean required, @Nullable VerificationGap missing, @Nullable String latestId,
            @Nullable String latestVerdict) {

        /** The gap of a completion, empty when the latest standing record passed and is current. */
        public Optional<VerificationGap> gap() {
            return Optional.ofNullable(missing);
        }

        /** Whether a completion is refused, unless the owner gives a waiver reason. */
        public boolean blocks() {
            return required && missing != null;
        }
    }

    private final VerificationRepository verifications;
    private final ReviewReversals reversals;
    private final Clock clock;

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
        Optional<HistoryEntry> returned = reversals.lastReturn(entity, id);
        if (returned.isPresent()) {
            OptionalLong created = verifications.creation(found.id());
            if (created.isPresent() && created.getAsLong() < Objects.requireNonNull(returned.orElseThrow().id())) {
                return new Status(required, VerificationGap.STALE_AFTER_RETURN, found.id(), found.verdict().name());
            }
        }
        return new Status(required, null, found.id(), found.verdict().name());
    }

    /**
     * Decides a completion of {@code entity} {@code id} (the caller holds its row): passes when the rule does not cover the move,
     * when the project does not require verification records, or when the latest standing record passed; otherwise returns the
     * reason of the owner to record with the completion, or refuses the completion.
     *
     * @param waiverReason the validated waiver reason of the owner at the console, or null
     * @return the waiver reason to record with the completion, or empty when nothing is waived
     * @throws TransitionException VERIFICATION_REQUIRED when the completion needs a passing record and the owner gave no reason
     */
    Optional<String> requireForCompletion(WriteContext ctx, HistoryEntity entity, String id, ProjectId project,
            LifecycleState to, @Nullable String waiverReason) {
        if (isExempt(entity, to)) {
            return Optional.empty();
        }
        Status status = status(entity, id, project, ctx);
        if (!status.blocks()) {
            return Optional.empty();
        }
        if (waiverReason == null || !ctx.session().console()) {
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
        return Optional.of(waiverReason);
    }

    /** Records the waiver of a completion, which refers to the history row of its transition. */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String id, ProjectId project, String toState,
            String reason) {
        verifications.insertWaiver(new VerificationRepository.Waiver(historyId, project.value(),
                DeliverableTarget.of(entity), id, toState, reason, ctx.author().value(), clock.instant()));
    }
}
