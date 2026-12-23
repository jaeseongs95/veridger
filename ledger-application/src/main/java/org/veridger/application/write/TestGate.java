// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.LongConsumer;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;

/**
 * The test gate of a completion, beside {@link VerificationGate} and asked at the same places under the same row lock:
 * an issue that moves to {@code RESOLVED} and a task that moves to {@code COMPLETED}, in a project whose test gate is
 * on, needs a non-empty test scope with every case met (or waived by a reviewer) by results published after the case's
 * {@code linked_seq} and after the last return of the work by a reviewer; otherwise the completion is refused with
 * {@code TESTS_INCOMPLETE}, unless {@code tests_waived_reason} is provided. Work without a test scope has nothing that
 * shows it was tested, so it needs the reason too.
 *
 * <p>The gate pins the eager {@code test_ms_summary} row of the milestone ({@link TestMilestonePin}, Tier 9 in the
 * global lock order) before reading case states and scope membership so a concurrent publication or unlink cannot slip
 * past the gate.
 */
@Component
public class TestGate {

    /**
     * Where a completion stands: whether the gate holds it ({@code required}), the milestone its scope targets (null when it
     * has no scope), and the counts of the scope.
     */
    public record Status(boolean required, @Nullable String milestoneId, TestTally tally) {

        static final Status NOT_REQUIRED = new Status(false, null, TestTally.EMPTY);

        /** Whether a completion is refused without a waiver reason. */
        public boolean blocks() {
            return required && !tally.satisfied();
        }
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository scopes;
    private final TestStandings standings;
    private final TestMilestonePin milestonePin;
    private final VerificationRepository verifications;
    private final HistoryRepository history;
    private final TestCompletionWaiverRepository waivers;
    private final Clock clock;

    public TestGate(ProjectAttributeService attributes, TestScopeRepository scopes, TestStandings standings,
            TestMilestonePin milestonePin, VerificationRepository verifications, HistoryRepository history,
            TestCompletionWaiverRepository waivers, Clock clock) {
        this.attributes = attributes;
        this.scopes = scopes;
        this.standings = standings;
        this.milestonePin = milestonePin;
        this.verifications = verifications;
        this.history = history;
        this.waivers = waivers;
        this.clock = clock;
    }

    /** The status of the completion of an issue or task of {@code project} as it is now (read-only console display). */
    public Status status(HistoryEntity entity, String id, ProjectId project) {
        return status(entity, id, project, false);
    }

    private Status status(HistoryEntity entity, String id, ProjectId project, boolean pin) {
        if (entity != HistoryEntity.ISSUE && entity != HistoryEntity.TASK) {
            return Status.NOT_REQUIRED;
        }
        if (!attributes.of(project.value()).testGate()) {
            return Status.NOT_REQUIRED;
        }
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestScopeRepository.Selector> selectors = scopes.selectors(owner);
        if (selectors.isEmpty()) {
            return new Status(true, null, TestTally.EMPTY);
        }
        String milestone = selectors.getFirst().milestoneId();
        if (pin) {
            milestonePin.pin(project.value(), milestone);
        }
        Set<String> members = scopes.members(owner);
        if (members.isEmpty()) {
            return new Status(true, milestone, TestTally.EMPTY);
        }
        Optional<Instant> returned = returnedAt(entity, id);
        Map<String, TestStanding> scoped = standings.ofScope(project.value(), milestone, members,
                returned.isPresent() ? returned.orElseThrow() : null);
        return new Status(true, milestone, TestTally.of(scoped.values()));
    }

    /** When a reviewer last returned the work, if anyone did: results published until then do not count. */
    public Optional<Instant> returnedAt(HistoryEntity entity, String id) {
        OptionalLong returned = verifications.lastReturn(DeliverableTarget.of(entity), id);
        if (returned.isEmpty()) {
            return Optional.empty();
        }
        return history.findById(returned.getAsLong()).map(HistoryEntry::at);
    }

    /**
     * Decides a completion of {@code entity} {@code id} (the caller holds its row): passes when the move is not a
     * completion the gate covers or the gate does not hold the issue or task; otherwise returns the status to record
     * with the waiver of the call, or refuses the completion when the scope is missing, empty or not met and there is no
     * waiver reason.
     */
    @Nullable Status waiverOf(HistoryEntity entity, String id, ProjectId project, LifecycleState to,
            @Nullable String waiverReason) {
        if (VerificationGate.isExempt(entity, to)) {
            return null;
        }
        Status status = status(entity, id, project, true);
        if (!status.blocks()) {
            return null;
        }
        if (waiverReason == null) {
            TestTally t = status.tally();
            String milestoneId = status.milestoneId();
            Map<String, List<String>> details = new LinkedHashMap<>();
            details.put("target", List.of(entity.token(), id));
            if (milestoneId != null) {
                details.put("milestone_id", List.of(milestoneId));
            }
            details.put("members", List.of(String.valueOf(t.members())));
            details.put("not_run", List.of(String.valueOf(t.notRun())));
            details.put("fail", List.of(String.valueOf(t.failed())));
            details.put("error", List.of(String.valueOf(t.errored())));
            details.put("skip", List.of(String.valueOf(t.skipped())));
            details.put("unstable", List.of(String.valueOf(t.unstable())));
            String summary = t.members() == 0 ? "members=0" : t.unmetSummary();
            throw new TransitionException(TransitionCode.TESTS_INCOMPLETE, List.of(entity.token(), id, summary,
                    milestoneId == null ? "-" : milestoneId), details);
        }
        return status;
    }

    /**
     * Records the waiver of a completion once its transition history row is known: at once for a single write, after the
     * history of the batch is written for a batch (the waiver row refers to the history row).
     */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String id, ProjectId project,
            String toState, String reason, Status status) {
        Instant now = clock.instant();
        String by = ctx.author().value();
        TestTally t = status.tally();
        DeliverableTarget kind = DeliverableTarget.of(entity);
        LongConsumer write = realId -> waivers.insert(new TestCompletionWaiverRepository.Waiver(realId,
                project.value(), kind, id, toState, status.milestoneId(), t.members(), t.notRun(),
                t.failed(), t.errored(), t.skipped(), t.unstable(), reason, by, now));
        BatchBuffer batch = ctx.batch();
        if (batch != null) {
            batch.afterHistory(historyId, write);
        } else {
            write.accept(historyId);
        }
    }
}
