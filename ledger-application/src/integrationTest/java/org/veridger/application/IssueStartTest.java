// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.AttentionService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.ReviewWorkRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.ReviewWork;

/** The state ACTIVE of an issue: the work on it has started and nobody has reported it as resolved. */
@VeridgerKind("INT")
@LedgerServiceTest
class IssueStartTest {

    private static void move(Scenario s, String actor, String issueId, long version, String to) {
        s.bean(TransitionService.class).transition(actor, s.move("issue", issueId, version, to, null));
    }

    private static void review(Scenario s, String actor, String issueId, long version, String to) {
        s.bean(ReviewService.class).review(actor,
                s.withEvidence(actor, s.move("issue", issueId, version, to, Scenario.EVIDENCE)));
    }

    /** Records a deliverable of the issue that also reports it as resolved. */
    private static void resolve(Scenario s, String issueId, char ref) {
        RecordDeliverableCommand command = new RecordDeliverableCommand(Scenario.uuid(), "issue", issueId, "code_change",
                Scenario.ref(ref), Scenario.REASON, "repo/e2e", "Deliverable summary", null, null, null, true);
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.justRead(command)));
    }

    private static @Nullable HistoryEntry moveTo(Scenario s, String issueId, IssueStatus to) {
        return s.history(HistoryEntity.ISSUE, issueId).stream().filter(row -> to.name().equals(row.toState()))
                .reduce((first, last) -> last).orElse(null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10676")
    @Test
    @DisplayName("an OPEN issue is started with its author and time in the history, counts as open for attention, and is resolved by the "
            + "deliverable that reports it")
    void anIssueIsStartedAndResolved(Scenario s) {
        SaveResult issue = s.newIssue("started");

        move(s, Scenario.AUTHOR, issue.id(), 1, "ACTIVE");

        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.ACTIVE);
        HistoryEntry started = moveTo(s, issue.id(), IssueStatus.ACTIVE);
        assertThat(started).isNotNull().satisfies(row -> {
            assertThat(row.fromState()).isEqualTo("OPEN");
            assertThat(row.authorId().value()).isEqualTo(Scenario.AUTHOR);
            assertThat(row.at()).isNotNull();
        });
        assertThat(s.bean(AttentionService.class)
                .attention(new AttentionService.AttentionQuery(s.projectId(), "OPEN_NO_OWNER", null, 100, null)).items())
                .extracting(AttentionService.Item::id).contains(issue.id());

        resolve(s, issue.id(), 'a');

        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        assertThat(moveTo(s, issue.id(), IssueStatus.RESOLVED)).isNotNull()
                .extracting(HistoryEntry::fromState).isEqualTo("ACTIVE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10677")
    @Test
    @DisplayName("the session that started an issue took part in its work and cannot verify it")
    void theSessionThatStartedCannotVerify(Scenario s) {
        SaveResult issue = s.newIssue("started by another");
        String starter = s.actorWith("issue", "verify");
        move(s, starter, issue.id(), 1, "ACTIVE");
        resolve(s, issue.id(), 'a');

        Expect.fails(() -> review(s, starter, issue.id(), 3, "VERIFIED"), TransitionCode.SAME_SESSION);

        review(s, s.actorWith("verify"), issue.id(), 3, "VERIFIED");
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.VERIFIED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10678")
    @Test
    @DisplayName("a reviewer returns resolved work to OPEN and not to ACTIVE; the started rework stays in the returned work and the "
            + "return can no longer be undone")
    void aReturnGoesToOpen(Scenario s) {
        SaveResult issue = s.newIssue("returned");
        resolve(s, issue.id(), 'a');
        String reviewer = s.actorWith("issue", "verify");
        ConsoleTransitionService console = s.bean(ConsoleTransitionService.class);

        Expect.fails(() -> review(s, reviewer, issue.id(), 2, "ACTIVE"), TransitionCode.TRANSITION_INVALID);
        assertThat(console.choicesForLoaded("issue", issue.id(), "RESOLVED", 2, true).targets()).doesNotContain("ACTIVE");

        review(s, reviewer, issue.id(), 2, "OPEN");
        assertThat(console.choicesForLoaded("issue", issue.id(), "OPEN", 3, true).targets()).contains("ACTIVE");
        move(s, Scenario.AUTHOR, issue.id(), 3, "ACTIVE");

        assertThat(s.bean(ReviewWorkRepository.class)
                .page(ReviewWork.RETURNED, s.projectId(), ReviewWorkRepository.Search.NONE, 0L, 10).rows())
                .extracting(ReviewWorkRepository.Item::id).contains(issue.id());
        Expect.fails(() -> review(s, reviewer, issue.id(), 4, "VERIFIED"), TransitionCode.TRANSITION_INVALID);
    }
}
