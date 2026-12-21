// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.history.Change;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;

/**
 * SVC-FIX-05 .. SVC-FIX-16: the rows of the recording of a deliverable of an issue ({@code record_deliverable}: its
 * {@code deliverable_ref}, and the external check {@code check_ref}/{@code check_result}/{@code checked_at}). The
 * cases {@code DLV-04 .. DLV-08} of {@code DeliverableTest} assert the same behaviour under their own ids; the rows are
 * asserted here one by one with all the facts they name.
 */
@LedgerServiceTest
class RecordDeliverableRowsTest {

    private static final String CODE_CHANGE = "code_change";

    private static RecordDeliverableCommand command(String issueId, String ref, @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone) {
        return new RecordDeliverableCommand(Scenario.uuid(), "issue", issueId, CODE_CHANGE, ref, Scenario.REASON,
                "repo/e2e", "Deliverable summary", checkRef, checkResult, checkedAt, markDone);
    }

    private static RecordDeliverableResult record(Scenario s, String actor, RecordDeliverableCommand command) {
        return s.bean(RecordDeliverableService.class).recordDeliverable(actor, s.withEvidence(actor, command));
    }

    private static List<Deliverable> deliverablesOf(Scenario s, String issueId) {
        return s.bean(DeliverableRepository.class).findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE,
                issueId);
    }

    @Test
    @DisplayName("SVC-FIX-05: a second deliverable (another deliverable_ref) by another session on a RESOLVED issue makes that session the owner (EDIT history owner_actor_id [old,new]), the version goes up by one (3), the status stays")
    void fix05_otherSessionRecordsAnotherDeliverable(Scenario s) {
        SaveResult issue = s.resolvedIssue("fixed");
        assertThat(s.issue(issue.id()).version()).isEqualTo(2);

        RecordDeliverableResult second = record(s, Scenario.REVIEWER, command(issue.id(), Scenario.ref('b'), null,
                null, null, null));

        assertThat(second.version()).isEqualTo(3);
        assertThat(second.targetState()).isEqualTo("RESOLVED");
        assertThat(second.ownerActorId()).isEqualTo(Scenario.REVIEWER);
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        HistoryEntry edit = s.historyRow(Objects.requireNonNull(second.transitionHistoryId()));
        assertThat(edit.entity()).isEqualTo(HistoryEntity.ISSUE);
        assertThat(edit.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(s.changes(Objects.requireNonNull(edit.id())).entries()).containsOnly(
                java.util.Map.entry("owner_actor_id", new Change(Scenario.AUTHOR, Scenario.REVIEWER)));
    }

    @Test
    @DisplayName("SVC-FIX-07: the same deliverable_ref with a changed check_result is a DELIVERABLE EDIT with the changes, the version goes to 3, owner and status stay, and no history row of the issue is written for it")
    void fix07_sameDeliverableWithChangedCheck(Scenario s) {
        SaveResult issue = s.newIssue("amend the check");
        String ref = Scenario.ref('a');
        RecordDeliverableResult first = record(s, Scenario.AUTHOR, command(issue.id(), ref, "https://ci.example/1",
                "failed", null, null));
        int issueHistory = s.history(HistoryEntity.ISSUE, issue.id()).size();
        String amender = s.actorWith("deliverable");

        RecordDeliverableResult amended = record(s, amender, command(issue.id(), ref, "https://ci.example/1",
                "passed", null, null));

        assertThat(amended.deliverableId()).isEqualTo(first.deliverableId());
        assertThat(amended.version()).isEqualTo(3);
        assertThat(amended.transitionHistoryId()).isNull();
        HistoryEntry row = s.historyRow(amended.historyId());
        assertThat(row.entity()).isEqualTo(HistoryEntity.DELIVERABLE);
        assertThat(row.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(s.changes(Objects.requireNonNull(row.id())).entries()).containsKey("check_result");
        assertThat(Objects.requireNonNull(s.issue(issue.id()).ownerActorId()).value()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        assertThat(s.history(HistoryEntity.ISSUE, issue.id())).hasSize(issueHistory);
    }

    @Test
    @DisplayName("SVC-FIX-08: the same deliverable_ref with identical check facts is NOTHING_CHANGES and writes nothing")
    void fix08_sameDeliverableWithIdenticalCheck(Scenario s) {
        SaveResult issue = s.newIssue("identical check");
        String ref = Scenario.ref('a');
        record(s, Scenario.AUTHOR, command(issue.id(), ref, "https://ci.example/1", "passed", "2026-11-05T09:00:00Z",
                null));
        String key = HistoryKey.deliverableEntityId("issue", issue.id(), CODE_CHANGE, ref);
        int deliverableHistory = s.history(HistoryEntity.DELIVERABLE, key).size();
        int issueHistory = s.history(HistoryEntity.ISSUE, issue.id()).size();
        String amender = s.actorWith("deliverable");

        Expect.fails(() -> record(s, amender, command(issue.id(), ref, "https://ci.example/1", "passed",
                "2026-11-05T09:00:00Z", null)), TransitionCode.NOTHING_CHANGES);

        assertThat(s.history(HistoryEntity.DELIVERABLE, key)).hasSize(deliverableHistory);
        assertThat(s.history(HistoryEntity.ISSUE, issue.id())).hasSize(issueHistory);
        assertThat(deliverablesOf(s, issue.id())).hasSize(1);
    }

    @Test
    @DisplayName("SVC-FIX-09: a deliverable with mark_done=false on an OPEN issue leaves it OPEN, makes the recorder the owner with an EDIT history, and the version goes up by one")
    void fix09_noMarkKeepsTheIssueOpen(Scenario s) {
        SaveResult issue = s.newIssue("not marked");
        assertThat(s.issue(issue.id()).version()).isEqualTo(1);

        RecordDeliverableResult result = record(s, Scenario.AUTHOR, command(issue.id(), Scenario.ref('a'), null, null,
                null, false));

        assertThat(result.targetState()).isEqualTo("OPEN");
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.OPEN);
        assertThat(Objects.requireNonNull(s.issue(issue.id()).ownerActorId()).value()).isEqualTo(Scenario.AUTHOR);
        assertThat(result.version()).isEqualTo(2);
        assertThat(s.issue(issue.id()).version()).isEqualTo(2);
        HistoryEntry edit = s.historyRow(Objects.requireNonNull(result.transitionHistoryId()));
        assertThat(edit.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(s.changes(Objects.requireNonNull(edit.id())).entries()).containsOnly(
                java.util.Map.entry("owner_actor_id", new Change(null, Scenario.AUTHOR)));
    }

    @Test
    @DisplayName("SVC-FIX-13: a recorded deliverable has a history row of the deliverable with the check URL as its evidence URI, and the deliverable names the author as the one that recorded it")
    void fix13_historyOfTheDeliverable(Scenario s) {
        SaveResult issue = s.newIssue("history of the deliverable");
        String ref = Scenario.ref('a');
        String check = "https://check.example/run/7";

        RecordDeliverableResult result = record(s, Scenario.AUTHOR, command(issue.id(), ref, check, "passed", null,
                null));

        HistoryEntry row = s.historyRow(result.historyId());
        assertThat(row.entity()).isEqualTo(HistoryEntity.DELIVERABLE);
        assertThat(row.entityId()).isEqualTo(HistoryKey.deliverableEntityId("issue", issue.id(), CODE_CHANGE, ref));
        assertThat(row.evidenceUri()).isEqualTo(check);
        assertThat(row.op()).isEqualTo(HistoryOp.CREATE);
        assertThat(row.authorId().value()).isEqualTo(Scenario.AUTHOR);
        Deliverable stored = deliverablesOf(s, issue.id()).getFirst();
        assertThat(stored.recordedBy().value()).isEqualTo(Scenario.AUTHOR);
        assertThat(stored.checkRef()).isEqualTo(check);
    }

    @Test
    @DisplayName("SVC-FIX-14: a deliverable for an unknown issue is NOT_FOUND, and one by a session without the deliverable scope is SESSION_NOT_GRANTED; nothing is written")
    void fix14_unknownTargetAndMissingGrant(Scenario s) {
        SaveResult issue = s.newIssue("granted elsewhere");
        int issueHistory = s.history(HistoryEntity.ISSUE, issue.id()).size();

        Expect.fails(() -> record(s, Scenario.AUTHOR, command(s.issueId(99), Scenario.ref('a'), null, null, null,
                null)), LookupCode.NOT_FOUND);
        Expect.fails(() -> record(s, Scenario.ISSUE_ONLY, command(issue.id(), Scenario.ref('b'), null, null, null,
                null)), TrustCode.SESSION_NOT_GRANTED);
        String nobody = s.actorWithoutGrants();
        Expect.fails(() -> record(s, nobody, command(issue.id(), Scenario.ref('c'), null, null, null, null)),
                TrustCode.SESSION_NOT_GRANTED);

        assertThat(deliverablesOf(s, issue.id())).isEmpty();
        assertThat(s.history(HistoryEntity.ISSUE, issue.id())).hasSize(issueHistory);
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.OPEN);
    }

    @Test
    @DisplayName("SVC-FIX-15: checked_at with +09:00 and with Z store the same UTC instant, one without a zone is VALIDATION_FAILED")
    void fix15_checkedAtIsNormalisedToUtc(Scenario s) {
        SaveResult issue = s.newIssue("zones");
        record(s, Scenario.AUTHOR, command(issue.id(), Scenario.ref('a'), "https://ci.example/a", "passed",
                "2026-11-05T19:00:00+09:00", false));
        record(s, Scenario.AUTHOR, command(issue.id(), Scenario.ref('b'), "https://ci.example/b", "passed",
                "2026-11-05T10:00:00Z", false));

        List<Deliverable> stored = deliverablesOf(s, issue.id());
        assertThat(stored).hasSize(2);
        Instant expected = Instant.parse("2026-11-05T10:00:00Z");
        assertThat(stored).extracting(Deliverable::checkedAt).containsExactly(expected, expected);

        for (String naive : new String[] {"2026-11-05T10:00:00", "2026-11-05T10:00", "2026-11-05"}) {
            Expect.fails(() -> record(s, Scenario.AUTHOR, command(issue.id(), Scenario.ref('c'),
                    "https://ci.example/c", "passed", naive, false)), ValidationCode.VALIDATION_FAILED);
        }
        assertThat(deliverablesOf(s, issue.id())).hasSize(2);
    }

    @Test
    @DisplayName("SVC-FIX-16: a deliverable on a MERGED issue is accepted as before (target state MERGED, status unchanged), and only a VERIFIED issue is refused")
    void fix16_mergedIssueTakesADeliverableAndVerifiedDoesNot(Scenario s) {
        SaveResult source = s.newIssue("merged source");
        SaveResult target = s.newIssue("merge target");
        MergeFixture.merge(s, source.id(), 1, target.id());

        RecordDeliverableResult onMerged = record(s, Scenario.AUTHOR, command(source.id(), Scenario.ref('m'), null,
                null, null, null));

        assertThat(onMerged.targetState()).isEqualTo("MERGED");
        assertThat(s.issue(source.id()).status()).isEqualTo(IssueStatus.MERGED);
        assertThat(deliverablesOf(s, source.id())).hasSize(1);

        SaveResult verified = s.verifiedIssue("verified");
        Expect.fails(() -> record(s, Scenario.AUTHOR, command(verified.id(), Scenario.ref('v'), null, null, null,
                null)), TransitionCode.VERIFIED_ENTITY);
    }
}
