// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ChoiceLists.MilestoneFilter;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.ListService;
import org.veridger.application.read.Page;

/** The list of specifications offers the priorities of the project to narrow by. */
@VeridgerKind("UNIT")
class SpecPriorityChoiceTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8659")
    @Test
    @DisplayName("the screen of the specifications gives the priorities that the chosen project has")
    void prioritiesOfTheProject() {
        ChoiceLists choices = mock(ChoiceLists.class);
        ListService lists = mock(ListService.class);
        ProjectChoice choice = mock(ProjectChoice.class);
        when(choice.selected()).thenReturn("P1");
        when(choices.project("P1")).thenReturn(choice);
        when(choices.milestoneFilter("P1", null)).thenReturn(new MilestoneFilter(List.of(), true));
        when(lists.specPriorities("P1")).thenReturn(List.of("P1", "urgent"));
        when(lists.specs(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new Page<>(List.of(), false, null, 0L));
        ListScreens screens = new ListScreens(choices, lists, mock(HistoryService.class));

        var screen = screens.specs(new ListScreens.SpecRequest("P1", null, null, null, null, null, 25, null, null),
                DateRange.NONE);

        assertThat(screen.data()).containsEntry("priorities", List.of("P1", "urgent"));
    }
}
