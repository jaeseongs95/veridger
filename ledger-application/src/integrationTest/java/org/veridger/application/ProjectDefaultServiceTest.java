// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.ConsoleMilestoneHistory;
import org.veridger.application.write.ReopenedMilestones;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8507")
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
        long auditsBefore = s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'").param(p2).query(Long.class).single();
        projects.setDefault(new DefaultCommand(p2, true, v2), TestOwners.OWNER);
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
        projects.setDefault(new DefaultCommand(p2, true, v2After), TestOwners.OWNER);
        assertThat(versionOf(catalog, p2)).isEqualTo(v2After);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail = 'default=true'").param(p2).query(Long.class).single())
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8508")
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

        // Deactivating p2 via setActive clears the underlying default_project row (not merely masked by active=1 join)
        projects.setDefault(new DefaultCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isEqualTo(p2);
        projects.setActive(new ActiveCommand(p2, false, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        assertThat(rawDefaultProjectId(s)).isEmpty();

        // Reactivating p2 must NOT resurrect it as default; then re-designate and deactivate via edit -> clears row
        projects.setActive(new ActiveCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
        assertThat(choices.defaultProjectId()).isNull();
        assertThat(rawDefaultProjectId(s)).isEmpty();
        projects.setDefault(new DefaultCommand(p2, true, versionOf(catalog, p2)), TestOwners.OWNER);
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
        Map<String, String> milestoneNames = choices.milestoneNamesById(List.of(p1, p2));
        assertThat(milestoneNames.values()).contains("v1.0.0", "v2.0.0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8509")
    @Test
    @DisplayName("TestScreens and ChoiceLists prefer an active tests-enabled default project over alphabetically earlier projects")
    void testScreensHonorsActiveDefaultProjectFirst(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);
        TestScreens testScreens = s.bean(TestScreens.class);

        String alpha = "aa-alpha-tests";
        String zeta = "zz-zeta-default";
        projects.add(new ProjectCommand(alpha, "AA", "Alpha Tests", "Alpha Tests",
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null))), TestOwners.OWNER);
        projects.add(new ProjectCommand(zeta, "ZZ", "Zeta Default", "Zeta Default",
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null))), TestOwners.OWNER);
        projects.setDefault(new DefaultCommand(zeta, true, versionOf(catalog, zeta)), TestOwners.OWNER);
        try {
            ProjectChoice choice = choices.project(null);
            assertThat(choice.selected()).isEqualTo(zeta);
            assertThat(choice.projects().getFirst().id()).isEqualTo(zeta);

            var casesScreen = testScreens.cases(new TestScreens.CaseListRequest(null, null, null, null, null, null, false,
                    null, 10, null));
            assertThat(casesScreen.choice().selected()).isEqualTo(zeta);
            assertThat(casesScreen.choice().projects().getFirst().id()).isEqualTo(zeta);
            assertThat(casesScreen.testsEnabled()).isTrue();
        } finally {
            projects.setDefault(new DefaultCommand(zeta, false, versionOf(catalog, zeta)), TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8510")
    @Test
    @DisplayName("setDefault treats 0-row clearIfMatches as an honest no-op, and milestoneNamesById is batched")
    void setDefaultGuardsAndBatchedMilestoneLookup() {
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        OwnerAuditWriter audit = mock(OwnerAuditWriter.class);

        // Concurrent clear where clearIfMatches returns false leaves project version and audit untouched
        DefaultProjectRepository defaultRepo = mock(DefaultProjectRepository.class);
        ProjectService configured = new ProjectService(projectRepo, mock(ProjectPinner.class), audit,
                mock(VerificationRepository.class), mock(ProjectAttributeService.class),
                mock(WorkRuleEnforcementPolicy.class), mock(WorkRuleSetService.class), defaultRepo);
        ProjectId pid = ProjectId.of("p1");
        Project activeP1 = new Project(pid, ProjectCode.of("P1"), "Title", "Name", 0, 0, 0, 1, 3L, AuthorId.OWNER);
        when(projectRepo.findById(pid)).thenReturn(Optional.of(activeP1));
        when(defaultRepo.findDefaultProjectId()).thenReturn(Optional.of("p1"));
        when(projectRepo.pinVersion(pid, 3L)).thenReturn(true);
        when(defaultRepo.clearIfMatches("p1")).thenReturn(false);

        configured.setDefault(new DefaultCommand("p1", false, 3L), TestOwners.OWNER);
        verify(projectRepo).pinVersion(pid, 3L);
        verify(defaultRepo).clearIfMatches("p1");
        verify(projectRepo, never()).touch(any(), anyLong());
        verify(audit, never()).record(any(), any(), any(), any());

        // ChoiceLists.milestoneNamesById executes one batched repository call across multiple projects
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        when(milestoneRepo.list(anyCollection(), eq(true))).thenReturn(List.of(
                new MilestoneRepository.Entry("p1", "m1", "v1.0", null, MilestoneStatus.ACTIVE, 1L),
                new MilestoneRepository.Entry("p2", "m2", "v2.0", null, MilestoneStatus.CLOSED, 1L),
                new MilestoneRepository.Entry("p3", "m3", "v3.0", null, MilestoneStatus.ARCHIVED, 1L)));
        MilestoneService msService = new MilestoneService(mock(ProjectPinner.class), milestoneRepo,
                mock(EntityLookupRepository.class), mock(SaveService.class), audit, mock(ConsoleMilestoneHistory.class),
                mock(org.veridger.database.repository.TestRunRepository.class), mock(ReopenedMilestones.class));
        ChoiceLists batchChoices = new ChoiceLists(mock(CatalogService.class), msService);

        Map<String, String> resolved = batchChoices.milestoneNamesById(List.of("p1", "p2", "p3", "p1"));
        assertThat(resolved).containsExactlyInAnyOrderEntriesOf(Map.of("m1", "v1.0", "m2", "v2.0", "m3", "v3.0"));
        verify(milestoneRepo, times(1)).list(anyCollection(), eq(true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8511")
    @Test
    @DisplayName("Concurrent setDefault vs setActive and concurrent default switches never deadlock or leave an inactive default")
    void concurrentDefaultAndDeactivationNeverDeadlock(Scenario s) throws Exception {
        ProjectService projects = s.bean(ProjectService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);

        String p1 = "race-def-1";
        String p2 = "race-def-2";
        projects.add(new ProjectCommand(p1, "RD1", "Race One"), TestOwners.OWNER);
        projects.add(new ProjectCommand(p2, "RD2", "Race Two"), TestOwners.OWNER);

        // 1) setDefault(p1, true) vs setActive(p1, false)
        long v1 = versionOf(catalog, p1);
        CyclicBarrier b1 = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<String> defTask = pool.submit(() -> {
                b1.await();
                try {
                    projects.setDefault(new DefaultCommand(p1, true, v1), TestOwners.OWNER);
                    return "OK";
                } catch (ConflictException | ValidationException ex) {
                    return ex.getClass().getSimpleName();
                }
            });
            Future<String> deactTask = pool.submit(() -> {
                b1.await();
                try {
                    projects.setActive(new ActiveCommand(p1, false, v1), TestOwners.OWNER);
                    return "OK";
                } catch (ConflictException ex) {
                    return ex.getClass().getSimpleName();
                }
            });
            List<String> outcomes = List.of(defTask.get(), deactTask.get());
            assertThat(outcomes).contains("OK");
            boolean p1Active = catalog.projects(new ProjectsQuery(10, null, p1, null)).items().getFirst().active();
            if (!p1Active) {
                assertThat(rawDefaultProjectId(s)).isEmpty();
                assertThat(choices.defaultProjectId()).isNull();
            }
        }

        // Reactivate p1 if needed, then race setDefault(p1, true) vs setDefault(p2, true)
        if (!catalog.projects(new ProjectsQuery(10, null, p1, null)).items().getFirst().active()) {
            projects.setActive(new ActiveCommand(p1, true, versionOf(catalog, p1)), TestOwners.OWNER);
        }
        long v1Fresh = versionOf(catalog, p1);
        long v2Fresh = versionOf(catalog, p2);
        CyclicBarrier b2 = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> {
                b2.await();
                projects.setDefault(new DefaultCommand(p1, true, v1Fresh), TestOwners.OWNER);
                return Boolean.TRUE;
            }));
            futures.add(pool.submit(() -> {
                b2.await();
                projects.setDefault(new DefaultCommand(p2, true, v2Fresh), TestOwners.OWNER);
                return Boolean.TRUE;
            }));
            for (Future<Boolean> f : futures) {
                f.get();
            }
            String winner = Objects.requireNonNull(choices.defaultProjectId());
            assertThat(winner).isIn(p1, p2);
            projects.setDefault(new DefaultCommand(winner, false, versionOf(catalog, winner)), TestOwners.OWNER);
        }
    }

    private static Optional<String> rawDefaultProjectId(Scenario s) {
        return s.ctx().jdbc().sql("SELECT project_id FROM default_project WHERE id = 1")
                .query(String.class).optional();
    }

    private static long versionOf(CatalogService catalog, String projectId) {
        return catalog.projects(new ProjectsQuery(10, null, projectId, null)).items().getFirst().version();
    }
}
