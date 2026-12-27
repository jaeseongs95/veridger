// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.workrule.WorkRuleReadService;
import tools.jackson.databind.json.JsonMapper;

/** What the projects screen reads from the services beside it. */
@VeridgerKind("UNIT")
class AdminServiceDependenciesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7595")
    @Test
    @DisplayName("the projects screen counts the sessions that did not acknowledge the rules of each project")
    void projectScreensUseTheWorkRuleReader() {
        ChoiceLists choices = mock(ChoiceLists.class);
        WorkRuleReadService workRules = mock(WorkRuleReadService.class);
        when(choices.projects()).thenReturn(List.of(new ProjectView("p1", "P1", "One", "One", true, 1L),
                new ProjectView("p2", "P2", "Two", "Two", true, 1L)));
        when(workRules.unackedAuthorCounts()).thenReturn(Map.of("p1", 2));
        ProjectScreens screens = new ProjectScreens(choices, mock(ProjectService.class), mock(ProjectAttributeService.class),
                mock(CommonCodeService.class), JsonMapper.builder().build(), workRules);

        assertThat(screens.page().attributes().get("projectUnackedCounts")).isEqualTo(Map.of("p1", 2, "p2", 0));
        // one read for the page, however many projects it shows
        verify(workRules).unackedAuthorCounts();
        verifyNoMoreInteractions(workRules);
    }
}
