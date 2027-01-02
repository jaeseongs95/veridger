// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.LaterPasses;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * A case that a milestone left unmet does not keep it from being closed once a later milestone that takes no work any more met
 * it.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class LaterMilestonePassTest {

    private static final String EARLIER = "16.1.0";
    private static final String LATER = "18.1.0";
    private static final String CASE = "later::one";

    /** Both milestones, in this order, with the one case linked to each and not run in either. */
    private static void linkToBoth(Scenario s) {
        TestRuns.enable(s, EARLIER);
        TestRuns.attribute(s, "test_gate", "Y");
        s.ensureMilestone(LATER);
        TestRuns.sync(s, EARLIER, CASE);
        TestRuns.sync(s, LATER, CASE);
    }

    private static String id(Scenario s, String milestone) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), milestone).orElseThrow().id();
    }

    private static void close(Scenario s, String milestone) {
        s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(id(s, milestone)), MilestoneStatus.CLOSED,
                TestOwners.OWNER);
    }

    private static long unmet(Scenario s, String milestone) {
        return s.bean(MilestoneService.class).readiness(s.projectId(), true).stream().filter(m -> milestone.equals(m.name()))
                .findFirst().orElseThrow().testsUnmet();
    }

    private static TestReadService.View gaps(Scenario s, String milestone) {
        return s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, milestone, "gaps", null), Set.of());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB03")
    @Test
    @DisplayName("a case that a later closed milestone met is no unmet test of the earlier one: the screens, ledger_projects, "
            + "ledger_stats and ledger_tests agree and the earlier one closes")
    void aLaterClosedPassLetsTheEarlierMilestoneClose(Scenario s) {
        linkToBoth(s);
        TestRuns.publish(s, LATER, "PASS", CASE);
        close(s, LATER);

        assertThat(s.bean(MilestoneService.class).readiness(s.projectId(), true)).filteredOn(m -> EARLIER.equals(m.name()))
                .singleElement().satisfies(m -> {
                    assertThat(m.testsUnmet()).isZero();
                    assertThat(m.testsTotal()).isEqualTo(1);
                    assertThat(m.testsPassed()).as("it passed in the later milestone alone").isZero();
                });
        CatalogService catalog = s.bean(CatalogService.class);
        var project = catalog.projects(new CatalogService.ProjectsQuery(null, null, s.projectId(), null)).items();
        assertThat(catalog.milestonesByProject(project, true).get(s.projectId()))
                .filteredOn(m -> EARLIER.equals(m.name())).singleElement()
                .extracting(CatalogService.MilestoneView::testsUnmet).isEqualTo(0L);
        assertThat(Objects.requireNonNull(s.bean(StatsService.class)
                .stats(StatsService.StatsQuery.of(s.projectId(), null, EARLIER)).readiness()).testsUnmet()).isZero();
        TestReadService.View view = gaps(s, EARLIER);
        assertThat(view.gaps()).isEmpty();
        assertThat(view.metLater()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view.tally()).notRun()).as("what happened in the milestone").isEqualTo(1);

        close(s, EARLIER);
        assertThat(s.bean(MilestoneRepository.class).find(s.projectId(), EARLIER).orElseThrow().status())
                .isEqualTo(MilestoneStatus.CLOSED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB04")
    @Test
    @DisplayName("a pass in a later milestone that is still active does not count for the earlier one")
    void aLaterActivePassDoesNotCount(Scenario s) {
        linkToBoth(s);
        TestRuns.publish(s, LATER, "PASS", CASE);

        assertThat(unmet(s, EARLIER)).isEqualTo(1);
        assertThat(gaps(s, EARLIER).gaps()).hasSize(1);
        Expect.fails(() -> close(s, EARLIER), TransitionCode.MILESTONE_NOT_READY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB05")
    @Test
    @DisplayName("a pass in an earlier closed milestone does not count for a later one")
    void anEarlierPassDoesNotCount(Scenario s) {
        linkToBoth(s);
        TestRuns.publish(s, EARLIER, "PASS", CASE);
        close(s, EARLIER);

        assertThat(unmet(s, LATER)).isEqualTo(1);
        Expect.fails(() -> close(s, LATER), TransitionCode.MILESTONE_NOT_READY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB06")
    @Test
    @DisplayName("a case that the later closed milestone did not meet either keeps the earlier one blocked")
    void aLaterClosedFailureDoesNotCount(Scenario s) {
        linkToBoth(s);
        TestRuns.publish(s, LATER, "FAIL", CASE);
        // the gate would refuse the close of the later milestone
        TestRuns.attribute(s, "test_gate", "N");
        close(s, LATER);
        TestRuns.attribute(s, "test_gate", "Y");

        assertThat(unmet(s, EARLIER)).isEqualTo(1);
        Expect.fails(() -> close(s, EARLIER), TransitionCode.MILESTONE_NOT_READY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB07")
    @Test
    @DisplayName("the later milestones are read for no row without unmet tests, and no case is read without a later milestone "
            + "that takes no work")
    void nothingMoreIsReadWhereNothingCanCount(Scenario s) {
        linkToBoth(s);
        MilestoneRepository milestones = s.bean(MilestoneRepository.class);
        LaterPasses later = s.bean(LaterPasses.class);
        List<MilestoneRepository.Readiness> open = milestones.readiness(s.projectId(), true);
        TestRuns.attribute(s, "test_gate", "N");
        List<MilestoneRepository.Readiness> ungated = milestones.readiness(s.projectId(), true);

        s.ctx().spy().clear();
        s.ctx().tx(() -> later.counted(s.projectId(), ungated));
        assertThat(s.ctx().spy().statements()).isEmpty();
        s.ctx().tx(() -> later.counted(s.projectId(), open));
        assertThat(s.ctx().spy().statements()).as("the milestones of the project alone").hasSize(1);
    }
}
