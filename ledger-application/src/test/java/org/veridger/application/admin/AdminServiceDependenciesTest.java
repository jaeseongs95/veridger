// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.ConsoleMilestoneHistory;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import tools.jackson.databind.json.JsonMapper;

/**
 * The console services take every collaborator they use: a missing one fails when the service is made, never as a part of the
 * screen or a check that is skipped later.
 */
class AdminServiceDependenciesTest {

    @Test
    @DisplayName("the code service refuses a missing project attribute repository, which counts the projects a change affects")
    void commonCodeServiceNeedsTheAttributeRepository() {
        assertThatThrownBy(() -> new CommonCodeService(mock(CommonCodeRepository.class), mock(CodeRevisionRepository.class),
                mock(OwnerAuditWriter.class), mock(LinkRepository.class), null))
                .isInstanceOf(NullPointerException.class).hasMessage("projectAttrs");
    }

    @Test
    @DisplayName("the access screen refuses a missing preset service")
    void grantScreensNeedThePresetService() {
        assertThatThrownBy(() -> new GrantScreens(mock(GrantService.class), mock(SessionAliasService.class),
                mock(ChoiceLists.class), mock(PageSessions.class), null))
                .isInstanceOf(NullPointerException.class).hasMessage("presets");
    }

    @Test
    @DisplayName("the milestone screen refuses a missing work rule reader, which lists the rules to check before a release")
    void milestoneScreensNeedTheWorkRuleReader() {
        assertThatThrownBy(() -> new MilestoneScreens(mock(ChoiceLists.class), mock(MilestoneService.class),
                mock(ProjectAttributeService.class), mock(TestStandings.class), null))
                .isInstanceOf(NullPointerException.class).hasMessage("workRules");
    }

    @Test
    @DisplayName("the projects screen refuses a missing work rule reader and counts the sessions that did not acknowledge "
            + "the rules of each project")
    void projectScreensNeedAndUseTheWorkRuleReader() {
        assertThatThrownBy(() -> new ProjectScreens(mock(ChoiceLists.class), mock(ProjectService.class),
                mock(ProjectAttributeService.class), mock(CommonCodeService.class), JsonMapper.builder().build(), null))
                .isInstanceOf(NullPointerException.class).hasMessage("workRules");

        ChoiceLists choices = mock(ChoiceLists.class);
        WorkRuleReadService workRules = mock(WorkRuleReadService.class);
        when(choices.projects()).thenReturn(List.of(new ProjectView("p1", "P1", "One", "One", true, 1L)));
        when(workRules.unackedAuthorCount("p1")).thenReturn(2);
        ProjectScreens screens = new ProjectScreens(choices, mock(ProjectService.class), mock(ProjectAttributeService.class),
                mock(CommonCodeService.class), JsonMapper.builder().build(), workRules);

        assertThat(screens.page().attributes().get("projectUnackedCounts")).isEqualTo(Map.of("p1", 2));
        verify(workRules).unackedAuthorCount("p1");
    }

    @Test
    @DisplayName("the project service refuses a missing default project repository")
    void projectServiceNeedsTheDefaultProjectRepository() {
        assertThatThrownBy(() -> new ProjectService(mock(ProjectRepository.class), mock(ProjectPinner.class),
                mock(OwnerAuditWriter.class), mock(VerificationRepository.class), mock(ProjectAttributeService.class),
                mock(WorkRuleEnforcementPolicy.class), mock(WorkRuleSetService.class), null))
                .isInstanceOf(NullPointerException.class).hasMessage("defaultProject");
    }

    @Test
    @DisplayName("the milestone service refuses a missing test run repository, which holds the summary row of a milestone")
    void milestoneServiceNeedsTheTestRunRepository() {
        assertThatThrownBy(() -> new MilestoneService(mock(ProjectPinner.class), mock(MilestoneRepository.class),
                mock(EntityLookupRepository.class), mock(SaveService.class), mock(OwnerAuditWriter.class),
                mock(ConsoleMilestoneHistory.class), null))
                .isInstanceOf(NullPointerException.class).hasMessage("testRuns");
    }
}
