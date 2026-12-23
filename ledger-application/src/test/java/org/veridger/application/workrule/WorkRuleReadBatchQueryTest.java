// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.database.repository.WorkRuleReadRepository.LinkedSetRow;
import org.veridger.database.repository.WorkRuleReadRepository.ProposalRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRevRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Verifies {@link WorkRuleReadService} eliminates N+1 database queries by calling batch repository methods
 * ({@code findRules}, {@code findLatestRuleVers}, {@code latestSetRevs}, {@code linkedProjectCountsOfSets},
 * {@code findSets}, {@code liveAuthorsOfProject}, {@code ackedAuthorsAtRev}, {@code hasLiveScopeOnProject}).
 */
@VeridgerKind("UNIT")
class WorkRuleReadBatchQueryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1416")
    @Test
    @DisplayName("listSharedSets, linkedSetsOfProject, unackedAuthorCount, hasLiveRulePublishGrant, and enrichProposals use constant batch queries")
    void usesBatchQueriesWithoutPerRowLookups() {
        WorkRuleReadRepository read = mock(WorkRuleReadRepository.class);
        WorkRuleEnforcementPolicy policy = mock(WorkRuleEnforcementPolicy.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        LinkRepository links = mock(LinkRepository.class);
        VerificationRepository verifications = mock(VerificationRepository.class);
        GrantStateRepository grants = mock(GrantStateRepository.class);

        WorkRuleReadService service = new WorkRuleReadService(read, policy, projects, links, verifications, grants,
                CLOCK);

        // 1. listSharedSets: empty short-circuit + batch for multiple sets
        when(read.listSharedSets()).thenReturn(List.of());
        assertThat(service.listSharedSets()).isEmpty();

        SetRow s1 = new SetRow("SH1", WorkRuleSetKind.SHARED, null, "Shared 1", false, 1, 1, 0,
                WorkRuleSetState.ACTIVE, 1L);
        SetRow s2 = new SetRow("SH2", WorkRuleSetKind.SHARED, null, "Shared 2", true, 1, 1, 0,
                WorkRuleSetState.ACTIVE, 1L);
        when(read.listSharedSets()).thenReturn(List.of(s1, s2));
        when(read.latestSetRevs(List.of("SH1", "SH2"))).thenReturn(Map.of(
                "SH1", new SetRevRow("SH1", 3L, "sha1", "user:owner", NOW, "r", false)));
        when(read.linkedProjectCountsOfSets(List.of("SH1", "SH2"))).thenReturn(Map.of("SH1", 2));

        List<RuleSetView> sharedViews = service.listSharedSets();
        assertThat(sharedViews).hasSize(2);
        assertThat(sharedViews.get(0).latestRevNo()).isEqualTo(3L);
        assertThat(sharedViews.get(0).linkedProjectCount()).isEqualTo(2);
        assertThat(sharedViews.get(1).latestRevNo()).isNull();
        assertThat(sharedViews.get(1).linkedProjectCount()).isZero();

        // 2. linkedSetsOfProject: empty short-circuit + batch for multiple links
        when(read.linkedSetsOfProject("P1")).thenReturn(List.of());
        assertThat(service.linkedSetsOfProject("P1")).isEmpty();

        when(read.linkedSetsOfProject("P1")).thenReturn(List.of(
                new LinkedSetRow("P1", "SH1", 10),
                new LinkedSetRow("P1", "SH2", 20),
                new LinkedSetRow("P1", "MISSING", 30)));
        when(read.findSets(List.of("SH1", "SH2", "MISSING"))).thenReturn(Map.of("SH1", s1, "SH2", s2));
        when(read.latestSetRevs(List.of("SH1", "SH2", "MISSING"))).thenReturn(Map.of(
                "SH1", new SetRevRow("SH1", 3L, "sha1", "user:owner", NOW, "r", false)));

        List<LinkedSetView> linkedViews = service.linkedSetsOfProject("P1");
        assertThat(linkedViews).hasSize(2);
        assertThat(linkedViews.get(0).latestRevNo()).isEqualTo(3L);
        assertThat(linkedViews.get(1).latestRevNo()).isNull();

        // 3. unackedAuthorCount + hasLiveRulePublishGrant: scoped project queries, zero findAllLive / hasAck
        when(read.findHead("P1")).thenReturn(Optional.of(new HeadRow("P1", 2L, "sha", 1L)));
        when(read.countActiveRulesInProjectRev("P1", 2L)).thenReturn(3);
        when(grants.liveAuthorsOfProject(ProjectId.of("P1"), NOW)).thenReturn(Set.of());
        assertThat(service.unackedAuthorCount("P1")).isZero();

        when(grants.liveAuthorsOfProject(ProjectId.of("P1"), NOW))
                .thenReturn(Set.of("claude:a", "claude:b", "claude:c"));
        when(read.ackedAuthorsAtRev("P1", 2L)).thenReturn(Set.of("claude:a"));
        assertThat(service.unackedAuthorCount("P1")).isEqualTo(2);

        when(grants.hasLiveScopeOnProject(ProjectId.of("P1"), Scope.RULE_PUBLISH, NOW)).thenReturn(true);
        assertThat(service.hasLiveRulePublishGrant("P1")).isTrue();

        // 4. enrichProposals: empty short-circuit + batch lookup for target rules, latest versions, and override targets
        assertThat(service.enrichProposals(List.of())).isEmpty();

        ProposalRow p1 = new ProposalRow("P-RP-1", "P1", "P1SET", WorkRuleDraftAction.CHANGE, "P1SET-R-1", 1L,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, null, "t1", "b1",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);
        ProposalRow p2 = new ProposalRow("P-RP-2", "P1", "P1SET", WorkRuleDraftAction.ADD, null, null,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, "EXT-R-9", "t2", "b2",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);
        ProposalRow p3 = new ProposalRow("P-RP-3", "P1", "P1SET", WorkRuleDraftAction.CHANGE, "P1SET-R-2", 2L,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, "P1SET-R-1", "t3", "b3",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);
        // Boundary proposals: missing target rule, target with no latest ver row, same-set override, missing override target
        ProposalRow p4 = new ProposalRow("P-RP-4", "P1", "P1SET", WorkRuleDraftAction.CHANGE, "P1SET-R-GONE", 1L,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, "EXT-R-GONE", "t4", "b4",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);
        ProposalRow p5 = new ProposalRow("P-RP-5", "P1", "P1SET", WorkRuleDraftAction.CHANGE, "P1SET-R-3", 1L,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, null, "t5", "b5",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);
        ProposalRow p6 = new ProposalRow("P-RP-6", "P1", "P1SET", WorkRuleDraftAction.CHANGE, "P1SET-R-4", 1L,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, null, "t6", "b6",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);
        ProposalRow p7 = new ProposalRow("P-RP-7", "P1", "P1SET", WorkRuleDraftAction.CHANGE, "P1SET-R-5", 1L,
                WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, null, "t7", "b7",
                List.of(WorkRulePhase.GENERAL), "why", WorkRuleProposalState.PENDING, "claude:a", NOW,
                null, null, null, 0L);

        when(read.findRules(Set.of("P1SET-R-1", "P1SET-R-2", "P1SET-R-GONE", "P1SET-R-3", "P1SET-R-4", "P1SET-R-5")))
                .thenReturn(Map.of(
                        "P1SET-R-1", new RuleRow("P1SET-R-1", "P1SET", 2L, WorkRuleSetState.ACTIVE, 1L),
                        "P1SET-R-2", new RuleRow("P1SET-R-2", "P1SET", 2L, WorkRuleSetState.ACTIVE, 1L),
                        "P1SET-R-3", new RuleRow("P1SET-R-3", "P1SET", 1L, WorkRuleSetState.ACTIVE, 1L),
                        "P1SET-R-4", new RuleRow("P1SET-R-4", "P1SET", 1L, WorkRuleSetState.ACTIVE, 1L),
                        "P1SET-R-5", new RuleRow("P1SET-R-5", "P1SET", 1L, WorkRuleSetState.ACTIVE, 1L)));
        when(read.findLatestRuleVers(Set.of("P1SET-R-1", "P1SET-R-2", "P1SET-R-3", "P1SET-R-4", "P1SET-R-5")))
                .thenReturn(Map.of(
                        "P1SET-R-1", new RuleVerRow("P1SET-R-1", "P1SET", 2L, WorkRuleLevel.MUST, WorkRuleRole.ALL,
                                "PROCESS", null, null, "EXT-R-8", 10, List.of(WorkRulePhase.GENERAL), "t", "b", "u", NOW),
                        "P1SET-R-2", new RuleVerRow("P1SET-R-2", "P1SET", 2L, WorkRuleLevel.MUST, WorkRuleRole.ALL,
                                "PROCESS", null, null, null, 20, List.of(WorkRulePhase.GENERAL), "t", "b", "u", NOW),
                        "P1SET-R-4", new RuleVerRow("P1SET-R-4", "P1SET", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL,
                                "PROCESS", null, null, "P1SET-R-1", 30, List.of(WorkRulePhase.GENERAL), "t", "b", "u", NOW),
                        "P1SET-R-5", new RuleVerRow("P1SET-R-5", "P1SET", 1L, WorkRuleLevel.MUST, WorkRuleRole.ALL,
                                "PROCESS", null, null, "EXT-R-GONE", 40, List.of(WorkRulePhase.GENERAL), "t", "b", "u", NOW)));
        when(read.findRules(Set.of("EXT-R-9", "EXT-R-8", "EXT-R-GONE"))).thenReturn(Map.of(
                "EXT-R-8", new RuleRow("EXT-R-8", "SH1", 1L, WorkRuleSetState.ACTIVE, 1L),
                "EXT-R-9", new RuleRow("EXT-R-9", "SH2", 1L, WorkRuleSetState.ACTIVE, 1L)));

        List<ProposalView> enriched = service.enrichProposals(List.of(p1, p2, p3, p4, p5, p6, p7));
        assertThat(enriched).hasSize(7);
        assertThat(enriched.getFirst().stale()).isTrue();
        assertThat(enriched.getFirst().currentVerNo()).isEqualTo(2L);
        assertThat(enriched.getFirst().ownerOnlyOverride()).isTrue();
        assertThat(enriched.get(1).ownerOnlyOverride()).isTrue();
        assertThat(enriched.get(2).stale()).isFalse();
        assertThat(enriched.get(2).ownerOnlyOverride()).isFalse();
        assertThat(enriched.get(3).currentVerNo()).isNull();
        assertThat(enriched.get(3).ownerOnlyOverride()).isFalse();
        assertThat(enriched.get(4).ownerOnlyOverride()).isFalse();
        assertThat(enriched.get(5).ownerOnlyOverride()).isFalse();
        assertThat(enriched.get(6).ownerOnlyOverride()).isFalse();

        // Confirm zero N+1 single-row repository calls were made
        verify(read, never()).findRule(anyString());
        verify(read, never()).findRuleVer(anyString(), anyLong());
        verify(read, never()).latestSetRev(anyString());
        verify(read, never()).linkedProjectsOfSet(anyString());
        verify(read, never()).findSet(anyString());
        verify(read, never()).hasAck(anyString(), anyString(), anyLong());
        verify(grants, never()).findAllLive(any());
    }
}
