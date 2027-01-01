// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.Shown;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies default (primary) project designation in {@link ProjectService}, {@link CatalogService}, and
 * {@link ChoiceLists}: activation guards, optimistic locking, automatic clearing on deactivation, JSON wire
 * compatibility, and default-first ordering across console screens.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ProjectDefaultServiceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One default project exists for the whole database: a test leaves none. */
    @AfterEach
    void clearTheDefaultProject(LedgerAppContext ctx) {
        ctx.txVoid(() -> ctx.bean(DefaultProjectRepository.class).setDefaultProjectId(null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8507")
    @Test
    @DisplayName("setDefault designates, switches, clears, rejects inactive/stale/missing projects, and preserves MCP ProjectView JSON shape")
    void setDefaultLifecycleAndGuards(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);

        String p1 = s.projectId();
        String p2 = "def-two-" + s.code();
        projects.add(ProjectCommand.of(p2, "D2" + s.code(), "Second Project"), TestOwners.OWNER);
        String p3 = "def-inactive-" + s.code();
        projects.add(ProjectCommand.of(p3, "D3" + s.code(), "Inactive Project"), TestOwners.OWNER);
        projects.setActive(new ActiveCommand(p3, false, versionOf(catalog, p3)), TestOwners.OWNER);

        // the default project is one for the whole database: start without one
        s.ctx().txVoid(() -> s.bean(DefaultProjectRepository.class).setDefaultProjectId(null));
        assertThat(choices.defaultProjectId()).isNull();

        // Setting default on inactive project is refused with PROJECT_INACTIVE
        long inactiveVer = versionOf(catalog, p3);
        assertThatThrownBy(() -> projects.setDefault(new DefaultCommand(p3, true, inactiveVer, shown(s)), TestOwners.OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.PROJECT_INACTIVE));

        // Unknown project is refused with NOT_FOUND
        assertThatThrownBy(() -> projects.setDefault(new DefaultCommand("no-such-proj", true, 1L, shown(s)), TestOwners.OWNER))
                .isInstanceOf(LookupException.class)
                .satisfies(ex -> assertThat(((LookupException) ex).code()).isEqualTo(LookupCode.NOT_FOUND));

        // Stale version is refused with CONCURRENT_MODIFICATION
        long v2 = versionOf(catalog, p2);
        assertThatThrownBy(() -> projects.setDefault(new DefaultCommand(p2, true, v2 + 99, shown(s)), TestOwners.OWNER))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> assertThat(((ConflictException) ex).code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));

        // Designate p2 as default -> version bumps, audit recorded, ChoiceLists puts p2 first and selects p2 by default
        long auditsBefore = s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'").param(p2).query(Long.class).single();
        projects.setDefault(new DefaultCommand(p2, true, v2, shown(s)), TestOwners.OWNER);
        long v2After = versionOf(catalog, p2);
        assertThat(v2After).isEqualTo(v2 + 1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'").param(p2).query(Long.class).single())
                .isEqualTo(auditsBefore + 1);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);

        List<ProjectView> ordered = choices.orderedProjects();
        assertThat(ordered.getFirst().id()).isEqualTo(p2);
        assertThat(ordered.getFirst().defaultProject()).isTrue();
        assertThat(ordered.getLast().active()).isFalse();

        // ChoiceLists selects default project when requested is blank, puts default first in dropdown, and respects explicit selection
        ProjectChoice defaultChoice = choices.project(null);
        assertThat(defaultChoice.selected()).isEqualTo(p2);
        assertThat(defaultChoice.projects().getFirst().id()).isEqualTo(p2);
        ProjectChoice explicitChoice = choices.project(p1);
        assertThat(explicitChoice.selected()).isEqualTo(p1);
        assertThat(explicitChoice.projects().getFirst().id()).isEqualTo(p2);

        // JSON serialization of ProjectView never exposes internal console-only defaultProject field
        String json = JSON.writeValueAsString(ordered.getFirst());
        assertThat(json).doesNotContain("defaultProject");

        // Idempotent no-op: setting default=true again does not bump version or add audit row
        projects.setDefault(new DefaultCommand(p2, true, v2After, shown(s)), TestOwners.OWNER);
        assertThat(versionOf(catalog, p2)).isEqualTo(v2After);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'").param(p2).query(Long.class).single())
                .isEqualTo(auditsBefore + 1);

        // Switch default from p2 to p1
        long v1 = versionOf(catalog, p1);
        projects.setDefault(new DefaultCommand(p1, true, v1, shown(s)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p1);

        // Clearing default explicitly
        long v1After = versionOf(catalog, p1);
        projects.setDefault(new DefaultCommand(p1, false, v1After, shown(s)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        // Idempotent clear when already non-default
        long v1Cleared = versionOf(catalog, p1);
        projects.setDefault(new DefaultCommand(p1, false, v1Cleared, shown(s)), TestOwners.OWNER);
        assertThat(versionOf(catalog, p1)).isEqualTo(v1Cleared);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8508")
    @Test
    @DisplayName("Deactivating the default project via setActive or edit automatically clears default_project, and the names of the milestones of several projects, closed ones too, are read in one query")
    void deactivatingClearsDefaultAndLookupMapsWork(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);
        MilestoneService milestones = s.bean(MilestoneService.class);

        String p1 = s.projectId();
        String p2 = "def-deact-" + s.code();
        projects.add(ProjectCommand.of(p2, "DD" + s.code(), "Deactivate Target"), TestOwners.OWNER);
        milestones.add(p2, "v2.0.0", "Release two");

        // Deactivating p2 via setActive clears the underlying default_project row (not merely masked by active=1 join)
        projects.setDefault(new DefaultCommand(p2, true, versionOf(catalog, p2), shown(s)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);
        projects.setActive(new ActiveCommand(p2, false, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        assertThat(rawDefaultProjectId(s)).isEmpty();

        // Reactivating p2 must NOT resurrect it as default; then re-designate and deactivate via edit -> clears row
        projects.setActive(new ActiveCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        assertThat(rawDefaultProjectId(s)).isEmpty();
        projects.setDefault(new DefaultCommand(p2, true, versionOf(catalog, p2), shown(s)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);
        projects.edit(new EditCommand(p2, "Deactivate Target", "Deactivate Target", false,
                versionOf(catalog, p2), List.of()), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        assertThat(rawDefaultProjectId(s)).isEmpty();

        // Reactivating after edit(active=false) also leaves default_project unset
        projects.setActive(new ActiveCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        assertThat(rawDefaultProjectId(s)).isEmpty();

        // Name lookup maps return human-readable project & milestone display names across multiple projects
        milestones.add(p1, "v1.0.0", "Release one");
        Map<String, String> projectNames = choices.projectNamesById();
        assertThat(projectNames).containsEntry(p2, "Deactivate Target").containsKey(p1);
        milestones.changeStatus(p2, s.readMilestone(p2, milestones.list(p2).getFirst().id()), MilestoneStatus.CLOSED, TestOwners.OWNER);
        s.ctx().spy().clear();
        Map<String, String> milestoneNames = choices.milestoneNamesById(List.of(p1, p2, p1));
        assertThat(s.ctx().spy().statements()).filteredOn(sql -> sql.contains("FROM milestone")).hasSize(1);
        assertThat(milestoneNames.values()).containsExactlyInAnyOrder("v1.0.0", "v2.0.0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8509")
    @Test
    @DisplayName("TestScreens and ChoiceLists prefer an active tests-enabled default project over alphabetically earlier projects")
    void testScreensHonorsActiveDefaultProjectFirst(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);
        TestScreens testScreens = s.bean(TestScreens.class);

        String alpha = "aa-alpha-tests-" + s.code();
        String zeta = "zz-zeta-default-" + s.code();
        projects.add(new ProjectCommand(alpha, "AA" + s.code(), "Alpha Tests", "Alpha Tests",
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null))), TestOwners.OWNER);
        projects.add(new ProjectCommand(zeta, "ZZ" + s.code(), "Zeta Default", "Zeta Default",
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null))), TestOwners.OWNER);
        projects.setDefault(new DefaultCommand(zeta, true, versionOf(catalog, zeta), shown(s)), TestOwners.OWNER);
        ProjectChoice choice = choices.project(null);
        assertThat(choice.selected()).isEqualTo(zeta);
        assertThat(choice.projects().getFirst().id()).isEqualTo(zeta);

        var casesScreen = testScreens.cases(new TestScreens.CaseListRequest(null, null, null, null, null, null, false,
                null, 10, null, false));
        assertThat(casesScreen.choice().selected()).isEqualTo(zeta);
        assertThat(casesScreen.choice().projects().getFirst().id()).isEqualTo(zeta);
        assertThat(casesScreen.testsEnabled()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8510")
    @Test
    @DisplayName("Clearing the default of a project while the default moves to another project waits for the move and is refused with CHANGED_SINCE_READ, which leaves the move in place; the project that lost the default is not changed and the trail names no clearing")
    void clearingADefaultThatMovedAwayChangesNothing(Scenario s) throws Exception {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        String left = s.projectId();
        String next = s.otherProject();
        projects.setDefault(new DefaultCommand(left, true, versionOf(catalog, left), shown(s)), TestOwners.OWNER);
        long version = versionOf(catalog, left);
        long nextVersion = versionOf(catalog, next);
        String shown = shown(s);
        HeldTransaction<Boolean> moving = HeldTransaction.start(s.ctx(), () -> {
            projects.setDefault(new DefaultCommand(next, true, nextVersion, shown(s)), TestOwners.OWNER);
            return Boolean.TRUE;
        });
        assertThat(moving.commitBefore(() -> Expect.outcome(
                () -> projects.setDefault(new DefaultCommand(left, false, version, shown), TestOwners.OWNER))))
                .contains(ConflictCode.CHANGED_SINCE_READ);

        assertThat(rawDefaultProjectId(s)).contains(next);
        assertThat(versionOf(catalog, left)).isEqualTo(version);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=false'")
                .param(left).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8511")
    @Test
    @DisplayName("Of setDefault and setActive(false) on one project at the same version, the one that comes second waits for the first and is refused with CONCURRENT_MODIFICATION, so an inactive project is never the default")
    void defaultAndDeactivationOfOneVersionExcludeEachOther(Scenario s) throws Exception {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        String id = "race-def-" + s.code();
        projects.add(ProjectCommand.of(id, "RD" + s.code(), "Race One"), TestOwners.OWNER);

        // 1) the designation first: the project stays active and is the default
        long version = versionOf(catalog, id);
        HeldTransaction<Boolean> designating = HeldTransaction.start(s.ctx(), () -> {
            projects.setDefault(new DefaultCommand(id, true, version, shown(s)), TestOwners.OWNER);
            return Boolean.TRUE;
        });
        assertThat(designating.commitBefore(() -> Expect.outcome(
                () -> projects.setActive(new ActiveCommand(id, false, version), TestOwners.OWNER))))
                .contains(ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(isActive(catalog, id)).isTrue();
        assertThat(rawDefaultProjectId(s)).contains(id);

        // 2) the deactivation first: the project is inactive and there is no default
        projects.setDefault(new DefaultCommand(id, false, versionOf(catalog, id), shown(s)), TestOwners.OWNER);
        long next = versionOf(catalog, id);
        HeldTransaction<Boolean> deactivating = HeldTransaction.start(s.ctx(), () -> {
            projects.setActive(new ActiveCommand(id, false, next), TestOwners.OWNER);
            return Boolean.TRUE;
        });
        assertThat(deactivating.commitBefore(() -> Expect.outcome(
                () -> projects.setDefault(new DefaultCommand(id, true, next, shown(s)), TestOwners.OWNER))))
                .contains(ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(isActive(catalog, id)).isFalse();
        assertThat(rawDefaultProjectId(s)).isEmpty();
    }

    private static boolean isActive(CatalogService catalog, String projectId) {
        return catalog.projects(new ProjectsQuery(10, null, projectId, null)).items().getFirst().active();
    }

    private static String shown(Scenario s) {
        return Shown.of(rawDefaultProjectId(s).orElse(null));
    }

    private static Optional<String> rawDefaultProjectId(Scenario s) {
        return s.ctx().jdbc().sql("SELECT project_id FROM default_project WHERE id = 1")
                .query(String.class).optional();
    }

    private static long versionOf(CatalogService catalog, String projectId) {
        return catalog.projects(new ProjectsQuery(10, null, projectId, null)).items().getFirst().version();
    }
}
