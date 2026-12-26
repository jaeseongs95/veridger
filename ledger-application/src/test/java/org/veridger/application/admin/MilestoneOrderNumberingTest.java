// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.MilestoneEvidenceRepository;
import org.veridger.database.repository.MilestoneEvidenceRepository.Mention;
import org.veridger.database.repository.MilestoneEvidenceRepository.Receipt;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.MilestoneRepository.Placement;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The records the numbering of upgraded milestones reads and the ones it passes over, without a database: answers that did not
 * create a milestone, history rows that name no milestone, and a project numbered meanwhile; a record that cannot be read
 * stops the numbering with INTEGRITY_VIOLATION naming the row.
 */
@VeridgerKind("UNIT")
class MilestoneOrderNumberingTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final MilestoneRepository milestones = mock(MilestoneRepository.class);
    private final MilestoneEvidenceRepository evidence = mock(MilestoneEvidenceRepository.class);
    private final MilestoneOrderNumbering numbering = new MilestoneOrderNumbering(milestones, evidence,
            mock(ProjectPinner.class), new LedgerJson(JsonMapper.builder().build()));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0871")
    @Test
    @DisplayName("MSO-21: the earliest answer that created a milestone counts, in a whole batch too; an answer that did not create it or names no id as text gives no time; a project numbered meanwhile is left alone; rows without a milestone change, with an unknown name, or of a criterion that was not created or is unknown give no time")
    void theRecordsThatGiveATimeAndTheOnesThatDoNot() {
        when(evidence.milestoneReceipts()).thenReturn(List.of(
                receipt("k1", "{\"results\":[{\"milestone_id\":\"m1\",\"created\":true}]}", T0.plusSeconds(50)),
                receipt("k2", "{\"milestone_id\":\"m1\",\"created\":true}", T0.plusSeconds(10)),
                receipt("k3", "{\"milestone_id\":\"m1\",\"created\":true}", T0.plusSeconds(90)),
                receipt("k4", "{\"milestone_id\":\"m2\",\"created\":false}", T0),
                receipt("k5", "[{\"milestone_id\":7,\"created\":true}]", T0)));
        assertThat(numbering.createdByReceipts()).containsExactly(Map.entry("m1", T0.plusSeconds(10)));

        when(milestones.placements("done")).thenReturn(List.of(new Placement("d1", "a", 1), new Placement("d2", "b", 2)));
        assertThat(numbering.number("done", Map.of())).isNull();
        verify(milestones, never()).renumber(anyString(), anyMap());

        when(milestones.placements("p")).thenReturn(List.of(new Placement("m1", "first", 0),
                new Placement("m2", "second", -1), new Placement("m3", "third", -2)));
        when(evidence.creations("p")).thenReturn(Map.of("m3", T0.plusSeconds(30)));
        when(evidence.criterionMilestones("p")).thenReturn(Map.of("C-1", "m2", "C-2", "m-gone"));
        when(evidence.mentions("p")).thenReturn(List.of(
                new Mention(3, "ISSUE", "I-3", "EDIT", "{\"title\":[\"a\",\"b\"]}", T0),
                new Mention(4, "ISSUE", "I-4", "LINK", "{\"milestone\":[null,\"unknown\"]}", T0),
                new Mention(5, "CRITERION", "C-1", "EDIT", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention(6, "CRITERION", "C-2", "CREATE", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention(7, "CRITERION", "C-9", "CREATE", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention(8, "TASK", "T-1", "LINK", "{\"milestone\":[null,\"second\"]}", T0.plusSeconds(60)),
                new Mention(9, "TASK", "T-2", "LINK", "{\"milestone\":[null,\"second\"]}", T0.plusSeconds(20))));

        MilestoneOrderBackfill.Numbered numbered = numbering.number("p", Map.of("m1", T0.plusSeconds(40)));

        // m2 by its earliest link (20), m3 by its creation row (30), m1 by its answer (40)
        assertThat(numbered).isEqualTo(new MilestoneOrderBackfill.Numbered("p", 3, 3, 0));
        verify(milestones).renumber("p", Map.of("m2", 1L, "m3", 2L, "m1", 3L));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7602")
    @ParameterizedTest
    @ValueSource(strings = { "{broken", "[\"a\",\"b\"]", "null", "" })
    @DisplayName("MSO-25: a history row whose changes cannot be read as changes stops the numbering of its project with INTEGRITY_VIOLATION naming the row, and nothing of the project is renumbered: the row is not passed over as one that names no milestone")
    void aDamagedHistoryRowStopsTheNumberingOfItsProject(String damaged) {
        when(milestones.placements("p")).thenReturn(List.of(new Placement("m1", "first", 0),
                new Placement("m2", "second", -1)));
        when(evidence.creations("p")).thenReturn(Map.of("m1", T0.plusSeconds(30)));
        when(evidence.criterionMilestones("p")).thenReturn(Map.of());
        when(evidence.mentions("p")).thenReturn(List.of(
                new Mention(41, "TASK", "T-1", "LINK", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention(42, "ISSUE", "I-1", "CREATE", damaged, T0)));

        assertThatThrownBy(() -> numbering.number("p", Map.of()))
                .isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(failure.args()).singleElement().asString().endsWith("history row 42");
                });
        verify(milestones, never()).renumber(anyString(), anyMap());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7603")
    @Test
    @DisplayName("MSO-26: a stored answer of a batch write that cannot be read stops the run with INTEGRITY_VIOLATION naming the receipt before any project is numbered: the answer is not passed over as one that created no milestone")
    void aDamagedReceiptStopsTheRunBeforeAnyProject() {
        when(evidence.milestoneReceipts()).thenReturn(List.of(
                receipt("k1", "{\"milestone_id\":\"m1\",\"created\":true}", T0),
                receipt("k-damaged", "{\"milestone_id\":\"m2\",\"created\":tr", T0)));
        MilestoneOrderBackfill backfill = new MilestoneOrderBackfill(numbering);
        when(milestones.projectsToNumber()).thenReturn(List.of("p"));

        assertThatThrownBy(backfill::backfill)
                .isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(failure.args()).singleElement().asString().endsWith("request receipt k-damaged of claude:a");
                });
        verify(milestones, never()).placements(any());
        verify(milestones, never()).renumber(anyString(), anyMap());
    }

    private static Receipt receipt(String operationKey, String response, Instant at) {
        return new Receipt("claude:a", operationKey, response, at);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0870")
    @Test
    @DisplayName("MSO-22: a run with nothing to number reads no answer; a project that another run numbered meanwhile is not reported")
    void aProjectNumberedMeanwhileIsNotReported() {
        MilestoneOrderNumbering service = mock(MilestoneOrderNumbering.class);
        MilestoneOrderBackfill backfill = new MilestoneOrderBackfill(service);
        when(service.projectsToNumber()).thenReturn(List.of());
        assertThat(backfill.backfill()).isEmpty();
        verify(service, never()).createdByReceipts();

        MilestoneOrderBackfill.Numbered second = new MilestoneOrderBackfill.Numbered("b", 2, 0, 2);
        when(service.projectsToNumber()).thenReturn(List.of("a", "b"));
        when(service.createdByReceipts()).thenReturn(Map.of());
        when(service.number("a", Map.of())).thenReturn(null);
        when(service.number("b", Map.of())).thenReturn(second);
        assertThat(backfill.backfill()).containsExactly(second);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7604")
    @Test
    @DisplayName("streaming backfill delivers each non-null numbered project in order and skips empty receipt reads")
    void streamingBackfillDeliversInOrder() {
        MilestoneOrderNumbering service = mock(MilestoneOrderNumbering.class);
        MilestoneOrderBackfill backfill = new MilestoneOrderBackfill(service);
        List<MilestoneOrderBackfill.Numbered> streamed = new java.util.ArrayList<>();
        when(service.projectsToNumber()).thenReturn(List.of());
        backfill.backfill(streamed::add);
        assertThat(streamed).isEmpty();
        verify(service, never()).createdByReceipts();

        MilestoneOrderBackfill.Numbered first = new MilestoneOrderBackfill.Numbered("a", 1, 1, 0);
        MilestoneOrderBackfill.Numbered third = new MilestoneOrderBackfill.Numbered("c", 3, 2, 1);
        when(service.projectsToNumber()).thenReturn(List.of("a", "b", "c"));
        when(service.createdByReceipts()).thenReturn(Map.of());
        when(service.number("a", Map.of())).thenReturn(first);
        when(service.number("b", Map.of())).thenReturn(null);
        when(service.number("c", Map.of())).thenReturn(third);
        backfill.backfill(streamed::add);
        assertThat(streamed).containsExactly(first, third);
    }
}
