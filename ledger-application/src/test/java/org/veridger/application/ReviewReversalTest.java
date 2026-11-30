// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/**
 * S-0007: a reviewer undoes its own return of reported work, while no worker has changed the record since, without
 * the worker reporting the same result again. The same for an issue, a specification and a task; a criterion restores
 * the reported state (it has the verdict NOT_MET to be undone with MET already).
 */
@LedgerServiceTest
class ReviewReversalTest {

    private static final String EVIDENCE = Scenario.EVIDENCE;

    private static String working(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "OPEN" : "ACTIVE";
    }

    private static String reported(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "RESOLVED" : "COMPLETED";
    }

    /** The record in its reported state at version 2: an issue with a deliverable, the others completed. */
    private SaveResult reported(Scenario s, HistoryEntity kind) {
        SaveResult record = switch (kind) {
            case ISSUE -> s.resolvedIssue("issue");
            case SPEC -> s.newSpec("spec");
            case TASK -> s.newTask("task");
            case CRITERION -> s.newCriterion("1", "milestone", "criterion");
            default -> throw new IllegalArgumentException(kind.name());
        };
        if (kind != HistoryEntity.ISSUE) {
            s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                    s.move(kind.token(), record.id(), 1, "COMPLETED", EVIDENCE)));
        }
        return record;
    }

    private TransitionResult review(Scenario s, String actor, HistoryEntity kind, String id, long version, String to,
            String evidence) {
        return s.bean(ReviewService.class).review(actor,
                s.withEvidence(actor, s.move(kind.token(), id, version, to, evidence)));
    }

    /** The reviewer returns the reported record: version 3. */
    private TransitionResult returned(Scenario s, String reviewer, HistoryEntity kind, String id) {
        TransitionResult result = review(s, reviewer, kind, id, 2, working(kind), EVIDENCE);
        assertThat(result.reviewReturn()).isTrue();
        return result;
    }

    private String state(Scenario s, HistoryEntity kind, String id) {
        return switch (kind) {
            case ISSUE -> s.issue(id).status().name();
            case SPEC -> s.spec(id).status().name();
            case TASK -> s.task(id).state().name();
            case CRITERION -> s.criterion(id).state().name();
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    private Map<String, String> titleChange(Scenario s, HistoryEntity kind) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("title", "changed after the return " + kind.token());
        return fields;
    }

    private void workerEdits(Scenario s, HistoryEntity kind, String id, long version) {
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit(kind.token(), id, version, titleChange(s, kind)));
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0007-01: a reviewer verifies at once what its own return sent back, without a new report")
    void verifiesAtOnce(HistoryEntity kind, Scenario s) {
        SaveResult record = reported(s, kind);
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, kind, record.id());
        assertThat(state(s, kind, record.id())).isEqualTo(working(kind));

        TransitionResult verified = review(s, reviewer, kind, record.id(), 3, "VERIFIED", EVIDENCE);

        assertThat(verified.from()).isEqualTo(working(kind));
        assertThat(verified.to()).isEqualTo("VERIFIED");
        assertThat(verified.version()).isEqualTo(4);
        assertThat(verified.reviewReversal()).isTrue();
        assertThat(verified.reviewReturn()).isNull();
        assertThat(state(s, kind, record.id())).isEqualTo("VERIFIED");
        HistoryEntry row = s.historyRow(verified.historyId());
        assertThat(row.op()).isEqualTo(HistoryOp.TRANSITION);
        assertThat(row.login()).isEqualTo(Channel.REVIEWER.login());
        assertThat(row.fromState()).isEqualTo(working(kind));
        assertThat(row.toState()).isEqualTo("VERIFIED");
        assertThat(row.attachmentId()).isNotNull();
        assertThat(row.involvesVerification()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK", "CRITERION"})
    @DisplayName("SVC-S0007-02: a reviewer restores the reported state, and may verify it afterwards")
    void restoresTheReportedState(HistoryEntity kind, Scenario s) {
        SaveResult record = reported(s, kind);
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, kind, record.id());

        TransitionResult restored = review(s, reviewer, kind, record.id(), 3, reported(kind), EVIDENCE);

        assertThat(restored.from()).isEqualTo(working(kind));
        assertThat(restored.to()).isEqualTo(reported(kind));
        assertThat(restored.reviewReversal()).isTrue();
        assertThat(state(s, kind, record.id())).isEqualTo(reported(kind));
        assertThat(s.historyRow(restored.historyId()).involvesVerification()).isTrue();
        // the reviewer who restored the report did not report it: it stays independent of the work
        String to = kind == HistoryEntity.CRITERION ? "MET" : "VERIFIED";
        assertThat(review(s, reviewer, kind, record.id(), 4, to, EVIDENCE).to()).isEqualTo(to);
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0007-03: the session that did the work cannot undo the return into a verification")
    void theWorkerIsNotIndependent(HistoryEntity kind, Scenario s) {
        SaveResult record = reported(s, kind);
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, kind, record.id());
        s.grant(Scenario.AUTHOR, s.projectId(), "verify");

        Expect.failure(() -> review(s, Scenario.AUTHOR, kind, record.id(), 3, "VERIFIED", EVIDENCE),
                TransitionCode.SAME_SESSION);
        assertThat(state(s, kind, record.id())).isEqualTo(working(kind));
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0007-04: the reversal needs evidence like the return and the verification do")
    void needsEvidence(HistoryEntity kind, Scenario s) {
        SaveResult record = reported(s, kind);
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, kind, record.id());

        Expect.failure(() -> review(s, reviewer, kind, record.id(), 3, "VERIFIED", null),
                TransitionCode.EVIDENCE_REQUIRED);
        Expect.failure(() -> review(s, reviewer, kind, record.id(), 3, reported(kind), null),
                TransitionCode.EVIDENCE_REQUIRED);
        assertThat(state(s, kind, record.id())).isEqualTo(working(kind));
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0007-05: after a change of the worker the return no longer stands and a new report is needed")
    void aWorkerChangeEndsTheReversal(HistoryEntity kind, Scenario s) {
        SaveResult record = reported(s, kind);
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, kind, record.id());
        workerEdits(s, kind, record.id(), 3);

        Expect.failure(() -> review(s, reviewer, kind, record.id(), 4, "VERIFIED", EVIDENCE),
                TransitionCode.TRANSITION_INVALID);
        // restoring the reported state is no reviewer's right any more: it needs the update permission of the record
        Expect.failure(() -> review(s, reviewer, kind, record.id(), 4, reported(kind), EVIDENCE),
                TrustCode.SESSION_NOT_GRANTED);
        assertThat(state(s, kind, record.id())).isEqualTo(working(kind));
    }

    @Test
    @DisplayName("SVC-S0007-06: a deliverable or an observation recorded after the return ends the reversal of an issue")
    void aDeliverableOrACaseEndsTheReversal(Scenario s) {
        SaveResult first = s.resolvedIssue("deliverable");
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, HistoryEntity.ISSUE, first.id());
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordDeliverableCommand(Scenario.uuid(), "issue", first.id(), "code_change", Scenario.ref('b'),
                        Scenario.REASON, "repo/e2e", "more", null, null, null, Boolean.FALSE, null)));
        assertThat(state(s, HistoryEntity.ISSUE, first.id())).isEqualTo("OPEN");
        Expect.failure(() -> review(s, reviewer, HistoryEntity.ISSUE, first.id(), 4, "VERIFIED", EVIDENCE),
                TransitionCode.TRANSITION_INVALID);

        SaveResult second = s.resolvedIssue("case");
        returned(s, reviewer, HistoryEntity.ISSUE, second.id());
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(),
                        second.id(), "seen again", Scenario.REASON, null, null, null, null)));
        Expect.failure(() -> review(s, reviewer, HistoryEntity.ISSUE, second.id(), 3, "VERIFIED", EVIDENCE),
                TransitionCode.TRANSITION_INVALID);
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0007-07: a record that was never returned stays unreachable for a verification from the working state")
    void neverReturnedStaysRefused(HistoryEntity kind, Scenario s) {
        SaveResult record = switch (kind) {
            case ISSUE -> s.newIssue("fresh");
            case SPEC -> s.newSpec("fresh");
            default -> s.newTask("fresh");
        };
        String reviewer = s.actorWith("verify");
        Expect.failure(() -> review(s, reviewer, kind, record.id(), 1, "VERIFIED", EVIDENCE),
                TransitionCode.TRANSITION_INVALID);
        if (kind != HistoryEntity.ISSUE) {
            s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                    s.move(kind.token(), record.id(), 1, "ACTIVE", null)));
            Expect.failure(() -> review(s, reviewer, kind, record.id(), 2, "VERIFIED", EVIDENCE),
                    TransitionCode.TRANSITION_INVALID);
        }
    }

    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("SVC-S0007-08: an author-channel session cannot undo the return, the reviewer channel alone can")
    void theAuthorChannelCannotVerify(HistoryEntity kind, Scenario s) {
        SaveResult record = reported(s, kind);
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, kind, record.id());

        Expect.failure(() -> s.bean(TransitionService.class).transition(reviewer, s.withEvidence(reviewer,
                s.move(kind.token(), record.id(), 3, "VERIFIED", EVIDENCE))), TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN);
        Expect.failure(() -> s.bean(TransitionService.class).transition(reviewer, s.withEvidence(reviewer,
                s.move(kind.token(), record.id(), 3, reported(kind), EVIDENCE))), TrustCode.SESSION_NOT_GRANTED);
    }

    @Test
    @DisplayName("SVC-S0007-09: a correction of a reviewer keeps the reversal open, a correction of the author closes it")
    void corrections(Scenario s) {
        SaveResult record = s.resolvedIssue("corrections");
        String reviewer = s.actorWith("verify");
        TransitionResult returned = returned(s, reviewer, HistoryEntity.ISSUE, record.id());
        s.bean(ReviewService.class).reviewCorrect(reviewer,
                new CorrectCommand(Scenario.uuid(), returned.historyId(), Scenario.REASON));
        long created = s.history(HistoryEntity.ISSUE, record.id()).getFirst().id();
        s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), created,
                Scenario.REASON));

        Expect.failure(() -> review(s, reviewer, HistoryEntity.ISSUE, record.id(), 3, "VERIFIED", EVIDENCE),
                TransitionCode.TRANSITION_INVALID);

        SaveResult other = s.resolvedIssue("reviewer correction only");
        TransitionResult otherReturn = returned(s, reviewer, HistoryEntity.ISSUE, other.id());
        s.bean(ReviewService.class).reviewCorrect(reviewer,
                new CorrectCommand(Scenario.uuid(), otherReturn.historyId(), Scenario.REASON));
        assertThat(review(s, reviewer, HistoryEntity.ISSUE, other.id(), 3, "VERIFIED", EVIDENCE).to())
                .isEqualTo("VERIFIED");
    }

    @Test
    @DisplayName("SVC-S0007-10: the row of a reversal is a review decision: only a reviewer corrects it; the replay answers the same")
    void historyAndReplay(Scenario s) {
        SaveResult record = s.resolvedIssue("history");
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, HistoryEntity.ISSUE, record.id());
        var command = s.withEvidence(reviewer, s.move("issue", record.id(), 3, "RESOLVED", EVIDENCE));
        var reviews = s.bean(ReviewService.class);

        TransitionResult restored = reviews.review(reviewer, command);

        assertThat(reviews.review(reviewer, command)).isEqualTo(restored);
        var correction = new CorrectCommand(Scenario.uuid(), restored.historyId(), Scenario.REASON);
        Expect.failure(() -> s.bean(CorrectService.class).correct(Scenario.AUTHOR, correction),
                TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN);
        assertThat(reviews.reviewCorrect(reviewer, correction).corrects()).isEqualTo(restored.historyId());
    }

    @Test
    @DisplayName("SVC-S0007-11: a second return of the restored record can be undone again; an ordinary reopening is not a return")
    void aSecondReturn(Scenario s) {
        SaveResult record = s.resolvedIssue("again");
        String reviewer = s.actorWith("verify");
        returned(s, reviewer, HistoryEntity.ISSUE, record.id());
        review(s, reviewer, HistoryEntity.ISSUE, record.id(), 3, "RESOLVED", EVIDENCE);
        TransitionResult second = review(s, reviewer, HistoryEntity.ISSUE, record.id(), 4, "OPEN", EVIDENCE);
        assertThat(second.reviewReturn()).isTrue();
        assertThat(review(s, reviewer, HistoryEntity.ISSUE, record.id(), 5, "VERIFIED", EVIDENCE).to())
                .isEqualTo("VERIFIED");

        // the author reopens a resolved issue itself: no reviewer returned it, so nobody may verify it from OPEN
        SaveResult reopened = s.resolvedIssue("reopened by the author");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                s.move("issue", reopened.id(), 2, "OPEN", null));
        Expect.failure(() -> review(s, reviewer, HistoryEntity.ISSUE, reopened.id(), 3, "VERIFIED", EVIDENCE),
                TransitionCode.TRANSITION_INVALID);
    }
}
