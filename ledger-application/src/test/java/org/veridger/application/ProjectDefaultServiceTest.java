// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies default (primary) project designation in {@link ProjectService}, {@link CatalogService}, and
 * {@link ChoiceLists}: activation guards, optimistic locking, automatic clearing on deactivation, JSON wire
 * compatibility, and default-first ordering across console screens.
 */
@LedgerServiceTest
class ProjectDefaultServiceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("setDefault designates, switches, clears, rejects inactive/stale/missing projects, and preserves MCP ProjectView JSON shape")
    void setDefaultLifecycleAndGuards(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);

        String p1 = s.projectId();
        String p2 = "def-two";
        projects.add(new ProjectCommand(p2, "D2", "Second Project"), TestOwners.OWNER);
        String p3 = "def-inactive";
        projects.add(new ProjectCommand(p3, "D3", "Inactive Project"), TestOwners.OWNER);
        projects.setActive(new ActiveCommand(p3, false, versionOf(catalog, p3)), TestOwners.OWNER);

        // Initially no default project
        assertThat(choices.defaultProjectId()).isNull();

        // Setting default on inactive project is refused with PROJECT_INACTIVE
        long inactiveVer = versionOf(catalog, p3);
        assertThatThrownBy(() -> projects.setDefault(new DefaultCommand(p3, true, inactiveVer), TestOwners.OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.PROJECT_INACTIVE));

        // Unknown project is refused with NOT_FOUND
        assertThatThrownBy(() -> projects.setDefault(new DefaultCommand("no-such-proj", true, 1L), TestOwners.OWNER))
                .isInstanceOf(LookupException.class)
                .satisfies(ex -> assertThat(((LookupException) ex).code()).isEqualTo(LookupCode.NOT_FOUND));

        // Stale version is refused with CONCURRENT_MODIFICATION
        long v2 = versionOf(catalog, p2);
        assertThatThrownBy(() -> projects.setDefault(new DefaultCommand(p2, true, v2 + 99), TestOwners.OWNER))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> assertThat(((ConflictException) ex).code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        // Designate p2 as default -> version bumps, audit recorded, ChoiceLists puts p2 first and selects p2 by default
        long auditsBefore = s.count("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'", p2);
        projects.setDefault(new DefaultCommand(p2, true, v2), TestOwners.OWNER);
        long v2After = versionOf(catalog, p2);
        assertThat(v2After).isEqualTo(v2 + 1);
        assertThat(s.count("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'", p2))
                .isEqualTo(auditsBefore + 1);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);

        List<ProjectView> ordered = choices.orderedProjects();
        assertThat(ordered.getFirst().id()).isEqualTo(p2);
        assertThat(ordered.getFirst().defaultProject()).isTrue();
        assertThat(ordered.getLast().active()).isFalse();

        // ChoiceLists selects default project when requested is blank, and respects explicit requested project
        ProjectChoice defaultChoice = choices.project(null);
        assertThat(defaultChoice.selected()).isEqualTo(p2);
        ProjectChoice explicitChoice = choices.project(p1);
        assertThat(explicitChoice.selected()).isEqualTo(p1);

        // JSON serialization of ProjectView never exposes internal console-only defaultProject field
        String json = JSON.writeValueAsString(ordered.getFirst());
        assertThat(json).doesNotContain("defaultProject");

        // Idempotent no-op: setting default=true again does not bump version or add audit row
        projects.setDefault(new DefaultCommand(p2, true, v2After), TestOwners.OWNER);
        assertThat(versionOf(catalog, p2)).isEqualTo(v2After);
        assertThat(s.count("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'", p2))
                .isEqualTo(auditsBefore + 1);

        // Switch default from p2 to p1
        long v1 = versionOf(catalog, p1);
        projects.setDefault(new DefaultCommand(p1, true, v1), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p1);

        // Clearing default explicitly
        long v1After = versionOf(catalog, p1);
        projects.setDefault(new DefaultCommand(p1, false, v1After), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        // Idempotent clear when already non-default
        long v1Cleared = versionOf(catalog, p1);
        projects.setDefault(new DefaultCommand(p1, false, v1Cleared), TestOwners.OWNER);
        assertThat(versionOf(catalog, p1)).isEqualTo(v1Cleared);
    }

    @Test
    @DisplayName("Deactivating the default project via setActive or edit automatically clears default_project, and lookup maps resolve names")
    void deactivatingClearsDefaultAndLookupMapsWork(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);
        MilestoneService milestones = s.bean(MilestoneService.class);

        String p1 = s.projectId();
        String p2 = "def-deact";
        projects.add(new ProjectCommand(p2, "DD", "Deactivate Target"), TestOwners.OWNER);
        milestones.add(p2, "v2.0.0", "Release two");

        // Deactivating p2 via setActive clears default pointer
        projects.setDefault(new DefaultCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);
        projects.setActive(new ActiveCommand(p2, false, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();

        // Reactivate p2, make default again, deactivate via edit -> clears default pointer
        projects.setActive(new ActiveCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        projects.setDefault(new DefaultCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);
        projects.edit(new EditCommand(p2, "Deactivate Target", "Deactivate Target", false,
                versionOf(catalog, p2), List.of()), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();

        // Name lookup maps return human-readable project & milestone display names
        Map<String, String> projectNames = choices.projectNamesById();
        assertThat(projectNames).containsEntry(p2, "Deactivate Target").containsKey(p1);
        Map<String, String> milestoneNames = choices.milestoneNamesById(List.of(p2));
        assertThat(milestoneNames.values()).contains("v2.0.0");
    }

    private static long versionOf(CatalogService catalog, String projectId) {
        return catalog.projects(new ProjectsQuery(10, null, projectId, null)).items().getFirst().version();
    }
}
