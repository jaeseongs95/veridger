// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestCaseRepository.Case;
import org.veridger.database.repository.TestCaseRepository.CaseFilter;
import org.veridger.database.repository.TestCaseRepository.CaseMilestone;
import org.veridger.database.repository.TestCaseRepository.MilestoneLink;
import org.veridger.database.repository.TestCaseRepository.ScopeCandidate;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;

/**
 * The test case catalog of a project: its cases found by id, reference hash and prior id, changed under their version, and linked
 * to milestones.
 */
@VeridgerKind("INT")
@DatabaseTest
class TestCaseRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.375000Z");

    private LedgerTestContext ctx;
    private TestCaseRepository catalog;
    private String project;
    private String code;
    private String milestone;
    private String later;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        catalog = ctx.bean(TestCaseRepository.class);
        Project created = new Seed(ctx).project();
        project = created.id().value();
        code = created.code().value();
        milestone = project + "|1.0";
        later = project + "|2.0";
        ctx.txVoid(() -> {
            MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
            milestones.insert(project, milestone, "1.0", null);
            milestones.insert(project, later, "2.0", null);
        });
    }

    private Case testCase(int n, @Nullable String framework, TestCaseState state, @Nullable String priorId) {
        String ref = "pkg.Suite.case" + n + "()";
        String hash = Sha256.ofText(code + ref).hex();
        return new Case(code + "-TC-UNIT-" + String.format(Locale.ROOT, "%04d", n), project, "UNIT", n, n, "case " + n, null,
                "purpose " + n,
                null, null, null, null, null, null, TestCasePriority.P2, ref, hash, hash, framework, "src/Suite.java", priorId, state, 0,
                Seed.ALICE.value(), T0, Seed.ALICE.value(), T0);
    }

    private List<Case> insert(Case... cases) {
        ctx.txVoid(() -> catalog.insertCases(List.of(cases)));
        return List.of(cases);
    }

    /** The ids of three stored cases. */
    private record ThreeCases(String one, String two, String three) {
    }

    private ThreeCases threeCases() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null),
                testCase(3, "junit5", TestCaseState.ACTIVE, null));
        return new ThreeCases(stored.get(0).id(), stored.get(1).id(), stored.get(2).id());
    }

    private static ScopeCandidate candidate(Case c) {
        return new ScopeCandidate(c.id(), c.kindCode());
    }

    private void link(String milestoneId, boolean disabled, Case... cases) {
        ctx.txVoid(() -> catalog.linkCases(Arrays.stream(cases).map(c -> new MilestoneLink(project, c.id(), milestoneId,
                disabled, 0, Seed.ALICE.value(), T0)).toList()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7459")
    @Test
    @DisplayName("a case is found by its id, in its project or anywhere, by its reference hash, and by its prior id; several are "
            + "found by id and by hash")
    void casesAreFound() {
        String prior = "TC-" + UUID.randomUUID();
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, prior), testCase(2, "pytest", TestCaseState.ACTIVE, null));
        Case first = stored.getFirst();

        assertThat(catalog.findCase(first.id())).contains(first);
        assertThat(catalog.findCase(project, first.id())).contains(first);
        assertThat(catalog.findCase(new Seed(ctx).project().id().value(), first.id())).isEmpty();
        assertThat(catalog.findByRefHash(project, first.testRefHash())).contains(first);
        assertThat(catalog.findByRefHash(project, null)).isEmpty();
        assertThat(catalog.findByRefHash(project, "0".repeat(64))).isEmpty();
        assertThat(catalog.findByPriorId(prior)).contains(first);
        assertThat(catalog.findByPriorId("TC-none-" + UUID.randomUUID())).isEmpty();
        assertThat(catalog.cases(List.of(first.id(), stored.get(1).id(), "none"))).containsOnlyKeys(first.id(), stored.get(1).id());
        String firstRefHash = Objects.requireNonNull(first.testRefHash(), "first testRefHash");
        assertThat(catalog.casesByRefHash(project, List.of(firstRefHash, "0".repeat(64))))
                .containsExactly(Map.entry(firstRefHash, first));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9971")
    @Test
    @DisplayName("the active cases of a project are listed in case order")
    void activeCases() {
        List<Case> stored = insert(testCase(3, "junit5", TestCaseState.ACTIVE, null), testCase(1, "pytest", TestCaseState.ACTIVE, null),
                testCase(2, "junit5", TestCaseState.RETIRED, null), testCase(4, null, TestCaseState.ACTIVE, null));

        assertThat(catalog.activeCasesOfProject(project)).extracting(Case::caseNo).containsExactly(1L, 3L, 4L);
        assertThat(stored).hasSize(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7461")
    @Test
    @DisplayName("a case is changed only at the version it was read at, and its version then moves on")
    void aCaseIsChangedUnderItsVersion() {
        Case stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null)).getFirst();
        Case changed = new Case(stored.id(), project, "UNIT", 1, 1, "renamed", null, "a new purpose", "pre", "inputs", "steps", "expected",
                "post", "environment", TestCasePriority.P1, null, null, "manual:" + stored.id(), null, null, null, TestCaseState.RETIRED, 0,
                Seed.ALICE.value(), T0, Seed.BOB.value(), T0.plusSeconds(60));

        assertThat(ctx.tx(() -> catalog.updateCase(changed, 1))).isFalse();
        assertThat(ctx.tx(() -> catalog.updateCase(changed, 0))).isTrue();
        assertThat(ctx.tx(() -> catalog.updateCase(changed, 0))).isFalse();

        Case read = catalog.findCase(stored.id()).orElseThrow();
        assertThat(read).usingRecursiveComparison().ignoringFields("version").isEqualTo(changed);
        assertThat(read.version()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9972")
    @Test
    @DisplayName("a case is not changed through another project, also with its own id and version")
    void aCaseIsChangedInItsProjectOnly() {
        Case stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null)).getFirst();
        String other = new Seed(ctx).project().id().value();
        Case foreign = new Case(stored.id(), other, "UNIT", 1, 1, "renamed", null, "a new purpose", null, null, null, null, null, null,
                TestCasePriority.P1, null, null, "manual:" + stored.id(), null, null, null, TestCaseState.RETIRED, 0,
                Seed.ALICE.value(), T0, Seed.BOB.value(), T0.plusSeconds(60));

        assertThat(ctx.tx(() -> catalog.updateCase(foreign, 0))).isFalse();
        assertThat(catalog.findCase(stored.id())).contains(stored);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9973")
    @Test
    @DisplayName("a case is stored with its inputs, postconditions and environment")
    void aCaseIsStoredWhole() {
        String id = code + "-TC-UNIT-0001";
        Case stored = insert(new Case(id, project, "UNIT", 1, 1, "a title", null, "a purpose", "pre", "inputs", "steps", "expected", "post",
                "environment", TestCasePriority.P1, null, null, "manual:" + id, null, null, null, TestCaseState.ACTIVE, 0,
                Seed.ALICE.value(), T0, Seed.ALICE.value(), T0)).getFirst();

        assertThat(catalog.findCase(id)).contains(stored);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9974")
    @Test
    @DisplayName("several cases are found by their numbers in one project: a case of another project is left out like an unknown number")
    void casesOfOneProject() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.RETIRED, null));
        String first = stored.get(0).id();
        String second = stored.get(1).id();

        assertThat(catalog.casesOfProject(project, List.of(first, second, "none"))).containsOnly(Map.entry(first, stored.get(0)),
                Map.entry(second, stored.get(1)));
        assertThat(catalog.casesOfProject(new Seed(ctx).project().id().value(), List.of(first, second))).isEmpty();
        assertThat(catalog.casesOfProject(project, List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10814")
    @Test
    @DisplayName("the titles of cases are read by their numbers in one project: a case of another project is left out like an unknown "
            + "number")
    void titlesOfOneProject() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.RETIRED, null));
        String first = stored.get(0).id();
        String second = stored.get(1).id();

        assertThat(catalog.titlesOfProject(project, List.of(first, second, "none"))).containsOnly(
                Map.entry(first, stored.get(0).title()), Map.entry(second, stored.get(1).title()));
        assertThat(catalog.titlesOfProject(new Seed(ctx).project().id().value(), List.of(first, second))).isEmpty();
        assertThat(catalog.titlesOfProject(project, List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9975")
    @Test
    @DisplayName("the cases that no test checks are paged in case order, in the whole project or in one milestone")
    void casesWithoutATest() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null),
                testCase(3, "junit5", TestCaseState.RETIRED, null), testCase(4, "junit5", TestCaseState.ACTIVE, null),
                testCase(5, "junit5", TestCaseState.ACTIVE, null));
        link(milestone, false, stored.get(0), stored.get(1), stored.get(3));
        ctx.txVoid(() -> ctx.bean(LinkedTestRepository.class).replaceSuite(project, "unit", List.of(
                new LinkedTestRepository.LinkedTest(stored.get(1).id(), "unit", "pkg.A.t()", "junit5", null, false)), "claude:a", T0));

        assertThat(catalog.casePage(project, withoutTest(null), 0, 10)).extracting(Case::caseNo).containsExactly(1L, 4L, 5L);
        assertThat(catalog.casePage(project, withoutTest(null), 1, 1)).extracting(Case::caseNo).containsExactly(4L);
        assertThat(catalog.casePage(project, withoutTest(milestone), 0, 10)).extracting(Case::caseNo).containsExactly(1L, 4L);
        assertThat(catalog.casePage(project, withoutTest(later), 0, 10)).isEmpty();
    }

    private static CaseFilter withoutTest(@Nullable String milestoneId) {
        return new CaseFilter(milestoneId, List.of(), List.of(TestCaseState.ACTIVE), List.of(), null, List.of(), true, null,
                false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9976")
    @Test
    @DisplayName("the cases that check a specification are paged, and a text is looked for in the id, title and purpose only")
    void casesOfASpecificationAndByText() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null),
                testCase(3, "junit5", TestCaseState.RETIRED, null));
        String spec = new Seed(ctx).spec(ctx.bean(ProjectRepository.class).findById(ProjectId.of(project)).orElseThrow(), 1, "a spec", T0)
                .id().value();
        TestScopeRepository links = ctx.bean(TestScopeRepository.class);
        // the first case checks two items of the specification: it is found once
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("SPEC", spec);
        ctx.txVoid(() -> List.of(stored.getFirst(), stored.getFirst(), stored.getLast()).forEach(c -> links.insertLink(
                new TestScopeRepository.Link(project, "SPEC", spec, links.nextLinkNo(project, owner), null,
                        TestSelectorMode.INCLUDE, TestPatternKind.CASE, c.id(), null, null, null, null, "claude:a", T0))));

        assertThat(catalog.casePage(project, new CaseFilter(null, List.of(), List.of(), List.of(), spec, List.of(), false, null,
                false), 0, 10))
                .extracting(Case::caseNo).containsExactly(1L, 3L);
        assertThat(catalog.casePage(project, new CaseFilter(null, List.of(), List.of(TestCaseState.ACTIVE), List.of(), spec,
                List.of(), false, null,
                false), 0, 10))
                .extracting(Case::caseNo).containsExactly(1L);
        assertThat(catalog.casePage(project, new CaseFilter(null, List.of(), List.of(), List.of(), null, List.of(), false,
                "PURPOSE 2", false), 0, 10))
                .extracting(Case::caseNo).containsExactly(2L);
        assertThat(catalog.casePage(project, new CaseFilter(null, List.of(), List.of(), List.of(), null, List.of(), false,
                "pkg.Suite", false), 0, 10))
                .as("the reference of an earlier release").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7462")
    @Test
    @DisplayName("the links of a milestone are listed by case and found one by one; the enabled active cases of a milestone leave "
            + "out disabled links and retired cases; the milestones of several cases are grouped by case")
    void milestoneLinks() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null),
                testCase(3, "junit5", TestCaseState.RETIRED, null));
        link(milestone, false, stored.get(1), stored.get(0), stored.get(2));
        link(later, true, stored.get(0));

        assertThat(catalog.milestoneLinks(project, milestone).keySet()).containsExactly(stored.get(0).id(), stored.get(1).id(),
                stored.get(2).id());
        assertThat(catalog.findMilestoneLink(project, stored.get(0).id(), later)).contains(new MilestoneLink(project, stored.get(0).id(),
                later, true, 0, Seed.ALICE.value(), T0));
        assertThat(catalog.findMilestoneLink(project, stored.get(1).id(), later)).isEmpty();
        assertThat(catalog.enabledCasesOfMilestone(project, milestone)).extracting(Case::id).containsExactly(stored.get(0).id(),
                stored.get(1).id());
        assertThat(catalog.enabledCasesOfMilestone(project, later)).isEmpty();
        assertThat(catalog.scopeCandidatesOfMilestone(project, milestone)).containsExactly(candidate(stored.get(0)),
                candidate(stored.get(1)));
        assertThat(catalog.scopeCandidatesOfMilestone(project, later)).isEmpty();
        assertThat(catalog.scopeCandidatesOfRule(project, milestone, TestPatternKind.CASE, stored.get(1).id()))
                .containsExactly(candidate(stored.get(1)));
        assertThat(catalog.scopeCandidatesOfRule(project, milestone, TestPatternKind.CASE, stored.get(2).id())).isEmpty();
        assertThat(catalog.scopeCandidatesOfRule(project, milestone, TestPatternKind.KIND, "UNIT"))
                .containsExactly(candidate(stored.get(0)), candidate(stored.get(1)));
        assertThat(catalog.scopeCandidatesOfRule(project, milestone, TestPatternKind.KIND, "INT")).isEmpty();
        assertThat(catalog.scopeCandidatesOfRule(project, milestone, TestPatternKind.TAG, "SMOKE")).isEmpty();
        TestTagRepository tags = ctx.bean(TestTagRepository.class);
        ctx.txVoid(() -> {
            tags.insert(new TestTagRepository.Tag(project, "SMOKE", "smoke", TestTagState.RETIRED, 0, Seed.ALICE.value(), T0));
            tags.attach(List.of(new TestTagRepository.CaseTag(project, stored.get(1).id(), "SMOKE"),
                    new TestTagRepository.CaseTag(project, stored.get(2).id(), "SMOKE")));
        });
        assertThat(catalog.scopeCandidatesOfRule(project, milestone, TestPatternKind.TAG, "SMOKE"))
                .as("the enabled active cases that carry the tag, whatever its state").containsExactly(candidate(stored.get(1)));
        ctx.txVoid(() -> {
            tags.insert(new TestTagRepository.Tag(project, "FAST", "fast", TestTagState.ACTIVE, 0, Seed.ALICE.value(), T0));
            tags.attach(List.of(new TestTagRepository.CaseTag(project, stored.get(1).id(), "FAST")));
        });
        assertThat(catalog.casePage(project, new CaseFilter(null, List.of(), List.of(), List.of(), null, List.of("SMOKE", "FAST"),
                false, null, false), 0, 10))
                .as("a case that carries both tags is listed once").extracting(Case::id)
                .containsExactly(stored.get(1).id(), stored.get(2).id());
        assertThat(catalog.scopeCandidatesOfRule(project, later, TestPatternKind.TAG, "SMOKE")).isEmpty();
        Map<String, List<CaseMilestone>> byCase = catalog.milestonesByCases(project, List.of(stored.get(0).id(), stored.get(1).id()));
        assertThat(byCase.get(stored.get(0).id())).extracting(CaseMilestone::milestoneId, CaseMilestone::disabled)
                .containsExactly(tuple(milestone, false), tuple(later, true));
        assertThat(byCase.get(stored.get(1).id())).extracting(CaseMilestone::milestoneId).containsExactly(milestone);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9977")
    @Test
    @DisplayName("a case is unlinked from a milestone once; the other cases and the other milestone keep their links")
    void aCaseIsUnlinked() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null));
        link(milestone, false, stored.toArray(Case[]::new));
        link(later, false, stored.getFirst());

        assertThat(ctx.tx(() -> catalog.unlinkCases(project, milestone, List.of(stored.getFirst().id())))).isEqualTo(1);
        assertThat(ctx.tx(() -> catalog.unlinkCases(project, milestone, List.of(stored.getFirst().id())))).isZero();
        assertThat(catalog.milestoneLinks(project, milestone)).containsOnlyKeys(stored.get(1).id());
        assertThat(catalog.milestoneLinks(project, later)).containsOnlyKeys(stored.get(0).id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9978")
    @Test
    @DisplayName("a rename alias is recorded once per old case: an old case that has one keeps it, the count is of the new ones, and the "
            + "aliases are one insert that skips a taken key with no read before it")
    void aliasesAreRecordedOnce() {
        ThreeCases cases = threeCases();
        assertThat(ctx.tx(() -> catalog.insertAliases(project,
                List.of(new TestCaseRepository.Alias(cases.one(), cases.two())), "claude:a", T0))).isEqualTo(1);
        ctx.spy().clear();

        int inserted = ctx.tx(() -> catalog.insertAliases(project, List.of(new TestCaseRepository.Alias(cases.one(), cases.three()),
                new TestCaseRepository.Alias(cases.two(), cases.three())), "claude:a", T0));

        List<String> written = List.copyOf(ctx.spy().statements());

        assertThat(inserted).isEqualTo(1);
        assertThat(written).filteredOn(sql -> sql.contains("test_case_alias")).singleElement()
                .satisfies(sql -> assertThat(sql).startsWith("INSERT INTO test_case_alias").contains("ON CONFLICT"));
        assertThat(catalog.aliasesOf(project, List.of(cases.one(), cases.two())))
                .containsOnly(Map.entry(cases.one(), cases.two()), Map.entry(cases.two(), cases.three()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10469")
    @Test
    @DisplayName("the renames of a case are found from both sides once each, oldest first, by two lookups that each use their index "
            + "and no OR of them")
    void theRenamesOfACaseAreTwoLookups() {
        ThreeCases cases = threeCases();
        ctx.txVoid(() -> catalog.insertAliases(project, List.of(new TestCaseRepository.Alias(cases.one(), cases.two())), "claude:a",
                T0));
        ctx.txVoid(() -> catalog.insertAliases(project, List.of(new TestCaseRepository.Alias(cases.two(), cases.three())), "claude:a",
                T0.plusSeconds(1)));
        ctx.spy().clear();

        assertThat(catalog.aliasesByCase(project, cases.two()))
                .extracting(TestCaseRepository.CaseAlias::oldCaseId, TestCaseRepository.CaseAlias::newCaseId)
                .containsExactly(tuple(cases.one(), cases.two()), tuple(cases.two(), cases.three()));
        assertThat(catalog.aliasesByCase(project, cases.three())).extracting(TestCaseRepository.CaseAlias::oldCaseId)
                .containsExactly(cases.two());
        assertThat(ctx.spy().statements()).filteredOn(sql -> sql.contains("test_case_alias")).allSatisfy(sql -> assertThat(sql)
                .contains("UNION ALL").doesNotContain(" OR "));
    }
}
