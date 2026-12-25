// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.IssueStatus;

/**
 * SVC-FIX-04 (record_deliverable): no limit of a commit exists since record_fix went; the commit is the deliverable_ref, and
 * deliverable_ref and location are free texts of at most 300 characters. 300 characters are recorded (asserts the
 * longest reference with its history key), 301 are VALIDATION_FAILED at the field and write nothing.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DeliverableTextLimitsServiceTest {

    private static RecordDeliverableCommand command(String issueId, String ref, String location) {
        return new RecordDeliverableCommand(Scenario.uuid(), "issue", issueId, "code_change", ref, Scenario.REASON, location,
                "Deliverable summary", null, null, null, true);
    }

    private static void assertRefusedAt(LedgerException failure, String path) {
        assertThat(failure.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(failure).path()).isEqualTo(path);
        assertThat(Expect.firstIssue(failure).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(Expect.firstIssue(failure).reasonArgs()).containsExactly("300");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8214")
    @Test
    @DisplayName("SVC-FIX-04: a deliverable_ref or a location of 301 characters is VALIDATION_FAILED at its field and writes nothing, and a location of 300 characters is recorded")
    void theTextsOfADeliverableHaveNoLimitBeyond300(Scenario s) {
        SaveResult issue = s.newIssue("limits");
        RecordDeliverableService service = s.bean(RecordDeliverableService.class);
        long history = s.historyCount();

        LedgerException longRef = Expect.failure(() -> service.recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.justRead(command(issue.id(), "r".repeat(301), "repo/e2e")))),
                ValidationCode.VALIDATION_FAILED);
        LedgerException longLocation = Expect.failure(() -> service.recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.justRead(command(issue.id(), Scenario.ref('a'), "l".repeat(301))))),
                ValidationCode.VALIDATION_FAILED);

        assertRefusedAt(longRef, "deliverable_ref");
        assertRefusedAt(longLocation, "location");
        assertThat(s.historyCount()).isEqualTo(history);
        assertThat(s.issue(issue.id()).status()).isEqualTo(IssueStatus.OPEN);

        assertThat(service.recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.justRead(command(issue.id(), Scenario.ref('a'), "l".repeat(300))))).targetState())
                .isEqualTo("RESOLVED");
    }
}
