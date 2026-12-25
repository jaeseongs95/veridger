// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;

/**
 * SVC-FIX-05 and SVC-FIX-16: a deliverable for an issue that is no longer open ({@code record_deliverable} on a RESOLVED, a MERGED
 * and a VERIFIED issue). What the recording does to an open one is in {@code DeliverableTest}.
 */
@VeridgerKind("INT")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8658")
    @Test
    @DisplayName("SVC-FIX-05: a second deliverable (another deliverable_ref) by another session on a RESOLVED issue leaves the owner who completed it and writes no history row of the issue, the version goes up by one (3), the status stays")
    void fix05_otherSessionRecordsAnotherDeliverable(Scenario s) {
        SaveResult issue = s.resolvedIssue("fixed");
        assertThat(s.issue(issue.id()).version()).isEqualTo(2);
        int issueHistory = s.history(HistoryEntity.ISSUE, issue.id()).size();

        RecordDeliverableResult second = record(s, Scenario.REVIEWER, command(issue.id(), Scenario.ref('b'), null,
                null, null, null));

        assertThat(second.version()).isEqualTo(3);
        assertThat(second.targetState()).isEqualTo("RESOLVED");
        assertThat(second.ownerActorId()).isEqualTo(Scenario.AUTHOR);
        assertThat(Objects.requireNonNull(s.issue(issue.id()).ownerActorId()).value()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        assertThat(second.transitionHistoryId()).isNull();
        assertThat(s.history(HistoryEntity.ISSUE, issue.id())).hasSize(issueHistory);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8665")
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
