// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.TestReadService;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.domain.rule.HistoryEntity;

@VeridgerKind("UNIT")
class RecordCoverageOutputsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8341")
    @Test
    @DisplayName("the coverage that ledger_tests answers counts, per record and per kind, the results left out by a return")
    void theResultsLeftOutByAReturnAreCounted() {
        RecordChecks.Row row = new RecordChecks.Row(HistoryEntity.TASK, "t-1", "title", "OPEN", RecordChecks.Standing.NOT_RUN,
                new RecordChecks.Behind(List.of("A", "B"), List.of(), List.of("A", "B"), List.of(), List.of(), List.of()), null,
                null);
        RecordChecks.Coverage coverage = new RecordChecks.Coverage("p", "m",
                List.of(new RecordChecks.OfKind(HistoryEntity.TASK, List.of(row), Map.of(), List.of())));

        TestOutputs.RecordKind kind = Objects.requireNonNull(TestOutputs.of(new TestReadService.View("coverage", "p", "m", null,
                null, null, null, null, null, null, false, null, null, null, null, null, coverage, 0)).recordCoverage()).getFirst();

        assertThat(kind.returnedResults()).isEqualTo(2);
        assertThat(kind.records()).singleElement().extracting(TestOutputs.RecordRow::returnedResults).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8342")
    @Test
    @DisplayName("view=links of ledger_tests answers the standing of each item and the last result of each case with its commit "
            + "and time")
    void theItemStandingsAndLastResultsAreAnswered() {
        Instant at = Instant.parse("2026-12-27T00:00:00Z");
        TestReadService.LinksRow links = new TestReadService.LinksRow("task", "t-1", "m", List.of(),
                List.of(new TestReadService.ItemRow(1, "Pays", List.of("A"), RecordChecks.ItemStanding.FAILED)),
                List.of(new RecordEvidence.LastResult("A", "FAIL", "r-1", 3, "abc1234", at)));

        TestOutputs.Links answered = Objects.requireNonNull(TestOutputs.of(new TestReadService.View("links", "p", "m", null, null,
                null, null, null, null, null, false, null, links, null, null, null, null, 0)).links());

        assertThat(answered.items()).singleElement().extracting(TestOutputs.Item::standing).isEqualTo("FAILED");
        assertThat(answered.lastResults()).containsExactly(new TestOutputs.CaseLastResult("A", "FAIL", "r-1", 3, "abc1234", at));
    }
}
