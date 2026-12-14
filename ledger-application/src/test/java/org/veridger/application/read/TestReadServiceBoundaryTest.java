// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.veridger.application.read.TestReadService.Query;
import org.veridger.application.read.TestReadService.View;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestMilestones;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPlanChange;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.ProjectId;

class TestReadServiceBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    private record Harness(TestReadService service, ProjectRepository projects, TestMilestones milestones,
            TestPlanRepository plans, TestRunRepository runs, TestStandings standings, TestScopeRepository scopes,
            TestWaiverRepository waivers, EntityLookupRepository lookup) {
    }

    private static Harness harness() {
        ProjectRepository projects = mock(ProjectRepository.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestPlanRepository plans = mock(TestPlanRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        when(projects.existsById(ProjectId.of("P1"))).thenReturn(true);
        when(milestones.milestone(eq("P1"), any(), any())).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        TestReadService service = new TestReadService(projects, milestones, plans, runs, standings, scopes, waivers,
                lookup, new Cursors());
        return new Harness(service, projects, milestones, plans, runs, standings, scopes, waivers, lookup);
    }

    @Test
    void validatesMissingProjectUnknownProjectMissingIdsContainsLengthAndDefaultViews() {
        Harness h = harness();

        // Blank / null project -> REQUIRED; unknown project -> NOT_FOUND.
        assertThatThrownBy(() -> h.service.read(new Query(null, null, null, null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> h.service.read(new Query("   ", null, null, null, null, null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        when(h.projects.existsById(ProjectId.of("GHOST"))).thenReturn(false);
        assertThatThrownBy(() -> h.service.read(new Query("GHOST", null, null, null, null, null, null, null, null)))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Catalog contains > 200 chars rejected; blank contains becomes null; null tags handled.
        assertThatThrownBy(() -> h.service.read(
                new Query("P1", null, null, "catalog", null, "a".repeat(201), null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));
        when(h.plans.casePage("P1", null, 0L, 11)).thenReturn(List.of(
                new TestPlanRepository.Case("ACME-TC-000001", "P1", 1, "pkg.A.t1()", "h1", "junit5", "T1", null,
                        null, "ACME-TP-0001", TestCaseState.ACTIVE, "a", NOW)));
        View catBlankContains = h.service.read(new Query("P1", null, null, null, "   ", "   ", null, 10, null));
        assertThat(catBlankContains.view()).isEqualTo("catalog");
        assertThat(catBlankContains.cases().getFirst().tags()).isEmpty();

        // Missing required id for RUN and SCOPE views.
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "run", null, null, false, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "scope", "   ", null, null, 10, null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));

        // Default view with id given (no milestone) routes to REVISION by id; wrong project revision throws NOT_FOUND.
        TestPlanRepository.Revision rev = new TestPlanRepository.Revision("ACME-TP-0001", "P1", "M1", 1, null,
                "sha", "ref", 1, 1, 0, 0, 0, TestPlanState.PUBLISHED, null, "a", NOW);
        when(h.plans.revision("ACME-TP-0001")).thenReturn(Optional.of(rev));
        when(h.plans.head("P1", "M1")).thenReturn(Optional.empty());
        when(h.standings.of("P1", "M1")).thenReturn(Map.of());
        View revById = h.service.read(new Query("P1", null, null, null, " ACME-TP-0001 ", null, null, 10, null));
        assertThat(revById.view()).isEqualTo("revision");
        assertThat(revById.headRevisionId()).isNull();

        // Default view with milestone name (no view, no id) routes to REVISION; when head is empty returns empty view.
        View revNoHead = h.service.read(new Query("P1", null, "1.0", null, null, null, null, 10, null));
        assertThat(revNoHead.revision()).isNull();
        assertThat(revNoHead.headRevisionId()).isNull();
    }

    @Test
    void coversDiffWithoutIdEmptyAndPopulatedScopeWithoutSelectorsAndCursorFiltering() {
        Harness h = harness();

        // 1. DIFF without id when milestone has no head -> empty diff list.
        when(h.plans.head("P1", "M1")).thenReturn(Optional.empty());
        View diffEmpty = h.service.read(new Query("P1", "M1", null, "diff", null, null, null, 10, null));
        assertThat(diffEmpty.diffs()).isEmpty();

        // 2. DIFF without id when milestone has head -> loads diffs, handles missing case key gracefully.
        TestPlanRepository.Head head = new TestPlanRepository.Head("P1", "M1", "ACME-TP-0002", 1, 1, 1);
        TestPlanRepository.Revision rev = new TestPlanRepository.Revision("ACME-TP-0002", "P1", "M1", 2, "ACME-TP-0001",
                "sha", "ref", 1, 1, 0, 0, 0, TestPlanState.PUBLISHED, null, "a", NOW);
        when(h.plans.head("P1", "M1")).thenReturn(Optional.of(head));
        when(h.plans.revision("ACME-TP-0002")).thenReturn(Optional.of(rev));
        when(h.plans.diffs("ACME-TP-0002", "", 11))
                .thenReturn(List.of(new TestPlanRepository.Diff("ACME-TC-000001", TestPlanChange.ADDED)));
        when(h.plans.cases(List.of("ACME-TC-000001"))).thenReturn(Map.of());
        View diffLoaded = h.service.read(new Query("P1", "M1", null, "diff", null, null, null, 10, null));
        assertThat(diffLoaded.diffs()).singleElement().satisfies(d -> assertThat(d.key()).isNull());

        // 3. SCOPE on an issue with no selectors -> returns empty scope view without querying standings.
        EntityLookupRepository.Found issueRow = new EntityLookupRepository.Found("ACME-I-0001", "P1", "OPEN", 0L, null);
        EntityLookupRepository.Found taskRow = new EntityLookupRepository.Found("ACME-T-0001", "P1", "ACTIVE", 0L, null);
        EntityLookupRepository.Found specRow = new EntityLookupRepository.Found("ACME-S-0001", "P1", "ACTIVE", 0L, null);
        when(h.lookup.findAny(List.of("ACME-I-0001")))
                .thenReturn(List.of(new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE, issueRow)));
        when(h.scopes.selectors(new TestScopeRepository.Owner("ISSUE", "ACME-I-0001"))).thenReturn(List.of());
        View emptyScope = h.service.read(new Query("P1", null, null, "scope", "ACME-I-0001", null, null, 10, null));
        assertThat(emptyScope.milestoneId()).isNull();
        assertThat(emptyScope.gaps()).isEmpty();

        // SPEC is not a valid scope owner -> NOT_FOUND.
        when(h.lookup.findAny(List.of("ACME-S-0001")))
                .thenReturn(List.of(new EntityLookupRepository.TypedFound(HistoryEntity.SPEC, specRow)));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "scope", "ACME-S-0001", null, null, 10, null)))
                .isInstanceOf(LookupException.class);

        // TASK scope with cursor paging (filters keys <= after).
        TestScopeRepository.Owner taskOwner = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(h.lookup.findAny(List.of("ACME-T-0001")))
                .thenReturn(List.of(new EntityLookupRepository.TypedFound(HistoryEntity.TASK, taskRow)));
        when(h.scopes.selectors(taskOwner)).thenReturn(List.of(
                new TestScopeRepository.Selector("P1", "TASK", "ACME-T-0001", 1, "M1",
                        org.veridger.domain.rule.TestSelectorMode.INCLUDE, org.veridger.domain.rule.TestPatternKind.PREFIX,
                        "pkg.", "a", NOW)));
        when(h.scopes.members(taskOwner)).thenReturn(Set.of("ACME-TC-000001", "ACME-TC-000002"));
        when(h.standings.of("P1", "M1")).thenReturn(Map.of(
                "ACME-TC-000001", TestStanding.FAIL,
                "ACME-TC-000002", TestStanding.NOT_RUN));
        when(h.waivers.ofMilestone("P1", "M1", List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED)))
                .thenReturn(List.of());
        when(h.plans.cases(any())).thenReturn(Map.of());
        View scopePage1 = h.service.read(new Query("P1", null, null, "scope", "ACME-T-0001", null, null, 1, null));
        assertThat(scopePage1.truncated()).isTrue();
        View scopePage2 = h.service.read(new Query("P1", null, null, "scope", "ACME-T-0001", null, null, 1,
                scopePage1.nextCursor()));
        assertThat(scopePage2.gaps()).singleElement().satisfies(g -> assertThat(g.caseId()).isEqualTo("ACME-TC-000002"));

        // GAPS & WAIVERS paging with cursor exercises compareTo(after) false branch.
        View gapsPage1 = h.service.read(new Query("P1", "M1", null, "gaps", null, null, null, 1, null));
        assertThat(gapsPage1.truncated()).isTrue();
        View gapsPage2 = h.service.read(new Query("P1", "M1", null, "gaps", null, null, null, 1, gapsPage1.nextCursor()));
        assertThat(gapsPage2.gaps()).singleElement();

        TestWaiverRepository.Waiver w1 = new TestWaiverRepository.Waiver("00000000-0000-0000-0000-000000000001",
                "P1", "M1", "ACME-TC-000001", "ACME-TP-0002", TestWaiverKind.FLAKY, "r",
                TestWaiverState.REQUESTED, "a", NOW, null, null, null, 0L);
        TestWaiverRepository.Waiver w2 = new TestWaiverRepository.Waiver("00000000-0000-0000-0000-000000000002",
                "P1", "M1", "ACME-TC-000002", "ACME-TP-0002", TestWaiverKind.FLAKY, "r",
                TestWaiverState.APPROVED, "a", NOW, "rev", NOW, "ok", 1L);
        when(h.waivers.ofMilestone("P1", "M1", List.of(TestWaiverState.REQUESTED, TestWaiverState.APPROVED)))
                .thenReturn(List.of(w1, w2));
        View wPage1 = h.service.read(new Query("P1", "M1", null, "waivers", null, null, null, 1, null));
        assertThat(wPage1.truncated()).isTrue();
        View wPage2 = h.service.read(new Query("P1", "M1", null, "waivers", null, null, null, 1, wPage1.nextCursor()));
        assertThat(wPage2.waivers()).singleElement().satisfies(w -> assertThat(w.id()).isEqualTo(w2.id()));
    }
}
