// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.VerificationReadService.Detail;
import org.veridger.application.read.VerificationReadService.ItemView;
import org.veridger.application.read.VerificationReadService.TargetView;
import org.veridger.application.tests.RecordEvidence;

/** What one verification record tells about its check items and the test results of its targets. */
@VeridgerKind("UNIT")
class VerificationDetailTest {

    private static final Instant AT = Instant.parse("2026-12-01T09:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7700")
    @Test
    @DisplayName("a verification record counts its check items by outcome: each outcome its own items, an outcome no item has none")
    void countsItemsByOutcome() {
        Detail detail = new Detail("V-1", "P1", "PASS", "method", "env", AT, AT, "cli:alice", List.of(),
                List.of(item(1, "PASS"), item(2, "FAIL"), item(3, "PASS"), item(4, "NA"), item(5, "PASS")), List.of(), null,
                7L);

        assertThat(detail.itemsWithOutcome("PASS")).isEqualTo(3);
        assertThat(detail.itemsWithOutcome("FAIL")).isEqualTo(1);
        assertThat(detail.itemsWithOutcome("NA")).isEqualTo(1);
        assertThat(detail.itemsWithOutcome("SKIP")).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-l1-1")
    @Test
    @DisplayName("a verification record names the targets that had test results when it was made and counts those results")
    void namesTheTargetsWithResults() {
        TargetView first = target("I-1", result("TC-1"), result("TC-2"));
        TargetView none = target("I-2");
        TargetView last = target("I-3", result("TC-3"));

        assertThat(detail(List.of(first, none, last)).targetsWithResults()).containsExactly(first, last);
        assertThat(detail(List.of(first, none, last)).lastResultCount()).isEqualTo(3);
        assertThat(detail(List.of(none)).targetsWithResults()).isEmpty();
        assertThat(detail(List.of(none)).lastResultCount()).isZero();
    }

    private static Detail detail(List<TargetView> targets) {
        return new Detail("V-1", "P1", "PASS", "method", "env", AT, AT, "cli:alice", targets, List.of(), List.of(), null, 7L);
    }

    private static TargetView target(String id, RecordEvidence.LastResult... results) {
        return new TargetView("issue", id, "title", "OPEN", true, List.of(results));
    }

    private static RecordEvidence.LastResult result(String caseId) {
        return new RecordEvidence.LastResult(caseId, "PASS", "TR-1", 1L, null, AT);
    }

    private static ItemView item(int no, String outcome) {
        return new ItemView(no, "what " + no, "how", "expected", "actual", outcome);
    }
}
