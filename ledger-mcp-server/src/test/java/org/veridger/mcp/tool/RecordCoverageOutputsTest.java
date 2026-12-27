// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.TestReadService;
import org.veridger.application.tests.RecordChecks;
import org.veridger.domain.rule.HistoryEntity;

@VeridgerKind("UNIT")
class RecordCoverageOutputsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d23-4")
    @Test
    @DisplayName("the coverage that ledger_tests answers counts, per record and per kind, the results left out by a return")
    void theResultsLeftOutByAReturnAreCounted() {
        RecordChecks.Row row = new RecordChecks.Row(HistoryEntity.TASK, "t-1", "title", "OPEN", RecordChecks.Standing.NOT_RUN,
                new RecordChecks.Behind(List.of("A", "B"), List.of(), List.of("A", "B"), List.of(), List.of(), List.of()), null,
                null);
        RecordChecks.Coverage coverage = new RecordChecks.Coverage("p", "m",
                List.of(new RecordChecks.OfKind(HistoryEntity.TASK, List.of(row), Map.of(), List.of())));

        TestOutputs.RecordKind kind = TestOutputs.of(new TestReadService.View("coverage", "p", "m", null, null, null, null, null,
                null, null, false, null, null, null, null, null, coverage)).recordCoverage().getFirst();

        assertThat(kind.returnedResults()).isEqualTo(2);
        assertThat(kind.records()).singleElement().extracting(TestOutputs.RecordRow::returnedResults).isEqualTo(2);
    }
}
