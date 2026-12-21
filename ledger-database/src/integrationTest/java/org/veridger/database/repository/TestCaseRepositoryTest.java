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
import org.veridger.database.repository.TestCaseRepository.Case;
import org.veridger.database.repository.TestCaseRepository.CaseMilestone;
import org.veridger.database.repository.TestCaseRepository.MilestoneLink;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.Sha256;

/** The test case catalog of a project: its cases found by id, reference hash and prior id, changed under their version, and linked to milestones. */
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
        return new Case(code + "-TC-UNIT-" + String.format(Locale.ROOT, "%04d", n), project, "UNIT", n, n, "case " + n, "purpose " + n,
                null, null, null, TestCasePriority.P2, ref, hash, hash, framework, "src/Suite.java", null, priorId, state, 0,
                Seed.ALICE.value(), T0, Seed.ALICE.value(), T0);
    }

    private List<Case> insert(Case... cases) {
        ctx.txVoid(() -> catalog.insertCases(List.of(cases)));
        return List.of(cases);
    }

    private void link(String milestoneId, boolean disabled, Case... cases) {
        ctx.txVoid(() -> catalog.linkCases(Arrays.stream(cases).map(c -> new MilestoneLink(project, c.id(), milestoneId,
                disabled, 0, Seed.ALICE.value(), T0)).toList()));
    }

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

    @Test
    @DisplayName("the active cases of a project are listed in case order and its frameworks once each in name order")
    void activeCasesAndFrameworks() {
        List<Case> stored = insert(testCase(3, "junit5", TestCaseState.ACTIVE, null), testCase(1, "pytest", TestCaseState.ACTIVE, null),
                testCase(2, "junit5", TestCaseState.RETIRED, null), testCase(4, null, TestCaseState.ACTIVE, null));

        assertThat(catalog.activeCasesOfProject(project)).extracting(Case::caseNo).containsExactly(1L, 3L, 4L);
        assertThat(catalog.frameworks(project)).containsExactly("junit5", "pytest");
        assertThat(stored).hasSize(4);
    }

    @Test
    @DisplayName("a case is changed only at the version it was read at, and its version then moves on")
    void aCaseIsChangedUnderItsVersion() {
        Case stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null)).getFirst();
        Case changed = new Case(stored.id(), project, "UNIT", 1, 1, "renamed", "a new purpose", "pre", "steps", "expected",
                TestCasePriority.P1, null, null, "manual:" + stored.id(), null, null, "smoke", null, TestCaseState.RETIRED, 0,
                Seed.ALICE.value(), T0, Seed.BOB.value(), T0.plusSeconds(60));

        assertThat(ctx.tx(() -> catalog.updateCase(changed, 1))).isFalse();
        assertThat(ctx.tx(() -> catalog.updateCase(changed, 0))).isTrue();
        assertThat(ctx.tx(() -> catalog.updateCase(changed, 0))).isFalse();

        Case read = catalog.findCase(stored.id()).orElseThrow();
        assertThat(read).usingRecursiveComparison().ignoringFields("version").isEqualTo(changed);
        assertThat(read.version()).isEqualTo(1);
    }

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
        Map<String, List<CaseMilestone>> byCase = catalog.milestonesByCases(project, List.of(stored.get(0).id(), stored.get(1).id()));
        assertThat(byCase.get(stored.get(0).id())).extracting(CaseMilestone::milestoneId, CaseMilestone::disabled)
                .containsExactly(tuple(milestone, false), tuple(later, true));
        assertThat(byCase.get(stored.get(1).id())).extracting(CaseMilestone::milestoneId).containsExactly(milestone);
    }

    @Test
    @DisplayName("a case is unlinked from a milestone once, and several at a time; the other milestone keeps its links")
    void casesAreUnlinked() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null),
                testCase(3, "junit5", TestCaseState.ACTIVE, null));
        link(milestone, false, stored.toArray(Case[]::new));
        link(later, false, stored.getFirst());

        assertThat(ctx.tx(() -> catalog.unlinkCase(project, stored.getFirst().id(), milestone))).isTrue();
        assertThat(ctx.tx(() -> catalog.unlinkCase(project, stored.getFirst().id(), milestone))).isFalse();
        assertThat(ctx.tx(() -> catalog.unlinkCases(project, milestone, List.of(stored.get(1).id(), stored.get(2).id(), "none"))))
                .isEqualTo(2);
        assertThat(catalog.milestoneLinks(project, milestone)).isEmpty();
        assertThat(catalog.milestoneLinks(project, later)).containsOnlyKeys(stored.get(0).id());
    }

    @Test
    @DisplayName("a rename alias is recorded once per old case: an old case that has one keeps it, the count is of the new ones, and each alias is one insert that skips a taken key with no read before it")
    void aliasesAreRecordedOnce() {
        List<Case> stored = insert(testCase(1, "junit5", TestCaseState.ACTIVE, null), testCase(2, "junit5", TestCaseState.ACTIVE, null),
                testCase(3, "junit5", TestCaseState.ACTIVE, null));
        String one = stored.get(0).id();
        String two = stored.get(1).id();
        String three = stored.get(2).id();
        assertThat(ctx.tx(() -> catalog.insertAliases(project, List.of(new TestCaseRepository.Alias(one, two)), "claude:a", T0)))
                .isEqualTo(1);
        ctx.spy().clear();

        int inserted = ctx.tx(() -> catalog.insertAliases(project, List.of(new TestCaseRepository.Alias(one, three),
                new TestCaseRepository.Alias(two, three)), "claude:a", T0));

        List<String> written = List.copyOf(ctx.spy().statements());

        assertThat(inserted).isEqualTo(1);
        assertThat(written).filteredOn(sql -> sql.contains("test_case_alias")).hasSize(2)
                .allSatisfy(sql -> assertThat(sql).startsWith("INSERT INTO test_case_alias").contains("ON CONFLICT"));
        assertThat(catalog.aliasesOf(project, List.of(one, two))).containsOnly(Map.entry(one, two), Map.entry(two, three));
    }
}
