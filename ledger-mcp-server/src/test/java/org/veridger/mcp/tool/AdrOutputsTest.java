// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.DetailService;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;

/**
 * ADR-44: the wire records of a decision record without a server: the links of a detail, and the result of a record write
 * among the results of a batch (no batch operation writes a record today; the result type of the application is closed, so
 * the mapping must hold for it).
 */
@VeridgerKind("UNIT")
class AdrOutputsTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6767")
    @Test
    @DisplayName("ADR-44: a detail keeps its links on the wire, and a record write in a batch result is a saved item whose author and login are the batch's")
    void theWireRecordsKeepTheValues() {
        AdrReadService.AdrDetail detail = new AdrReadService.AdrDetail("P-ADR-0001", "p", 1, "T", "ACCEPTED", "c", "d",
                "a", "k", T0, null, List.of(), "claude:a", null, 2, T0, T0, "claude:a",
                List.of(new AdrReadService.LinkView("issue", "P-I-0001", "An issue", "OPEN")),
                List.of(new DetailService.MilestoneRef("m-1", "M1")),
                new AdrReadService.Chain(List.of(new AdrReadService.ChainEntry("P-ADR-0001", "T", "ACCEPTED", T0, 0)),
                        "P-ADR-0001", false), List.of());

        AdrOutputs.Adr wire = AdrOutputs.adr(detail);

        assertThat(wire.links()).containsExactly(new AdrOutputs.Link("issue", "P-I-0001", "An issue", "OPEN"));
        assertThat(wire.milestones()).containsExactly(new ReadOutputs.MilestoneRef("m-1", "M1"));

        WriteResult.AdrResult saved = new WriteResult.AdrResult(WriteStatus.COMMITTED, "adr", "P-ADR-0001", "p", 3,
                "ACCEPTED", List.of(), 41, "claude:a", "ledger_author");
        WriteOutputs.Batched batched = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(saved)));

        assertThat(batched.author()).isEqualTo("claude:a");
        assertThat(batched.login()).isEqualTo("ledger_author");
        assertThat(batched.results()).containsExactly(
                new WriteOutputs.Saved(null, "adr", "P-ADR-0001", 3, 41, null, null, null));
    }
}
