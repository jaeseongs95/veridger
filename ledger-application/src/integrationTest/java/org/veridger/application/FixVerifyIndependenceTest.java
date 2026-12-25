// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.CodeValue;

/**
 * SVC-FIX-10: the external check of a deliverable is metadata (DLV-07 asserts that a failed, a canceled and no check do not
 * stop an independent reviewer); what stops a verification is who recorded the deliverable, whatever the check says.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class FixVerifyIndependenceTest {

    private static RecordDeliverableCommand deliverable(String issueId, char ref, @Nullable String checkRef,
            @Nullable String checkResult) {
        return new RecordDeliverableCommand(Scenario.uuid(), "issue", issueId, "code_change", Scenario.ref(ref),
                Scenario.REASON, "repo/e2e", "Deliverable summary", checkRef, checkResult,
                checkResult == null ? null : "2026-11-05T09:00:00Z", true);
    }

    private static void record(Scenario s, String actor, RecordDeliverableCommand command) {
        s.bean(RecordDeliverableService.class).recordDeliverable(actor, s.withEvidence(actor, command));
    }

    private static void verify(Scenario s, String actor, String issueId, long version) {
        s.bean(ReviewService.class).review(actor,
                s.withEvidence(actor, s.move("issue", issueId, version, "VERIFIED", Scenario.EVIDENCE)));
    }

    private static @Nullable CheckResult storedCheck(Scenario s, String issueId, char ref) {
        return s.bean(DeliverableRepository.class)
                .findByTargetEntityAndTargetIdAndKindAndDeliverableRefAndLocationKey(DeliverableTarget.ISSUE, issueId,
                        CodeValue.of("code_change"), Scenario.ref(ref), Deliverable.locationKeyOf("repo/e2e"))
                .orElseThrow().checkResult();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8229")
    @ParameterizedTest
    @ValueSource(strings = {"passed", "failed", "cancelled"})
    @DisplayName("SVC-FIX-10: the author of a deliverable cannot verify it (SAME_SESSION) whatever its external check says, and an independent session can")
    void fix10_theAuthorCannotVerifyItsOwnDeliverable(String result, Scenario s) {
        SaveResult issue = s.newIssue("own fix " + result);
        record(s, Scenario.AUTHOR, s.justRead(deliverable(issue.id(), 'a', "chk-1", result)));

        Expect.fails(() -> verify(s, Scenario.AUTHOR, issue.id(), 2), TransitionCode.SAME_SESSION);
        assertThat(s.issue(issue.id()).status()).as("the refused verification changed nothing").isEqualTo(IssueStatus.RESOLVED);

        verify(s, Scenario.REVIEWER, issue.id(), 2);
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.VERIFIED);
        assertThat(Objects.requireNonNull(storedCheck(s, issue.id(), 'a')).token()).as("the check conclusion is kept as it was recorded")
                .isEqualTo(result);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8230")
    @Test
    @DisplayName("SVC-FIX-10: a failed check by the author and a second deliverable by another session without a check are both verifiable by an independent session, and each keeps its own check conclusion")
    void fix10_mixedChecksAreVerifiableByAnIndependentSession(Scenario s) {
        SaveResult issue = s.newIssue("mixed checks");
        record(s, Scenario.AUTHOR, s.justRead(deliverable(issue.id(), 'a', "chk-1", "failed")));
        record(s, Scenario.REVIEWER, s.justRead(deliverable(issue.id(), 'b', null, null)));
        String independent = s.actorWith("verify");

        verify(s, independent, issue.id(), 3);

        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.VERIFIED);
        assertThat(Objects.requireNonNull(storedCheck(s, issue.id(), 'a')).token()).isEqualTo("failed");
        assertThat(storedCheck(s, issue.id(), 'b')).isNull();
    }
}
