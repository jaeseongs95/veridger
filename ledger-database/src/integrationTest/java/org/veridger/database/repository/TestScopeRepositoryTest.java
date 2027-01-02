// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestScopeRepository.Link;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;

/** The links of records to the test cases that check them, and the test scope of an issue or a task kept per milestone. */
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
    private LedgerTestContext context;
    private Owner issue;
    private Owner task;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        this.context = context;
        scopes = context.bean(TestScopeRepository.class);
        spy = context.spy();
        Project created = new Seed(context).project();
        jdbc = context.jdbc();
        rows = new TestCaseRows(jdbc, created, T0);
        project = created.id().value();
        milestone = rows.milestone("1.0", 1);
        issue = new Owner("ISSUE", created.code().value() + "-I-0001");
        task = new Owner("TASK", created.code().value() + "-T-0001");
    }

    private Link link(Owner owner, int number, TestSelectorMode mode, TestPatternKind kind, String pattern) {
        return new Link(project, owner.entity(), owner.id(), number, milestone, mode, kind, pattern, null, null, null, null,
                "user:owner", T0);
    }

    /** The link of a record that has no milestone of its own, naming one case for the item {@code itemKey}, if any. */
    private Link caseLink(Owner owner, int number, String caseId, @Nullable String itemKey) {
        return new Link(project, owner.entity(), owner.id(), number, null, TestSelectorMode.INCLUDE, TestPatternKind.CASE, caseId,
                itemKey, itemKey == null ? null : "the item " + itemKey, null, null, "claude:a", T0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7476")
    @Test
    @DisplayName("the links of an owner read back whole in their order; the next number follows the highest one, 1 without any; "
            + "a link is removed by its number once")
    void linksOfAnOwner() {
        assertThat(scopes.nextLinkNo(project, issue)).isEqualTo(1);
        Link second = link(issue, 2, TestSelectorMode.EXCLUDE, TestPatternKind.CASE, "ACME-TC-UNIT-0007");
        Link first = link(issue, 1, TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        Link ofTask = link(task, 1, TestSelectorMode.INCLUDE, TestPatternKind.TAG, "smoke");
        for (Link each : List.of(second, first, ofTask)) {
            scopes.insertLink(each);
        }

        assertThat(scopes.links(project, issue)).containsExactly(first, second);
        assertThat(scopes.nextLinkNo(project, issue)).isEqualTo(3);
        assertThat(scopes.nextLinkNo(project, task)).isEqualTo(2);
        assertThat(scopes.linksOfMilestone(project, milestone)).containsExactly(entry(issue, List.of(first, second)),
                entry(task, List.of(ofTask)));
        assertThat(scopes.linksOfMilestone(project, rows.milestone("2.0", 2))).isEmpty();
        assertThat(scopes.linksOfCases(project, List.of("ACME-TC-UNIT-0007", "smoke"))).containsExactly(second);
        assertThat(scopes.linkedCases(project)).as("an excluding link names no case that a record checks").isEmpty();
        assertThat(scopes.membersAmong(new Owner(second.ownerEntity(), second.ownerId()), List.of("ACME-TC-UNIT-0007")))
                .as("a rule that names a case does not put it into the scope").isEmpty();

        assertThat(scopes.deleteLink(project, issue, 1)).isTrue();
        assertThat(scopes.deleteLink(project, issue, 1)).isFalse();
        assertThat(scopes.links(project, issue)).containsExactly(second);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9979")
    @Test
    @DisplayName("a link of a case to a specification is read from the case and from the specification, and by the kind of record "
            + "in the project; an item moves with carry")
    void aLinkIsReadFromBothSides() {
        List<String> ids = rows.cases(2);
        Owner login = new Owner("SPEC", issue.id().replace("-I-", "-S-"));
        Owner logout = new Owner("SPEC", login.id().replace("0001", "0002"));
        Link loginFirst = caseLink(login, 1, ids.get(0), "k1");
        Link logoutFirst = caseLink(logout, 1, ids.get(0), null);
        Link logoutSecond = caseLink(logout, 2, ids.get(1), null);
        for (Link each : List.of(logoutSecond, loginFirst, logoutFirst)) {
            scopes.insertLink(each);
        }

        assertThat(scopes.linksOfCases(project, ids)).containsExactly(loginFirst, logoutFirst, logoutSecond);
        assertThat(scopes.linksOfCases("other", ids)).isEmpty();
        assertThat(scopes.linksOf(project, "SPEC", List.of(login.id(), logout.id(), "none"))).containsExactly(
                entry(login, List.of(loginFirst)), entry(logout, List.of(logoutFirst, logoutSecond)));
        assertThat(scopes.linksOfProject(project, List.of("SPEC"))).containsOnlyKeys(login, logout);
        assertThat(scopes.linksOfProject(project, List.of("ADR"))).isEmpty();
        assertThat(scopes.linkedCases(project)).containsExactly(ids.get(0), ids.get(1));

        assertThat(scopes.carry(project, login, 1, "k2", "the item k2", "k1")).isTrue();
        assertThat(scopes.carry(project, login, 9, "k2", "the item k2", "k1")).isFalse();
        assertThat(scopes.links(project, login)).singleElement().satisfies(l -> {
            assertThat(l.itemKey()).isEqualTo("k2");
            assertThat(l.itemText()).isEqualTo("the item k2");
            assertThat(l.carriedFrom()).isEqualTo("k1");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10375")
    @Test
    @DisplayName("a work rule of a rule set for all projects is linked in each project apart: the links of each are numbered "
            + "from 1 and are read, carried and removed only in their project")
    void eachProjectKeepsItsLinksOfASharedRule() {
        String other = new Seed(context).project().id().value();
        Owner rule = new Owner("RULE", "ALL-R-0001");
        Link own = caseLink(rule, 1, rows.cases(1).getFirst(), null);
        Link theirs = new Link(other, "RULE", rule.id(), 1, null, TestSelectorMode.INCLUDE, TestPatternKind.CASE,
                "OTHER-TC-UNIT-0001", null, null, null, 4L, "claude:b", T0);
        scopes.insertLink(own);
        scopes.insertLink(theirs);

        assertThat(scopes.links(project, rule)).containsExactly(own);
        assertThat(scopes.links(other, rule)).containsExactly(theirs);
        assertThat(scopes.linksOf(other, "RULE", List.of(rule.id()))).containsExactly(entry(rule, List.of(theirs)));
        assertThat(scopes.nextLinkNo(project, rule)).isEqualTo(2);
        assertThat(scopes.carry(other, rule, 1, "k1", "the item k1", null)).isTrue();
        assertThat(scopes.links(project, rule)).containsExactly(own);

        assertThat(scopes.deleteLink(project, rule, 1)).isTrue();
        assertThat(scopes.links(project, rule)).isEmpty();
        assertThat(scopes.links(other, rule)).singleElement().extracting(Link::itemKey).isEqualTo("k1");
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
        assertThat(scopes.ownersOfCases(project, List.of(ids.get(3)))).containsExactly(entry(ids.get(3), List.of(issue)));
        assertThat(scopes.ownersOfCases(project, List.of(ids.get(2)))).isEmpty();

        scopes.removeMember(issue, ids.get(1));
        assertThat(scopes.members(issue)).containsExactly(ids.get(3));

        scopes.replaceMembers(issue, project, milestone, List.of());
        assertThat(scopes.members(issue)).isEmpty();
        assertThat(scopes.memberCount(issue)).isZero();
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
        assertThat(scopes.membersOfMilestone(project, milestone, ids)).isEmpty();
        assertThat(scopes.membersOfMilestone(project, later, ids)).containsExactly(entry(task, List.of(ids.get(1), ids.get(2))));
    }

    /** The members of the task with the place of their row, which changes when a row is written again. */
    private List<String> rowVersions() {
        return jdbc.sql("SELECT case_id || ' ' || CAST(ctid AS TEXT) FROM test_scope_member WHERE owner_id = ? "
                + "ORDER BY case_id").param(task.id()).query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7479")
    @Test
    @DisplayName("the owners of each case are found in the project, by case; the members of a milestone are grouped by owner")
    void ownersOfACase() {
        List<String> ids = rows.cases(2);
        String later = rows.milestone("2.0", 2);
        scopes.replaceMembers(issue, project, milestone, ids);
        scopes.replaceMembers(task, project, later, List.of(ids.getFirst()));

        assertThat(scopes.ownersOfCases(project, ids)).containsExactly(entry(ids.get(0), List.of(issue, task)),
                entry(ids.get(1), List.of(issue)));
        assertThat(scopes.membersOfMilestone(project, milestone, ids)).containsExactly(entry(issue, List.of(ids.get(0), ids.get(1))));
        assertThat(scopes.membersOfMilestone(project, later, ids)).containsExactly(entry(task, List.of(ids.get(0))));
        assertThat(scopes.membersOfMilestone("other", milestone, ids)).as("the milestone is read in its project only").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7480")
    @Test
    @DisplayName("a case leaves the scopes of one milestone and stays in those of another")
    void aCaseLeavesTheScopes() {
        List<String> ids = rows.cases(2);
        String later = rows.milestone("2.0", 2);
        scopes.replaceMembers(issue, project, milestone, ids);
        scopes.replaceMembers(task, project, later, ids);

        scopes.removeCaseFromMilestone(project, milestone, ids.get(0));
        assertThat(scopes.members(issue)).containsExactly(ids.get(1));
        assertThat(scopes.members(task)).containsExactly(ids.get(0), ids.get(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10771")
    @Test
    @DisplayName("the links that match one case are read by their pattern, those of another milestone or case left, and no other link "
            + "of the milestone is read; a holder is one whose links read the milestone")
    void theLinksOfOneCase() {
        List<String> ids = rows.cases(2);
        String later = rows.milestone("2.0", 2);
        Owner other = new Owner("TASK", task.id().substring(0, task.id().length() - 1) + "2");
        Link byNumber = link(issue, 1, TestSelectorMode.EXCLUDE, TestPatternKind.CASE, ids.getFirst());
        Link byKind = link(issue, 2, TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        Link byTag = link(task, 1, TestSelectorMode.INCLUDE, TestPatternKind.TAG, "SMOKE");
        for (Link each : List.of(byNumber, byKind, byTag, link(task, 2, TestSelectorMode.INCLUDE, TestPatternKind.TAG, "SLOW"),
                link(task, 3, TestSelectorMode.INCLUDE, TestPatternKind.CASE, ids.get(1)))) {
            scopes.insertLink(each);
        }
        for (int i = 4; i < 3000; i++) {
            scopes.insertLink(link(task, i, TestSelectorMode.INCLUDE, TestPatternKind.CASE, "ACME-TC-UNIT-" + (10_000 + i)));
        }
        jdbc.sql("ANALYZE test_link").update();

        context.txVoid(() -> {
            // the connection may still hold the counts of the transactions before this one
            long before = linksRead();
            assertThat(scopes.linksMatching(project, milestone, ids.getFirst(), "UNIT", List.of("SMOKE")))
                    .containsExactly(entry(issue, List.of(byNumber, byKind)), entry(task, List.of(byTag)));
            assertThat(linksRead() - before).isEqualTo(3L);
        });
        assertThat(scopes.linksMatching(project, later, ids.getFirst(), "UNIT", List.of())).isEmpty();

        scopes.replaceMembers(issue, project, milestone, ids);
        scopes.replaceMembers(other, project, milestone, ids);
        assertThat(scopes.holdersWithLinks(project, milestone, ids.getFirst())).containsExactly(issue);
        assertThat(scopes.holdersWithLinks(project, later, ids.getFirst())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB08")
    @Test
    @DisplayName("the links of no kind of record are none, and nothing is asked for them")
    void noKindOfRecordHasNoLink() {
        spy.clear();

        assertThat(scopes.linksOfProject(project, List.of())).isEmpty();
        assertThat(spy.statements()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB09")
    @Test
    @DisplayName("more tags than one statement takes match their links all the same, each once and in the order of the owner and of "
            + "their number")
    void manyTagsAreReadInParts() {
        String id = rows.cases(1).getFirst();
        Link byNumber = link(issue, 2, TestSelectorMode.INCLUDE, TestPatternKind.CASE, id);
        Link byLastTag = link(issue, 1, TestSelectorMode.INCLUDE, TestPatternKind.TAG, "t-69999");
        Link byFirstTag = link(task, 1, TestSelectorMode.INCLUDE, TestPatternKind.TAG, "t-0");
        for (Link each : List.of(byNumber, byLastTag, byFirstTag)) {
            scopes.insertLink(each);
        }

        assertThat(scopes.linksMatching(project, milestone, id, "UNIT",
                IntStream.range(0, 70_000).mapToObj(n -> "t-" + n).toList()))
                .containsExactly(entry(issue, List.of(byLastTag, byNumber)), entry(task, List.of(byFirstTag)));
    }

    /** The rows of test_link that this connection has read since its counts were last handed on. */
    private long linksRead() {
        return jdbc.sql("SELECT COALESCE(idx_tup_fetch, 0) + seq_tup_read FROM pg_stat_xact_user_tables "
                + "WHERE relname = 'test_link'").query(Long.class).single();
    }
}
