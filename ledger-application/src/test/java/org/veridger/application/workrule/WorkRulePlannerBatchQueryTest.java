// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.workrule.WorkRuleModels.ProjectLimitStatus;
import org.veridger.application.workrule.WorkRulePlanner.Limits;
import org.veridger.application.workrule.WorkRulePlanner.PublishPlan;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.DraftRow;
import org.veridger.database.repository.WorkRuleReadRepository.LinkedSetRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRevRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * What {@link WorkRulePlanner} reads for a change of many projects while the work rules are locked: each set once, however many
 * projects have it, and the rules of each project counted from what was read.
 */
@VeridgerKind("UNIT")
class WorkRulePlannerBatchQueryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
    private static final SetRow GLOBAL = shared("GLOBAL", true, WorkRuleSetState.ACTIVE);
    private static final SetRow CHANGED = shared("CHANGED", true, WorkRuleSetState.ACTIVE);

    private final WorkRuleReadRepository read = mock(WorkRuleReadRepository.class);
    private final WorkRulePlanner planner = new WorkRulePlanner(read);

    private static SetRow shared(String code, boolean allProjects, WorkRuleSetState state) {
        return new SetRow(code, WorkRuleSetKind.SHARED, null, code, allProjects, 1, 1, 0, state, 1L);
    }

    private void published(String code, long revNo, int rules) {
        when(read.latestSetRev(code)).thenReturn(Optional.of(
                new SetRevRow(code, revNo, "sha-" + code, "user:owner", NOW, "r", false)));
        when(read.rulesOfSetRev(code, revNo)).thenReturn(IntStream.rangeClosed(1, rules)
                .mapToObj(n -> new RuleVerRow(code + "-R-" + n, code, 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null,
                        null, null, n, List.of(WorkRulePhase.GENERAL), "t", "b", "u", NOW)).toList());
    }

    /** Three projects under two sets of every project; a linked set in the first two and a retired one in the third. */
    @BeforeEach
    void threeProjects() {
        when(read.allProjectIds()).thenReturn(List.of("p1", "p2", "p3"));
        when(read.listAllProjectsSets()).thenReturn(List.of(CHANGED, GLOBAL));
        when(read.linkedSetsOfProjects(List.of("p1", "p2", "p3"))).thenReturn(List.of(new LinkedSetRow("p1", "LINKED", 10),
                new LinkedSetRow("p2", "LINKED", 10), new LinkedSetRow("p3", "RETIRED", 10)));
        when(read.findSets(any())).thenReturn(Map.of("LINKED", shared("LINKED", false, WorkRuleSetState.ACTIVE),
                "RETIRED", shared("RETIRED", false, WorkRuleSetState.RETIRED)));
        published("GLOBAL", 2L, 3);
        published("CHANGED", 1L, 1);
        published("LINKED", 5L, 2);
        published("RETIRED", 4L, 9);
    }

    private void readEachSetOnce() {
        verify(read).listAllProjectsSets();
        verify(read).findSets(any());
        verify(read).linkedSetsOfProjects(any());
        verify(read, never()).linkedSetsOfProject(anyString());
        verify(read).projectSets(any());
        verify(read, never()).findProjectSet(anyString());
        verify(read, never()).findSet(anyString());
        verify(read, times(3)).rulesOfSetRev(anyString(), anyLong());
        verify(read).rulesOfSetRev("GLOBAL", 2L);
        verify(read).rulesOfSetRev("CHANGED", 1L);
        verify(read).rulesOfSetRev("LINKED", 5L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8044")
    @Test
    @DisplayName("the plan of a publication for every project reads each set once and counts the rules of each project")
    void aPublicationReadsEachSetOnce() {
        DraftRow added = new DraftRow("CHANGED-R-2", "CHANGED", null, WorkRuleDraftAction.ADD, WorkRuleLevel.MUST, WorkRuleRole.ALL,
                "PROCESS", null, null, null, 20, "t", "b", List.of(WorkRulePhase.GENERAL), null, null, 1L);

        PublishPlan plan = planner.planPublish(CHANGED, List.of(added), false);

        assertThat(plan.limits().statuses()).extracting(ProjectLimitStatus::projectId, ProjectLimitStatus::totalRules)
                .containsExactly(tuple("p1", 7), tuple("p2", 7), tuple("p3", 5));
        readEachSetOnce();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8045")
    @Test
    @DisplayName("a set that is made one of every project is in each project once, also in one that it was linked to, "
            + "and each set is read once")
    void aToggleReadsEachSetOnce() {
        Limits limits = planner.limitsOf(read.allProjectIds(), planner.globalSetsAfter("LINKED", true), true, new HashMap<>());

        assertThat(limits.statuses()).extracting(ProjectLimitStatus::projectId, ProjectLimitStatus::totalRules)
                .containsExactly(tuple("p1", 6), tuple("p2", 6), tuple("p3", 6));
        assertThat(limits.exceeded()).isEmpty();
        assertThat(limits.maxObservedBytes()).isEqualTo(limits.statuses().getFirst().canonicalBytes());
        readEachSetOnce();
    }
}
