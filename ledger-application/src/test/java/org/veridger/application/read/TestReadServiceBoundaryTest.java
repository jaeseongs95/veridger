// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import org.veridger.application.tests.RecordItems;
import org.veridger.application.LedgerApplicationConfiguration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.TestReadService.Query;
import org.veridger.application.read.TestReadService.View;
import org.veridger.application.tests.CoverageReads;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.TestGate;
import org.veridger.application.write.TestMilestones;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.VisibleText;

@VeridgerKind("UNIT")
class TestReadServiceBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    private record Harness(TestReadService service, ProjectRepository projects, TestMilestones milestones,
            TestCaseRepository cases, LinkedTestRepository linkedTests, TestTagRepository tags,
            TestRunRepository runs, TestStandings standings, TestScopeRepository scopes, TestGate testGate,
            EntityLookupRepository lookup) {
    }

    private static Harness harness() {
        ProjectRepository projects = mock(ProjectRepository.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        LinkedTestRepository linkedTests = mock(LinkedTestRepository.class);
        TestTagRepository tags = mock(TestTagRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestGate testGate = mock(TestGate.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        when(projects.existsById(ProjectId.of("P1"))).thenReturn(true);
        when(milestones.milestone(eq("P1"), any(), any())).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        CaseRows caseRows = new CaseRows(cases, linkedTests, scopes, tags, mock(LinkRepository.class),
                mock(EntityLookupRepository.class), mock(RecordEvidence.class));
        LinkReads linkReads = new LinkReads(scopes, testGate, lookup, mock(IssueCaseRepository.class), mock(SpecRepository.class),
                mock(TaskRepository.class), mock(PurposeRepository.class), mock(RecordChecks.class), mock(RecordEvidence.class),
                        new RecordItems(new LedgerApplicationConfiguration().recordItemParser()));
        Cursors cursors = new Cursors();
        TestReadService service = new TestReadService(projects, cursors,
                new TestCaseReads(milestones, cases, caseRows, tags, standings, cursors),
                new TestRunReads(milestones, runs, mock(CoverageReads.class), cases, cursors),
                new TestStandingReads(milestones, standings, linkReads, caseRows, cursors),
                new TestCheckReads(milestones, mock(PurposeChecks.class), mock(RecordChecks.class)));
        return new Harness(service, projects, milestones, cases, linkedTests, tags, runs, standings, scopes,
                testGate, lookup);
    }

    private static TestTagRepository.Tag tag(String code, String name) {
        return new TestTagRepository.Tag("P1", code, name, TestTagState.ACTIVE, 0, "user:owner", NOW);
    }

    private static TestCaseRepository.CaseFilter containing(@Nullable String text) {
        return new TestCaseRepository.CaseFilter(null, List.of(), List.of(), List.of(), null, List.of(), false, text, false);
    }

    /** The first page of the catalog of the milestone 1.0 with the filters that are given. */
    private static Query catalog(String kind, String priority, @Nullable String specId, @Nullable Boolean withoutTest) {
        return new Query("P1", null, "1.0", "catalog", null, kind, "active", priority, specId, null, withoutTest, "pkg", null, 10,
                null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0484")
    @Test
    void validatesMissingProjectUnknownProjectMissingIdsContainsLengthAndDefaultViews() {
        Harness h = harness();

        // Blank / null project -> REQUIRED; unknown project -> NOT_FOUND.
        assertThatThrownBy(() -> h.service.read(new Query(null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> h.service.read(new Query(" ", null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        when(h.projects.existsById(ProjectId.of("GHOST"))).thenReturn(false);
        assertThatThrownBy(() -> h.service.read(new Query("GHOST", null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null), Set.of()))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Catalog contains > 200 chars rejected; blank contains becomes null; a case without tags has none.
        assertThatThrownBy(() -> h.service.read(
                new Query("P1", null, null, "catalog", null,
                null, null, null, null, null, null, "a".repeat(201), null, 10, null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));
        TestCaseRepository.Case c1 = TestCases.active("ACME-TC-UNIT-0001", "P1");
        // The length counts characters, not UTF-16 units: 200 outside the basic plane pass, 201 do not.
        String astral = "\uD83D\uDE00";
        when(h.cases.casePage("P1", containing(astral.repeat(200)), 0L, 11)).thenReturn(List.of(c1));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of());
        assertThat(h.service.read(new Query("P1", null, null, "catalog", null,
                null, null, null, null, null, null, astral.repeat(200), null, 10, null, null),
                Set.of()).cases())
                .hasSize(1);
        assertThatThrownBy(() -> h.service.read(
                new Query("P1", null, null, "catalog", null,
                null, null, null, null, null, null, astral.repeat(201), null, 10, null, null), Set.of()))
                .satisfies(refusal("contains", ValidationReason.MUST_BE_AT_MOST_CHARS, "200"));
        TestCaseRepository.Case cMultiTag = TestCases.active("ACME-TC-UNIT-0002", "P1");
        when(h.tags.tagsOfCases(eq("P1"), any())).thenReturn(Map.of("ACME-TC-UNIT-0002",
                List.of(tag("GAMMA", "a gamma"), tag("ALPHA", "b alpha"), tag("BETA", "c beta"))));
        when(h.cases.casePage("P1", TestCaseRepository.CaseFilter.ALL, 0L, 11)).thenReturn(List.of(c1, cMultiTag));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-UNIT-0001", "ACME-TC-UNIT-0002"))).thenReturn(Map.of());
        View catBlankContains = h.service.read(new Query("P1", null, null, null, " ",
                null, null, null, null, null, null, " ", null, 10, null, null), Set.of());
        assertThat(catBlankContains.view()).isEqualTo("catalog");
        assertThat(catBlankContains.tally()).isNull();
        var blankContainsCases = Objects.requireNonNull(catBlankContains.cases());
        assertThat(blankContainsCases.get(0).tags()).isEmpty();
        assertThat(blankContainsCases.get(1).tags()).containsExactly("ALPHA", "BETA", "GAMMA");

        // Default view selects RUN when id is a TR- run ID and CASE when id is a TC- case ID.
        TestRunRepository.Run rDefault = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk-1", "sha", "ci",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0, "a", NOW, NOW, 1L);
        when(h.runs.run("ACME-TR-0001")).thenReturn(Optional.of(rDefault));
        when(h.runs.resultPage("ACME-TR-0001", "", false, 11)).thenReturn(List.of());
        View runByDefault = h.service.read(new Query("P1", null, null, null, "ACME-TR-0001",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());
        assertThat(runByDefault.view()).isEqualTo("run");
        assertThat(Objects.requireNonNull(runByDefault.run()).id()).isEqualTo("ACME-TR-0001");

        when(h.cases.findCase("P1", "ACME-TC-UNIT-0002")).thenReturn(Optional.of(cMultiTag));
        when(h.cases.caseMilestones("P1", "ACME-TC-UNIT-0002")).thenReturn(List.of());
        View caseByDefault = h.service.read(new Query("P1", null, null, null, "ACME-TC-UNIT-0002",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());
        assertThat(caseByDefault.view()).isEqualTo("case");
        // An id that only holds the text of a run id is not one: it is looked up as a case.
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, null, "X-TR-0001-TC-UNIT-0002",
                null, null, null, null, null, null, null, null, 10, null, null),
                Set.of()))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("case_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_ID_FORMAT);
                });
        assertThat(Objects.requireNonNull(caseByDefault.testCase()).tags()).containsExactly("ALPHA", "BETA", "GAMMA");

        // Catalog filtered by milestone + kind/state/priority computes tally and returns linked milestone ids.
        when(h.cases.casePage("P1", new TestCaseRepository.CaseFilter("M1", List.of("UNIT"), List.of(TestCaseState.ACTIVE),
                List.of(TestCasePriority.P2), "ACME-S-0001", List.of(), true, "pkg", false), 0L, 11)).thenReturn(List.of(c1));
        when(h.cases.milestonesByCases("P1", List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of(
                "ACME-TC-UNIT-0001", List.of(new TestCaseRepository.CaseMilestone("M1", false, 0L, "a", NOW))));
        when(h.standings.tally("P1", "M1")).thenReturn(TestTally.of(List.of(TestStanding.MET)));
        // Lowercase kind is refused because TEST_CASE_KIND is uppercase-only.
        assertThatThrownBy(() -> h.service.read(catalog("unit", "P2", null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT));
        View catFiltered = h.service.read(catalog("UNIT", "P2", "ACME-S-0001", true), Set.of());
        assertThat(catFiltered.milestoneId()).isEqualTo("M1");
        assertThat(Objects.requireNonNull(catFiltered.tally()).met()).isEqualTo(1);
        assertThat(Objects.requireNonNull(catFiltered.cases()).getFirst().milestoneIds()).containsExactly("M1");
        // The priority filter follows the rule of a save and a sync: invisible edges are stripped, the token is exact
        View catPadded = h.service.read(catalog("UNIT", " P2\u00A0", " ACME-S-0001 ", true), Set.of());
        assertThat(catPadded.cases()).extracting(TestReadService.CaseRow::id).containsExactly("ACME-TC-UNIT-0001");
        assertThatThrownBy(() -> h.service.read(catalog("UNIT", "p2", null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        // Missing required id for CASE, RUN, and LINKS views.
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "case", null,
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "run", null,
                null, null, null, null, null, null, null, false, 10, null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "links", " ",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED));

        // Default view with id given routes to CASE; supports canonical v17 id and pre-v17 prior id, enforcing project scope.
        when(h.cases.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(Optional.of(c1));
        when(h.cases.caseMilestones("P1", "ACME-TC-UNIT-0001")).thenReturn(List.of());
        View caseById = h.service.read(new Query("P1", null, null, null, " ACME-TC-UNIT-0001 ",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());
        assertThat(caseById.view()).isEqualTo("case");
        assertThat(Objects.requireNonNull(caseById.testCase()).id()).isEqualTo("ACME-TC-UNIT-0001");

        when(h.cases.findByPriorId("ACME-TC-000001")).thenReturn(Optional.of(c1));
        View caseByPrior = h.service.read(new Query("P1", null, null, "case", "ACME-TC-000001",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());
        assertThat(Objects.requireNonNull(caseByPrior.testCase()).id()).isEqualTo("ACME-TC-UNIT-0001");

        TestCaseRepository.Case otherProjCase = TestCases.active("OTHER-TC-UNIT-0001", "P2");
        when(h.cases.findByPriorId("OTHER-TC-000001")).thenReturn(Optional.of(otherProjCase));
        assertThatThrownBy(() -> h.service.read(
                new Query("P1", null, null, "case", "OTHER-TC-000001",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7697")
    @Test
    void aCaseShowsItsTestAndTheRecordsItChecks() {
        Harness h = harness();
        TestCaseRepository.Case linked = TestCases.active("ACME-TC-UNIT-0001", "P1");
        TestCaseRepository.Case bare = TestCases.active("ACME-TC-UNIT-0002", "P1");
        List<String> ids = List.of(linked.id(), bare.id());
        when(h.cases.casePage("P1", TestCaseRepository.CaseFilter.ALL, 0L, 11)).thenReturn(List.of(linked, bare));
        when(h.linkedTests.ofCases("P1", ids)).thenReturn(Map.of(linked.id(),
                new LinkedTestRepository.LinkedTest(linked.id(), "backend", "pkg.A.t1()", "junit5", "src/A.java", true)));
        when(h.scopes.linksOfCases("P1", ids)).thenReturn(List.of(caseLink("SPEC", "ACME-S-0001", 1, linked.id(), "k1"),
                caseLink("SPEC", "ACME-S-0001", 2, linked.id(), "k2"), caseLink("ISSUE", "ACME-I-0001", 1, linked.id(), null)));

        List<TestReadService.CaseRow> rows = Objects.requireNonNull(
                h.service.read(new Query("P1", null, null, "catalog", null,
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()).cases());

        assertThat(rows).extracting(TestReadService.CaseRow::test).containsExactly(
                new TestReadService.TestRow("pkg.A.t1()", "backend", "junit5", "src/A.java", true), null);
        // a record is named once although two of its items name the case
        assertThat(rows).extracting(TestReadService.CaseRow::checks).containsExactly(
                List.of(new TestReadService.CheckRef("spec", "ACME-S-0001"), new TestReadService.CheckRef("issue", "ACME-I-0001")),
                List.of());
    }

    /** A link of the record {@code owner} that includes the case, for the item {@code itemKey} of its text, if any. */
    private static TestScopeRepository.Link caseLink(String entity, String owner, int no, String caseId, @Nullable String itemKey) {
        return new TestScopeRepository.Link("P1", entity, owner, no, null, TestSelectorMode.INCLUDE, TestPatternKind.CASE, caseId,
                itemKey, itemKey == null ? null : "item " + itemKey, null, null, "a", NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7698")
    @Test
    void aResultShowsTheGravestPartsThatDidNotPass() {
        Harness h = harness();
        TestRunRepository.Run run = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk1", "sha", "env",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 0, 1, 0, 0, 0, "a", NOW, NOW, 1L);
        TestCaseResult parts = IntStream.rangeClosed(1, 7)
                .mapToObj(i -> TestCaseResult.single("os-" + i, i == 7 ? TestOutcome.PASS : TestOutcome.FAIL, false, 1, 1L,
                        "m" + i))
                .reduce(TestCaseResult::mergedWith).orElseThrow();
        when(h.runs.run("ACME-TR-0001")).thenReturn(Optional.of(run));
        when(h.runs.resultPage("ACME-TR-0001", "", false, 11)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-UNIT-0001", 1, TestOutcome.FAIL, false, 1, 7L, "m1")));
        when(h.runs.resultsAmong("ACME-TR-0001", List.of("ACME-TC-UNIT-0001")))
                .thenReturn(Map.of("ACME-TC-UNIT-0001", parts));

        View view = h.service.read(new Query("P1", null, null, "run", "ACME-TR-0001",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());

        assertThat(view.results()).singleElement().satisfies(result -> {
            assertThat(result.partCount()).isEqualTo(7);
            assertThat(result.unmetParts()).extracting(TestReadService.PartRow::variant)
                    .containsExactly("os-1", "os-2", "os-3", "os-4", "os-5");
            assertThat(result.moreUnmetParts()).isEqualTo(1);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5827")
    @Test
    void coversRunsRunLinksWithoutAScopeAndCursorFiltering() {
        Harness h = harness();

        // 1. RUNS and RUN views (with cursor paging, unmetOnly, wrong project rejection, missing catalog case fallback).
        TestRunRepository.Run r1 = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk1", "sha", "env",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0, "a", NOW, NOW, 1L);
        TestRunRepository.Run r2 = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2, "rk2", "sha", "env",
                TestRunSource.CI, null, null, null, 1, TestRunState.PUBLISHED, 2L, 0, 1, 0, 0, 0, "ci:1", NOW, NOW, 1L);
        when(h.runs.runPage("P1", "M1", Long.MAX_VALUE, 2)).thenReturn(List.of(r2, r1));
        View runsPage1 = h.service.read(new Query("P1", "M1", null, "runs", null,
                null, null, null, null, null, null, null, null, 1, null, null), Set.of());
        assertThat(runsPage1.truncated()).isTrue();
        assertThat(runsPage1.runs()).singleElement().satisfies(r -> assertThat(r.id()).isEqualTo("ACME-TR-0002"));

        when(h.runs.run("ACME-TR-0002")).thenReturn(Optional.of(r2));
        when(h.runs.resultPage("ACME-TR-0002", "", true, 11)).thenReturn(List.of(
                new TestRunRepository.Result("ACME-TC-UNIT-0001", 1, TestOutcome.FAIL, false, 1, 5L, "boom")));
        when(h.cases.cases(List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of());
        when(h.runs.resultsAmong("ACME-TR-0002", List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of("ACME-TC-UNIT-0001",
                TestCaseResult.single(null, TestOutcome.FAIL, false, 1, 5L, "boom")));
        View runView = h.service.read(new Query("P1", null, null, "run", "ACME-TR-0002",
                null, null, null, null, null, null, null, true, 10, null, null), Set.of());
        assertThat(runView.results()).singleElement().satisfies(res -> {
            assertThat(res.caseId()).isEqualTo("ACME-TC-UNIT-0001");
            assertThat(res.title()).isNull();
            assertThat(res.message()).isEqualTo("boom");
            assertThat(res.unmetParts()).isEmpty();
        });

        TestRunRepository.Run otherRun = new TestRunRepository.Run("OTHER-TR-0001", "P2", "M2", 1, "rk", "sha", "env",
                TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0, "a", NOW, NOW, 1L);
        when(h.runs.run("OTHER-TR-0001")).thenReturn(Optional.of(otherRun));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "run", "OTHER-TR-0001",
                null, null, null, null, null, null, null, false, 10, null, null),
                Set.of()))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // 2. LINKS of an issue with no links -> returns an empty view without querying standings.
        EntityLookupRepository.Found issueRow = new EntityLookupRepository.Found("ACME-I-0001", "P1", "OPEN", 0L, null);
        EntityLookupRepository.Found taskRow = new EntityLookupRepository.Found("ACME-T-0001", "P1", "ACTIVE", 0L, null);
        EntityLookupRepository.Found specRow = new EntityLookupRepository.Found("ACME-S-0001", "P1", "ACTIVE", 0L, null);
        when(h.lookup.findAny(List.of("ACME-I-0001")))
                .thenReturn(List.of(new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE, issueRow)));
        when(h.scopes.links("P1", new TestScopeRepository.Owner("ISSUE", "ACME-I-0001"))).thenReturn(List.of());
        View emptyScope = h.service.read(new Query("P1", null, null, "links", "ACME-I-0001",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());
        assertThat(emptyScope.milestoneId()).isNull();
        assertThat(emptyScope.gaps()).isEmpty();
        verify(h.testGate, never()).standingsOf(any(), any(), any());

        // a specification has links and no test scope of its own; an id that is no record of the project is not found
        when(h.lookup.findAny(List.of("ACME-S-0001")))
                .thenReturn(List.of(new EntityLookupRepository.TypedFound(HistoryEntity.SPEC, specRow)));
        View ofSpec = h.service.read(new Query("P1", null, null, "links", "ACME-S-0001",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of());
        assertThat(Objects.requireNonNull(ofSpec.links()).entity()).isEqualTo("spec");
        assertThat(ofSpec.milestoneId()).isNull();
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "links", "ACME-X-0001",
                null, null, null, null, null, null, null, null, 10, null, null),
                Set.of()))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "test_link", "ACME-X-0001"));

        // the links of a TASK page through its scope (filters keys <= after).
        TestScopeRepository.Owner taskOwner = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(h.lookup.findAny(List.of("ACME-T-0001")))
                .thenReturn(List.of(new EntityLookupRepository.TypedFound(HistoryEntity.TASK, taskRow)));
        when(h.scopes.links("P1", taskOwner)).thenReturn(List.of(kindRule()));
        Map<String, TestStanding> unmet = Map.of("ACME-TC-UNIT-0001", TestStanding.FAIL, "ACME-TC-UNIT-0002", TestStanding.NOT_RUN);
        when(h.testGate.standingsOf(taskOwner, "P1", "M1")).thenReturn(unmet);
        when(h.cases.cases(any())).thenReturn(Map.of());
        when(h.linkedTests.ofCases("P1", List.of("ACME-TC-UNIT-0002"))).thenReturn(Map.of("ACME-TC-UNIT-0002",
                new LinkedTestRepository.LinkedTest("ACME-TC-UNIT-0002", "backend", "pkg.A.t2()", null, null, false)));
        View scopePage1 = h.service.read(new Query("P1", null, null, "links", "ACME-T-0001",
                null, null, null, null, null, null, null, null, 1, null, null), Set.of());
        assertThat(scopePage1.truncated()).isTrue();
        View scopePage2 = h.service.read(new Query("P1", null, null, "links", "ACME-T-0001",
                null, null, null, null, null, null, null, null, 1, scopePage1.nextCursor(), null), Set.of());
        assertThat(scopePage2.gaps()).singleElement()
                .satisfies(g -> assertThat(g.caseId()).isEqualTo("ACME-TC-UNIT-0002"));

        // GAPS paging with cursor exercises compareTo(after) false branch.
        when(h.standings.unmetByNumber("P1", "M1", "", 2)).thenReturn(List.of(gapCase("ACME-TC-UNIT-0001", TestStanding.FAIL),
                gapCase("ACME-TC-UNIT-0002", TestStanding.NOT_RUN)));
        when(h.standings.unmetByNumber("P1", "M1", "ACME-TC-UNIT-0001", 2))
                .thenReturn(List.of(gapCase("ACME-TC-UNIT-0002", TestStanding.NOT_RUN)));
        View gapsPage1 = h.service.read(new Query("P1", "M1", null, "gaps", null,
                null, null, null, null, null, null, null, null, 1, null, null), Set.of());
        assertThat(gapsPage1.truncated()).isTrue();
        assertThat(gapsPage1.gaps()).singleElement().satisfies(g -> assertThat(g.withoutTest()).isTrue());
        View gapsPage2 = h.service.read(new Query("P1", "M1", null, "gaps", null,
                null, null, null, null, null, null, null, null, 1, gapsPage1.nextCursor(), null), Set.of());
        assertThat(gapsPage2.gaps()).singleElement().satisfies(g -> assertThat(g.withoutTest()).isFalse());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7699")
    @Test
    @DisplayName("a filter with a control or format character is refused by name, whether it stands alone or in a text; a search text may hold line breaks")
    void aFilterRefusesControlCharacters() {
        Harness h = harness();
        for (String bad : List.of("\u0000", "a\u0000b", "a\uD800b", "\u202E", "\u001F")) {
            assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "catalog", null,
                null, null, null, null, null, null, bad, null, 10, null, null),
                    Set.of())).as(bad)
                    .satisfies(refusal("contains", ValidationReason.CONTAINS_CONTROL_CHAR,
                            VisibleText.codePointName(VisibleText.firstDisallowed(bad, true))));
        }
        TestCaseRepository.Case found = TestCases.active("ACME-TC-UNIT-0001", "P1");
        when(h.cases.casePage("P1", containing("a\n\tb"), 0L, 11)).thenReturn(List.of(found));
        assertThat(h.service.read(new Query("P1", null, null, "catalog", null,
                null, null, null, null, null, null, " a\n\tb ", null, 10, null, null),
                Set.of()).cases()).hasSize(1);

        assertThatThrownBy(() -> h.service.read(new Query("\t", null, null, "catalog", null,
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .satisfies(refusal("project_id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, null, "\t",
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .satisfies(refusal("id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, "\t", "catalog", null,
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .satisfies(refusal("milestone", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(catalog("\t", "P2", null, null), Set.of()))
                .satisfies(refusal("kind", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(catalog("UNIT", "P2", "\t", null), Set.of()))
                .satisfies(refusal("spec_id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(new Query("P1", "\t", null, "catalog", null,
                null, null, null, null, null, null, null, null, 10, null, null), Set.of()))
                .satisfies(refusal("milestone_id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(new Query("P1", null, null, "catalog", null, null, "\t", null, null, null, null,
                null, null, 10, null, null), Set.of()))
                .satisfies(refusal("state", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> h.service.read(catalog("UNIT", "\t", null, null), Set.of()))
                .satisfies(refusal("priority", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8158")
    @Test
    @DisplayName("the pages of a test scope follow the numbers of the cases, also past 9999")
    void scopeAndGapsFollowTheNumbers() {
        Harness h = harness();
        List<String> cases = List.of("ACME-TC-UNIT-2000", "ACME-TC-UNIT-9999", "ACME-TC-UNIT-10000", "ACME-TC-UNIT-10001");
        Map<String, TestStanding> unmet = cases.stream().collect(Collectors.toMap(Function.identity(), _ -> TestStanding.FAIL));
        TestScopeRepository.Owner task = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(h.lookup.findAny(List.of("ACME-T-0001"))).thenReturn(List.of(new EntityLookupRepository.TypedFound(
                HistoryEntity.TASK, new EntityLookupRepository.Found("ACME-T-0001", "P1", "ACTIVE", 0L, null))));
        when(h.scopes.links("P1", task)).thenReturn(List.of(kindRule()));
        when(h.testGate.standingsOf(task, "P1", "M1")).thenReturn(unmet);

        assertThat(paged(h, "links", "ACME-T-0001")).containsExactlyElementsOf(cases);
    }

    private static TestStandings.MilestoneCase gapCase(String id, TestStanding standing) {
        return new TestStandings.MilestoneCase(id, "UNIT", id, standing, null);
    }

    /** The rule of the task ACME-T-0001 in the milestone M1 that picks the cases of the kind UNIT. */
    private static TestScopeRepository.Link kindRule() {
        return new TestScopeRepository.Link("P1", "TASK", "ACME-T-0001", 1, "M1", TestSelectorMode.INCLUDE, TestPatternKind.KIND,
                "UNIT", null, null, null, null, "a", NOW);
    }

    /** The cases of all pages of one row each of the milestone M1 or, for the links of a record, of its scope. */
    private static List<String> paged(Harness h, String view, @Nullable String id) {
        List<String> out = new ArrayList<>();
        String cursor = null;
        do {
            View page = h.service.read(new Query("P1", id == null ? "M1" : null, null, view, id,
                null, null, null, null, null, null, null, null, 1, cursor, null), Set.of());
            Objects.requireNonNull(page.gaps()).forEach(gap -> out.add(gap.caseId()));
            cursor = page.nextCursor();
        } while (cursor != null);
        return out;
    }
}
