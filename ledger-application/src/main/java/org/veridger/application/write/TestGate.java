// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongConsumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeRepository;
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
 * on, needs a non-empty test scope with every case met by results published after the case's {@code linked_seq} and after
 * the last return of the work by a reviewer; otherwise the completion is refused with {@code TESTS_INCOMPLETE}. Work that
 * has no case (research, a document, an installation) is completed with {@code tests_waived_reason}, which its reviewer
 * judges. While a case is unmet only the owner at the admin console can complete the work, for a reason too.
 *
 * <p>A case that a reviewer asked back when they returned the work ({@link CaseDemands}) holds the completion in every project,
 * whether its test gate is on or off: until the scope has the case again and it is met, the completion is refused with
 * {@code CASES_NOT_RETURNED}, and only the owner can go past it, for a reason.
 *
 * <p>The gate pins the eager {@code test_ms_summary} row of the milestone ({@link TestMilestonePin}, in the order of
 * {@code LockOrder}) before reading case states and scope membership so a concurrent publication or unlink cannot slip
 * past the gate.
 */
@Component
@RequiredArgsConstructor
public class TestGate {

    /**
     * Where a completion stands: whether the gate holds it ({@code required}), the milestone its scope targets (null when it
     * has no scope), the counts of the scope, and the cases that a reviewer asked back and that are not met in the scope.
     */
    public record Status(boolean required, @Nullable String milestoneId, TestTally tally, List<String> askedBack) {

        static final Status NOT_REQUIRED = new Status(false, null, TestTally.EMPTY, List.of());

        /** Whether a completion is refused without a waiver reason that counts. */
        public boolean blocks() {
            return !askedBack.isEmpty() || (required && !tally.satisfied());
        }
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository scopes;
    private final TestStandings standings;
    private final TestMilestonePin milestonePin;
    private final ReviewReversals reversals;
    private final TestCompletionWaiverRepository waivers;
    private final TestCaseDemandRepository demands;
    private final Clock clock;

    /** The status of the completion of an issue or task of {@code project} as it is now (read-only console display). */
    public Status status(HistoryEntity entity, String id, ProjectId project) {
        return status(entity, id, project, false);
    }

    private Status status(HistoryEntity entity, String id, ProjectId project, boolean pin) {
        if (entity != HistoryEntity.ISSUE && entity != HistoryEntity.TASK) {
            return Status.NOT_REQUIRED;
        }
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        boolean required = attributes.of(project.value()).testGate();
        List<String> askedBack = demands.ofOwner(owner).stream().map(TestCaseDemandRepository.Demand::caseId).toList();
        if (!required && askedBack.isEmpty()) {
            return Status.NOT_REQUIRED;
        }
        List<TestScopeRepository.Selector> selectors = scopes.selectors(owner);
        if (selectors.isEmpty()) {
            return new Status(required, null, TestTally.EMPTY, askedBack);
        }
        String milestone = selectors.getFirst().milestoneId();
        if (pin) {
            milestonePin.pin(project.value(), milestone);
        }
        Map<String, TestStanding> standing = standingsOf(owner, project.value(), milestone);
        return new Status(required, milestone, TestTally.of(standing.values()), notMet(askedBack, standing));
    }

    /**
     * How each active, enabled case of the scope of an issue or task stands, by case id. A result that was published before a
     * reviewer last returned the work does not count. A completion is decided on these standings, and the pages and
     * {@code ledger_tests} show the same ones.
     */
    public Map<String, TestStanding> standingsOf(TestScopeRepository.Owner owner, String project, String milestoneId) {
        Set<String> members = scopes.members(owner);
        if (members.isEmpty()) {
            return Map.of();
        }
        Optional<Instant> returned = returnedAt(HistoryEntity.valueOf(owner.entity()), owner.id());
        return standings.ofScope(project, milestoneId, members, returned.isPresent() ? returned.orElseThrow() : null);
    }

    /** The cases that a reviewer asked back from the issue or task, each with whether it is met in its scope again. */
    public Map<TestCaseDemandRepository.Demand, Boolean> askedBack(TestScopeRepository.Owner owner, String project) {
        List<TestCaseDemandRepository.Demand> asked = demands.ofOwner(owner);
        if (asked.isEmpty()) {
            return Map.of();
        }
        List<TestScopeRepository.Selector> selectors = scopes.selectors(owner);
        Map<String, TestStanding> standing = selectors.isEmpty() ? Map.of()
                : standingsOf(owner, project, selectors.getFirst().milestoneId());
        List<String> missing = notMet(asked.stream().map(TestCaseDemandRepository.Demand::caseId).toList(), standing);
        Map<TestCaseDemandRepository.Demand, Boolean> out = new LinkedHashMap<>();
        asked.forEach(d -> out.put(d, !missing.contains(d.caseId())));
        return out;
    }

    /** Those of the cases that the scope does not hold or that are not met in it. */
    private static List<String> notMet(List<String> caseIds, Map<String, TestStanding> standing) {
        return caseIds.stream().filter(id -> {
            TestStanding of = standing.get(id);
            return of == null || !of.satisfied();
        }).toList();
    }

    /** When a reviewer last returned the work, unless the return was undone: results published until then do not count. */
    Optional<Instant> returnedAt(HistoryEntity entity, String id) {
        return reversals.lastReturn(entity, id).map(HistoryEntry::at);
    }

    /**
     * Decides a completion of {@code entity} {@code id} (the caller holds its row): passes when the move is not a
     * completion the gate covers or the gate does not hold the issue or task; otherwise returns the status to record
     * with the waiver of the call, or refuses the completion when there is no waiver reason, or when a case is unmet and
     * the reason is not the owner's.
     */
    @Nullable Status waiverOf(WriteContext ctx, HistoryEntity entity, String id, ProjectId project, LifecycleState to,
            @Nullable String waiverReason) {
        if (VerificationGate.isExempt(entity, to)) {
            return null;
        }
        Status status = status(entity, id, project, true);
        if (!status.blocks()) {
            return null;
        }
        TestTally t = status.tally();
        if (!status.askedBack().isEmpty() && (waiverReason == null || !ctx.session().console())) {
            throw new TransitionException(TransitionCode.CASES_NOT_RETURNED, List.of(entity.token(), id,
                    String.join(", ", status.askedBack())), Map.of("target", List.of(entity.token(), id),
                    "cases", status.askedBack()));
        }
        if (waiverReason == null || (t.members() > 0 && !ctx.session().console())) {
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
