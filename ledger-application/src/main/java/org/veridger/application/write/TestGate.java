// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.LongConsumer;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestPlanHeadPin;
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
import org.springframework.stereotype.Component;

/**
 * The test gate of a completion, beside {@link VerificationGate} and asked at the same places under the same row lock: an
 * issue that moves to {@code RESOLVED} and a task that moves to {@code COMPLETED}, in a project whose test gate is on and when
 * the issue or task has a test scope, needs a scope that holds a case and every case of it met (or waived by a reviewer) by
 * results published for the head revision of the plan of its milestone, and after the last return of the work by a reviewer;
 * otherwise the completion is refused with {@code TESTS_INCOMPLETE}, unless the caller gives {@code tests_waived_reason}, which
 * is then recorded with the counts it was decided on. The two gates are asked one after the other and both must pass.
 *
 * <p>The gate reads the states of the cases and the membership of the scope after it has locked the head of the plan of the
 * milestone ({@code test_plan_head}), which a publication of results and a move of the head lock when they write it. A completion
 * holds the row of its issue or task, not the row of the project that a publication locks; without the lock of the head, a
 * failure published at the same moment could commit after the gate had read the cases and be missed. So a completion waits for a
 * publication that is not committed yet and is decided on its results, and a publication that comes later is a result after the
 * completion, as with a verification record. The head is locked after the issue or task: a publication and a move of the head lock
 * no issue or task, so the order project, issue, task, head of the plan has no cycle.
 */
@Component
public class TestGate {

    /**
     * Where a completion stands: whether the gate holds it ({@code required}), the milestone and the head revision its scope is
     * counted against (null when the scope has no plan), and the counts of the scope.
     */
    public record Status(boolean required, String milestoneId, String planRevId, TestTally tally) {

        static final Status NOT_REQUIRED = new Status(false, null, null, TestTally.EMPTY);

        /** Whether a completion is refused without a waiver reason. */
        public boolean blocks() {
            return required && !tally.satisfied();
        }
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository scopes;
    private final TestStandings standings;
    private final TestPlanHeadPin heads;
    private final VerificationRepository verifications;
    private final HistoryRepository history;
    private final TestCompletionWaiverRepository waivers;
    private final Clock clock;

    public TestGate(ProjectAttributeService attributes, TestScopeRepository scopes, TestStandings standings,
            TestPlanHeadPin heads, VerificationRepository verifications, HistoryRepository history,
            TestCompletionWaiverRepository waivers, Clock clock) {
        this.attributes = attributes;
        this.scopes = scopes;
        this.standings = standings;
        this.heads = heads;
        this.verifications = verifications;
        this.history = history;
        this.waivers = waivers;
        this.clock = clock;
    }

    /** The status of the completion of an issue or task of {@code project} as it is now (the console shows it before a move). */
    public Status status(HistoryEntity entity, String id, ProjectId project) {
        return status(entity, id, project, false);
    }

    /**
     * The status of a completion; with {@code pin}, the head of the plan of the milestone of the scope is locked before the head and
     * the results are read, so a publication that is not committed yet is waited for and counted (a read-only caller does not lock).
     */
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
            return Status.NOT_REQUIRED;
        }
        String milestone = selectors.getFirst().milestoneId();
        if (pin) {
            heads.pin(project.value(), milestone);
        }
        Optional<String> head = standings.headRevision(project.value(), milestone);
        Set<String> members = scopes.members(owner);
        if (head.isEmpty()) {
            return new Status(true, milestone, null, TestTally.EMPTY);
        }
        String rev = head.orElseThrow();
        if (members.isEmpty()) {
            return new Status(true, milestone, rev, TestTally.EMPTY);
        }
        Optional<Instant> returned = returnedAt(entity, id);
        Map<String, TestStanding> all = returned.isPresent()
                ? standings.of(project.value(), milestone, returned.orElseThrow())
                : standings.of(project.value(), milestone);
        List<TestStanding> ofScope = new ArrayList<>(members.size());
        for (String caseId : members) {
            TestStanding standing = all.get(caseId);
            if (standing != null) {
                ofScope.add(standing);
            }
        }
        return new Status(true, milestone, rev, TestTally.of(ofScope));
    }

    /** When a reviewer last returned the work, if anyone did: results published until then do not count. */
    private Optional<Instant> returnedAt(HistoryEntity entity, String id) {
        OptionalLong returned = verifications.lastReturn(DeliverableTarget.of(entity), id);
        if (returned.isEmpty()) {
            return Optional.empty();
        }
        return history.findById(returned.getAsLong()).map(HistoryEntry::at);
    }

    /**
     * Decides a completion of {@code entity} {@code id} (the caller holds its row): passes when the move is not a completion the
     * gate covers or the gate does not hold the issue or task; otherwise returns the status to record with the waiver of the
     * call, or refuses the completion when the scope is not met and there is no waiver reason.
     *
     * @param waiverReason the validated {@code tests_waived_reason} of the call, or null
     * @return the status to record with the waiver, or null when nothing is waived
     * @throws TransitionException TESTS_INCOMPLETE when the scope is not met and there is no waiver reason
     */
    Status waiverOf(HistoryEntity entity, String id, ProjectId project, LifecycleState to, String waiverReason) {
        if (!VerificationGate.covers(entity, to)) {
            return null;
        }
        Status status = status(entity, id, project, true);
        if (!status.blocks()) {
            return null;
        }
        if (waiverReason == null) {
            TestTally t = status.tally();
            Map<String, List<String>> details = new LinkedHashMap<>();
            details.put("target", List.of(entity.token(), id));
            details.put("members", List.of(String.valueOf(t.members())));
            details.put("not_run", List.of(String.valueOf(t.notRun())));
            details.put("fail", List.of(String.valueOf(t.failed())));
            details.put("error", List.of(String.valueOf(t.errored())));
            details.put("skip", List.of(String.valueOf(t.skipped())));
            details.put("unstable", List.of(String.valueOf(t.unstable())));
            if (status.planRevId() != null) {
                details.put("plan_revision", List.of(status.planRevId()));
            }
            String summary = t.members() == 0 ? "members=0" : t.unmetSummary();
            throw new TransitionException(TransitionCode.TESTS_INCOMPLETE, List.of(entity.token(), id, summary,
                    status.planRevId() == null ? "-" : status.planRevId()), details);
        }
        return status;
    }

    /**
     * Records the waiver of a completion once its transition history row is known: at once for a single write, after the history
     * of the batch is written for a batch (the waiver row refers to the history row).
     */
    void recordWaiver(WriteContext ctx, long historyId, HistoryEntity entity, String id, ProjectId project, String toState,
            String reason, Status status) {
        Instant now = clock.instant();
        String by = ctx.author().value();
        TestTally t = status.tally();
        DeliverableTarget kind = DeliverableTarget.of(entity);
        LongConsumer write = realId -> waivers.insert(new TestCompletionWaiverRepository.Waiver(realId,
                project.value(), kind, id, toState, status.milestoneId(), status.planRevId(), t.members(), t.notRun(),
                t.failed(), t.errored(), t.skipped(), t.unstable(), reason, by, now));
        if (ctx.isBatched()) {
            ctx.batch().afterHistory(historyId, write);
        } else {
            write.accept(historyId);
        }
    }
}
