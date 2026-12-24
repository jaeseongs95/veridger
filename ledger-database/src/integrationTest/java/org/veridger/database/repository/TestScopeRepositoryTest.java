// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.repository.TestScopeRepository.Selector;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;

/** The test scope of an issue or a task: its selectors and the test cases they select, kept per milestone. */
@VeridgerKind("INT")
@DatabaseTest
class TestScopeRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.123456Z");

    private TestScopeRepository scopes;
    private TestCaseRows rows;
    private JdbcClient jdbc;
    private RecordingDataSource spy;
    private String project;
    private String milestone;
    private Owner issue;
    private Owner task;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        scopes = context.bean(TestScopeRepository.class);
        spy = context.spy();
        Project created = new Seed(context).project();
        jdbc = context.bean(JdbcClient.class);
        rows = new TestCaseRows(jdbc, created, T0);
        project = created.id().value();
        milestone = rows.milestone("1.0", 1);
        issue = new Owner("ISSUE", created.code().value() + "-I-0001");
        task = new Owner("TASK", created.code().value() + "-T-0001");
    }

    private Selector selector(Owner owner, int number, TestSelectorMode mode, TestPatternKind kind, String pattern) {
        return new Selector(project, owner.entity(), owner.id(), number, milestone, mode, kind, pattern, "user:owner", T0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7476")
    @Test
    @DisplayName("the selectors of an owner read back whole in their order; the next number follows the highest one, 1 without any; "
            + "a selector is removed by its number once")
    void selectorsOfAnOwner() {
        assertThat(scopes.nextSelectorNo(issue)).isEqualTo(1);
        Selector second = selector(issue, 2, TestSelectorMode.EXCLUDE, TestPatternKind.CASE, "ACME-TC-UNIT-0007");
        Selector first = selector(issue, 1, TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        Selector ofTask = selector(task, 1, TestSelectorMode.INCLUDE, TestPatternKind.TAG, "smoke");
        for (Selector each : List.of(second, first, ofTask)) {
            scopes.insertSelector(each);
        }

        assertThat(scopes.selectors(issue)).containsExactly(first, second);
        assertThat(scopes.nextSelectorNo(issue)).isEqualTo(3);
        assertThat(scopes.nextSelectorNo(task)).isEqualTo(2);
        assertThat(scopes.selectorsOfMilestone(project, milestone)).containsExactly(entry(issue, List.of(first, second)),
                entry(task, List.of(ofTask)));
        assertThat(scopes.selectorsOfMilestone(project, rows.milestone("2.0", 2))).isEmpty();
        assertThat(scopes.selectorsOfCases(project, List.of("ACME-TC-UNIT-0007", "smoke"))).containsExactly(second);
        assertThat(scopes.membersAmong(new Owner(second.ownerEntity(), second.ownerId()), List.of("ACME-TC-UNIT-0007")))
                .as("a rule that names a case does not put it into the scope").isEmpty();

        assertThat(scopes.deleteSelector(issue, 1)).isTrue();
        assertThat(scopes.deleteSelector(issue, 1)).isFalse();
        assertThat(scopes.selectors(issue)).containsExactly(second);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7477")
    @Test
    @DisplayName("the members of an owner are replaced as a whole, in case order; an empty set leaves none; a member is added once and "
            + "removed by its case")
    void membersOfAnOwner() {
        List<String> ids = rows.cases(4);
        scopes.replaceMembers(issue, project, milestone, List.of(ids.get(2), ids.get(0)));
        assertThat(scopes.members(issue)).containsExactly(ids.get(0), ids.get(2));
        assertThat(scopes.memberCount(issue)).isEqualTo(2);

        scopes.replaceMembers(issue, project, milestone, List.of(ids.get(1)));
        assertThat(scopes.members(issue)).containsExactly(ids.get(1));

        spy.clear();
        scopes.addMember(issue, project, milestone, ids.get(3));
        scopes.addMember(issue, project, milestone, ids.get(3));
        assertThat(spy.statements()).as("one insert that skips a taken key per add, no read of the key before it")
                .filteredOn(sql -> sql.contains("test_scope_member")).hasSize(2)
                .allSatisfy(sql -> assertThat(sql).startsWith("INSERT INTO test_scope_member").contains("ON CONFLICT"));
        assertThat(scopes.members(issue)).containsExactly(ids.get(1), ids.get(3));

        scopes.removeMember(issue, ids.get(1));
        assertThat(scopes.members(issue)).containsExactly(ids.get(3));

        scopes.replaceMembers(issue, project, milestone, List.of());
        assertThat(scopes.members(issue)).isEmpty();
        assertThat(scopes.memberCount(issue)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7478")
    @Test
    @DisplayName("the members of an owner are paged after a case, at most as many as asked for")
    void membersArePaged() {
        List<String> ids = rows.cases(5);
        scopes.replaceMembers(task, project, milestone, ids);

        assertThat(scopes.memberPage(task, "", 2)).containsExactly(ids.get(0), ids.get(1));
        assertThat(scopes.memberPage(task, ids.get(1), 2)).containsExactly(ids.get(2), ids.get(3));
        assertThat(scopes.memberPage(task, ids.get(3), 2)).containsExactly(ids.get(4));
        assertThat(scopes.memberPage(task, ids.get(4), 2)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9992")
    @Test
    @DisplayName("a member that stays is not written again, and the members move with their owner to another milestone")
    void onlyTheDifferenceIsWritten() {
        List<String> ids = rows.cases(5);
        scopes.replaceMembers(task, project, milestone, ids.subList(0, 4));
        List<String> before = rowVersions();

        scopes.replaceMembers(task, project, milestone, ids.subList(1, 5));
        assertThat(scopes.members(task)).containsExactlyElementsOf(ids.subList(1, 5));
        assertThat(rowVersions()).hasSize(4).containsAll(before.subList(1, 4));

        String later = rows.milestone("2.0", 2);
        scopes.replaceMembers(task, project, later, ids.subList(1, 3));
        assertThat(scopes.membersOfMilestone(milestone)).isEmpty();
        assertThat(scopes.membersOfMilestone(later)).containsExactly(entry(task, Set.of(ids.get(1), ids.get(2))));
    }

    /** The members of the task with the place of their row, which changes when a row is written again. */
    private List<String> rowVersions() {
        return jdbc.sql("SELECT case_id || ' ' || CAST(ctid AS TEXT) FROM test_scope_member WHERE owner_id = ? "
                + "ORDER BY case_id").param(task.id()).query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7479")
    @Test
    @DisplayName("the owners of a case are found in the project, at most as many as asked for, and in a milestone; the members of a "
            + "milestone are grouped by owner")
    void ownersOfACase() {
        List<String> ids = rows.cases(2);
        String later = rows.milestone("2.0", 2);
        scopes.replaceMembers(issue, project, milestone, ids);
        scopes.replaceMembers(task, project, later, List.of(ids.getFirst()));

        assertThat(scopes.ownersOfCase(project, ids.get(0), 10)).containsExactly(issue, task);
        assertThat(scopes.ownersOfCase(project, ids.get(0), 1)).containsExactly(issue);
        assertThat(scopes.ownersOfCase(project, ids.get(1), 10)).containsExactly(issue);
        assertThat(scopes.ownersOfCaseInMilestone(project, later, ids.get(0))).containsExactly(task);
        assertThat(scopes.ownersOfCaseInMilestone(project, later, ids.get(1))).isEmpty();
        assertThat(scopes.membersOfMilestone(milestone)).containsExactly(entry(issue, Set.of(ids.get(0), ids.get(1))));
        assertThat(scopes.membersOfMilestone(later)).containsExactly(entry(task, Set.of(ids.get(0))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7480")
    @Test
    @DisplayName("a case leaves the scopes of one milestone, or every scope of its project")
    void aCaseLeavesTheScopes() {
        List<String> ids = rows.cases(2);
        String later = rows.milestone("2.0", 2);
        scopes.replaceMembers(issue, project, milestone, ids);
        scopes.replaceMembers(task, project, later, ids);

        scopes.removeCaseFromMilestone(project, milestone, ids.get(0));
        assertThat(scopes.members(issue)).containsExactly(ids.get(1));
        assertThat(scopes.members(task)).containsExactly(ids.get(0), ids.get(1));

        scopes.removeCaseFromProject(project, ids.get(1));
        assertThat(scopes.members(issue)).isEmpty();
        assertThat(scopes.members(task)).containsExactly(ids.get(0));
    }
}
