// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.LinkedTestRepository.Conflict;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.Project;
import org.veridger.testing.Waits;

/** The test method of each case: replaced suite by suite, and never two methods for one case. */
@VeridgerKind("INT")
@DatabaseTest
class LinkedTestRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.123456Z");

    private LedgerTestContext ctx;
    private JdbcClient jdbc;
    private LinkedTestRepository tests;
    private String project;
    private List<String> ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        jdbc = context.jdbc();
        tests = context.bean(LinkedTestRepository.class);
        Project created = new Seed(context).project();
        project = created.id().value();
        ids = new TestCaseRows(jdbc, created, T0).cases(4);
    }

    private LinkedTest test(int caseIndex, String suite, String name) {
        return new LinkedTest(ids.get(caseIndex), suite, name, "junit5", "src/A.java", false);
    }

    private List<Conflict> replace(String suite, LinkedTest... wanted) {
        return ctx.tx(() -> tests.replaceSuite(project, suite, List.of(wanted), "claude:a", T0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9950")
    @Test
    @DisplayName("a sync replaces the tests of its own suite and leaves those of the others; one method may check several cases")
    void aSuiteIsReplaced() {
        LinkedTest disabled = new LinkedTest(ids.get(1), "unit", "pkg.A.one()", null, null, true);
        assertThat(replace("unit", disabled, test(0, "unit", "pkg.A.one()"))).isEmpty();
        assertThat(replace("e2e", test(2, "e2e", "pkg.E.flow()"))).isEmpty();

        assertThat(tests.ofSuite(project, "unit")).containsExactly(test(0, "unit", "pkg.A.one()"), disabled);

        assertThat(replace("unit", test(0, "unit", "pkg.A.renamed()"), test(3, "unit", "pkg.A.two()"))).isEmpty();

        assertThat(tests.ofCases(project, ids)).containsOnly(Map.entry(ids.get(0), test(0, "unit", "pkg.A.renamed()")),
                Map.entry(ids.get(2), test(2, "e2e", "pkg.E.flow()")), Map.entry(ids.get(3), test(3, "unit", "pkg.A.two()")));
        assertThat(replace("unit")).isEmpty();
        assertThat(tests.ofSuite(project, "unit")).isEmpty();
        assertThat(tests.ofSuite(project, "e2e")).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9951")
    @Test
    @DisplayName("a case that another suite gave another method is a conflict, before the sync and in it; the same method moves to the "
            + "new suite")
    void anotherMethodIsAConflict() {
        LinkedTest held = test(0, "unit", "pkg.A.one()");
        LinkedTest moved = test(1, "unit", "pkg.A.two()");
        replace("unit", held, moved);
        LinkedTest other = test(0, "e2e", "pkg.E.flow()");
        LinkedTest same = test(1, "e2e", "pkg.A.two()");

        assertThat(tests.conflicts(project, "e2e", List.of(other, same))).containsExactly(new Conflict(other, held));
        assertThat(tests.conflicts(project, "unit", List.of(test(0, "unit", "pkg.A.renamed()")))).isEmpty();
        assertThat(replace("e2e", other, same)).containsExactly(new Conflict(other, held));

        assertThat(tests.ofCases(project, ids)).containsOnly(Map.entry(ids.get(0), held), Map.entry(ids.get(1), same));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9952")
    @Test
    @DisplayName("two methods for one case in one sync are a conflict; the same method twice is not")
    void twoMethodsInOneSync() {
        LinkedTest first = test(0, "unit", "pkg.A.one()");
        LinkedTest second = test(0, "unit", "pkg.A.two()");

        assertThat(replace("unit", first, second)).containsExactly(new Conflict(second, first));
        assertThat(replace("unit", first, first)).isEmpty();
        assertThat(tests.ofSuite(project, "unit")).containsExactly(first);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9953")
    @Test
    @DisplayName("a sync that meets a link another suite is writing waits for it and then finds the conflict")
    void twoSuitesAtTheSameTime() throws Exception {
        LinkedTest first = test(0, "unit", "pkg.A.one()");
        LinkedTest second = test(0, "e2e", "pkg.E.flow()");
        Future<List<Conflict>> e2e = ctx.tx(() -> {
            assertThat(tests.replaceSuite(project, "unit", List.of(first), "claude:a", T0)).isEmpty();
            return Parallel.startBehind(jdbc, () -> replace("e2e", second));
        });

        assertThat(e2e.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).containsExactly(new Conflict(second, first));
        assertThat(tests.ofCases(project, ids)).containsExactly(Map.entry(ids.getFirst(), first));
    }
}
