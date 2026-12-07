// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.MilestoneEvidenceRepository;
import org.veridger.database.repository.MilestoneEvidenceRepository.Mention;
import org.veridger.database.repository.MilestoneEvidenceRepository.Receipt;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.MilestoneRepository.Placement;
import tools.jackson.databind.json.JsonMapper;

/**
 * The records the numbering of upgraded milestones reads and the ones it passes over, without a database: answers that did not
 * create a milestone or cannot be read, history rows that name no milestone, and a project numbered meanwhile.
 */
class MilestoneOrderNumberingTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final MilestoneRepository milestones = mock(MilestoneRepository.class);
    private final MilestoneEvidenceRepository evidence = mock(MilestoneEvidenceRepository.class);
    private final MilestoneOrderNumbering numbering = new MilestoneOrderNumbering(milestones, evidence,
            mock(ProjectPinner.class), new LedgerJson(JsonMapper.builder().build()));

    @Test
    @DisplayName("MSO-21: the earliest answer that created a milestone counts, in a whole batch too; an answer that did not create it, one without a body and one that is not JSON give no time; a project numbered meanwhile is left alone; rows without changes, with unreadable changes, without a milestone change, with an unknown name, or of a criterion that was not created or is unknown give no time")
    void theRecordsThatGiveATimeAndTheOnesThatDoNot() {
        when(evidence.milestoneReceipts()).thenReturn(List.of(
                new Receipt("{\"results\":[{\"milestone_id\":\"m1\",\"created\":true}]}", T0.plusSeconds(50)),
                new Receipt("{\"milestone_id\":\"m1\",\"created\":true}", T0.plusSeconds(10)),
                new Receipt("{\"milestone_id\":\"m1\",\"created\":true}", T0.plusSeconds(90)),
                new Receipt("{\"milestone_id\":\"m2\",\"created\":false}", T0),
                new Receipt("[{\"milestone_id\":7,\"created\":true}]", T0),
                new Receipt(null, T0),
                new Receipt("{not json", T0)));
        assertThat(numbering.createdByReceipts()).containsExactly(Map.entry("m1", T0.plusSeconds(10)));

        when(milestones.placements("done")).thenReturn(List.of(new Placement("d1", "a", 1), new Placement("d2", "b", 2)));
        assertThat(numbering.number("done", Map.of())).isNull();
        verify(milestones, never()).renumber(anyString(), anyMap());

        when(milestones.placements("p")).thenReturn(List.of(new Placement("m1", "first", 0),
                new Placement("m2", "second", -1), new Placement("m3", "third", -2)));
        when(evidence.creations("p")).thenReturn(Map.of("m3", T0.plusSeconds(30)));
        when(evidence.criterionMilestones("p")).thenReturn(Map.of("C-1", "m2", "C-2", "m-gone"));
        when(evidence.mentions("p")).thenReturn(List.of(
                new Mention("ISSUE", "I-1", "CREATE", null, T0),
                new Mention("ISSUE", "I-2", "CREATE", "{broken", T0),
                new Mention("ISSUE", "I-3", "EDIT", "{\"title\":[\"a\",\"b\"]}", T0),
                new Mention("ISSUE", "I-4", "LINK", "{\"milestone\":[null,\"unknown\"]}", T0),
                new Mention("CRITERION", "C-1", "EDIT", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention("CRITERION", "C-2", "CREATE", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention("CRITERION", "C-9", "CREATE", "{\"milestone\":[null,\"second\"]}", T0),
                new Mention("TASK", "T-1", "LINK", "{\"milestone\":[null,\"second\"]}", T0.plusSeconds(60)),
                new Mention("TASK", "T-2", "LINK", "{\"milestone\":[null,\"second\"]}", T0.plusSeconds(20))));

        MilestoneOrderBackfill.Numbered numbered = numbering.number("p", Map.of("m1", T0.plusSeconds(40)));

        // m2 by its earliest link (20), m3 by its creation row (30), m1 by its answer (40)
        assertThat(numbered).isEqualTo(new MilestoneOrderBackfill.Numbered("p", 3, 3, 0));
        verify(milestones).renumber("p", Map.of("m2", 1L, "m3", 2L, "m1", 3L));
    }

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
}
