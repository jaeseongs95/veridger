// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.TestReadService.CaseRow;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseMigration.MigrationCase;
import org.veridger.application.write.TestCaseMigration.RenumberRequest;
import org.veridger.application.write.TestCaseMigration;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestStanding;
import org.veridger.testing.TestOwners;

/**
 * The renumbering of the cases of an earlier release whose kind is not the one of their source: what the new number takes over, what
 * stays with the old one, and that a request is carried out once and whole.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestCaseMigrationTest {

    private static final String MILESTONE = "15.1.0";
    private static final String CLOSED = "15.0.0";

    /** A case that has the test name of an earlier release, as an upgraded database holds it. */
    private static String earlierCase(Scenario s, String testRef, String... milestones) {
        String id = TestRuns.newCase(s, testRef, milestones).id();
        s.ctx().jdbc().sql("UPDATE test_case SET test_ref = :ref, test_ref_hash = :hash, test_ref_key = :hash WHERE id = :id")
                .param("ref", testRef).param("hash", "hash of " + testRef).param("id", id).update();
        return id;
    }

    private static List<MigrationCase> renumber(Scenario s, RenumberRequest... requests) {
        return s.bean(TestCaseMigration.class).renumber(s.projectId(), List.of(requests), TestOwners.OWNER);
    }

    private static CaseRow read(Scenario s, String caseId) {
        return Objects.requireNonNull(s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null,
                "case", caseId, null, null, null, null), Set.of()).testCase());
    }

    private static void specLink(Scenario s, String spec, String caseId) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(s.projectId(), "spec",
                spec, "add", null, null, null, "CASE", caseId, null, null, Scenario.REASON)));
    }

    private static TestReadService.View scopeOf(Scenario s, String task) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, MILESTONE, "links", task, null,
                null, null, null), Set.of());
    }

    private static List<HistoryEntry> history(Scenario s, HistoryEntity entity, String id) {
        return s.bean(HistoryRepository.class).findByEntityAndEntityIdOrderById(entity, id);
    }

    /** What a renumbering may change. */
    private record State(List<MigrationCase> cases, long caseCount, long links, long history) {

        private static State of(Scenario s) {
            return new State(s.bean(TestCaseMigration.class).migrationCases(s.projectId()), s.testCaseCountInProject(),
                    s.testCaseMilestoneCountInProject(), s.historyCount());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9904")
    @Test
    @DisplayName("the cases to move are the active ones that have a test name of an earlier release")
    void theCasesToMove(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String one = earlierCase(s, "org.shop.CartTest.adds()");
        TestRuns.newCase(s, "by hand");
        String retired = earlierCase(s, "org.shop.CartTest.gone()");
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                retired, 0L, null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null,
                Scenario.REASON));

        assertThat(s.bean(TestCaseMigration.class).migrationCases(s.projectId()))
                .containsExactly(new MigrationCase(one, "org.shop.CartTest.adds()"));
        Expect.fails(() -> s.bean(TestCaseMigration.class).migrationCases("no-such-project"), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9905")
    @Test
    @DisplayName("a new number takes the content, the test name, the specifications, the open milestones and the scopes; the old number is retired, points to the new one and keeps the closed milestone")
    void whatTheNewNumberTakesOver(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        s.ensureMilestone(CLOSED);
        String testRef = "org.shop.CartTest.adds()";
        String old = earlierCase(s, testRef, MILESTONE, CLOSED);
        s.ctx().txVoid(() -> s.bean(TestTagRepository.class).attach(List.of(
                new TestTagRepository.CaseTag(s.projectId(), old, TestRuns.tag(s, "slow")))));
        String other = TestRuns.newCase(s, "other", MILESTONE).id();
        String specId = s.newSpec("the cart adds").id();
        specLink(s, specId, old);
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, MILESTONE)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                TestRuns.rule(s, "task", task, null, "CASE", old), TestRuns.rule(s, "task", task, null, "CASE", other)));
        s.ctx().jdbc().sql("UPDATE milestone SET status = 'CLOSED' WHERE project_id = ? AND name = ?")
                .params(s.projectId(), CLOSED).update();
        CaseRow before = read(s, old);

        List<MigrationCase> after = renumber(s, new RenumberRequest(old, "INT"));

        String renumbered = s.code() + "-TC-INT-0001";
        assertThat(after).containsExactly(new MigrationCase(renumbered, testRef));
        CaseRow now = read(s, renumbered);
        assertThat(now.kind()).isEqualTo("INT");
        assertThat(List.of(now.title(), now.purpose(), now.state())).containsExactly(before.title(), before.purpose(), "ACTIVE");
        // the specification and the task whose link names the case: the links move to the new number
        assertThat(now.checks()).containsExactly(new TestReadService.CheckRef("spec", specId), new TestReadService.CheckRef("task", task))
                .isEqualTo(before.checks());
        CaseRow retired = read(s, old);
        assertThat(retired.state()).isEqualTo("RETIRED");
        assertThat(retired.checks()).isEmpty();
        assertThat(now.milestoneIds()).hasSize(1).doesNotContainAnyElementsOf(retired.milestoneIds());
        assertThat(retired.milestoneIds()).hasSize(1);
        assertThat(before.milestoneIds()).containsAll(now.milestoneIds()).containsAll(retired.milestoneIds());
        assertThat(s.bean(TestCaseRepository.class).aliasesOf(s.projectId(), List.of(old)))
                .containsExactly(Map.entry(old, renumbered));

        assertThat(Objects.requireNonNull(scopeOf(s, task).links()).links())
                .extracting(TestReadService.LinkRow::pattern).containsExactly(renumbered, other);
        assertThat(scopeOf(s, task).gaps()).extracting(TestReadService.GapRow::caseId)
                .containsExactlyInAnyOrder(renumbered, other);
        assertThat(history(s, HistoryEntity.TEST_CASE, old)).extracting(HistoryEntry::op)
                .endsWith(HistoryOp.EDIT, HistoryOp.UNLINK);
        assertThat(history(s, HistoryEntity.TEST_CASE, renumbered)).extracting(HistoryEntry::op)
                .containsExactly(HistoryOp.CREATE, HistoryOp.LINK);
        // the link of the specification names the new number, as one row of the specification
        assertThat(history(s, HistoryEntity.TEST_SCOPE, specId).getLast().op()).isEqualTo(HistoryOp.EDIT);
        assertThat(history(s, HistoryEntity.TEST_SCOPE, task).getLast().op()).isEqualTo(HistoryOp.EDIT);
        assertThat(before.tags()).containsExactly("SLOW");
        assertThat(now.tags()).as("the new number carries the tags").isEqualTo(before.tags());
        assertThat(retired.tags()).as("the old number keeps them").isEqualTo(before.tags());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10318")
    @Test
    @DisplayName("a renumbered case stands in its open milestone as it stood before, passed, failed or unstable, and the milestone counts it so; its earlier results, also those from before an earlier renumbering, still count when it passes on a retry again")
    void aRenumberedCaseStandsAsBefore(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String passed = earlierCase(s, "a::passed", MILESTONE);
        String failed = earlierCase(s, "a::failed", MILESTONE);
        String unstable = earlierCase(s, "a::unstable", MILESTONE);
        String twice = earlierCase(s, "a::twice", MILESTONE);
        TestRuns.publish(s, MILESTONE, "FAIL", "a::failed");
        TestRuns.publish(s, MILESTONE, "PASS", "a::unstable");
        TestRuns.publish(s, MILESTONE, "PASS", "a::unstable", "a::twice");
        TestRuns.publish(s, MILESTONE, "PASS", "a::unstable", "a::twice", "a::passed");
        passedOnRetries(s, unstable);
        passedOnRetries(s, twice);

        renumber(s, new RenumberRequest(passed, "INT"), new RenumberRequest(failed, "INT"), new RenumberRequest(unstable, "INT"),
                new RenumberRequest(twice, "INT"));

        String number = s.code() + "-TC-INT-000";
        String milestoneId = read(s, number + 1).milestoneIds().getFirst();
        TestStandings standings = s.bean(TestStandings.class);
        assertThat(standings.of(s.projectId(), milestoneId)).containsOnly(Map.entry(number + 1, TestStanding.MET),
                Map.entry(number + 2, TestStanding.FAIL), Map.entry(number + 3, TestStanding.UNSTABLE),
                Map.entry(number + 4, TestStanding.MET));
        assertThat(standings.milestoneCounts(s.projectId(), milestoneId)).isEqualTo(new TestStandings.MilestoneCounts(4, 2, 2, 0));

        renumber(s, new RenumberRequest(number + 4, "E2E"));
        String last = s.code() + "-TC-E2E-0001";
        assertThat(standings.of(s.projectId(), milestoneId)).containsEntry(last, TestStanding.MET);
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), null, MILESTONE,
                null, "linux", List.of(TestRuns.result(last, "PASS")), Scenario.REASON));
        passedOnRetries(s, last);

        assertThat(standings.of(s.projectId(), milestoneId)).as("the third pass on a retry")
                .containsEntry(last, TestStanding.UNSTABLE);
    }

    /** Makes every result that a case has under this number a pass on a retry. */
    private static void passedOnRetries(Scenario s, String caseId) {
        s.ctx().jdbc().sql("UPDATE test_result SET flaky_flag = 1 WHERE case_id = ?").param(caseId).update();
        s.ctx().jdbc().sql("UPDATE test_case_state SET flaky_flag = 1, non_ci_flaky_flag = 1 WHERE case_id = ?").param(caseId).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9906")
    @Test
    @DisplayName("the new numbers follow the order of the request in each kind, and the history has the rows case by case: each row is of the milestones that its case had when it was changed")
    void theOrderOfTheNumbersAndTheHistory(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        s.ensureMilestone(CLOSED);
        String one = earlierCase(s, "a::one", MILESTONE, CLOSED);
        String two = earlierCase(s, "a::two", MILESTONE);
        String three = earlierCase(s, "a::three");
        String specId = s.newSpec("checked").id();
        specLink(s, specId, one);
        s.ctx().jdbc().sql("UPDATE milestone SET status = 'CLOSED' WHERE project_id = ? AND name = ?")
                .params(s.projectId(), CLOSED).update();
        long before = s.ctx().jdbc().sql("SELECT MAX(id) FROM history").query(Long.class).single();

        renumber(s, new RenumberRequest(three, "INT"), new RenumberRequest(one, "E2E"), new RenumberRequest(two, "INT"));

        String newThree = s.code() + "-TC-INT-0001";
        String newOne = s.code() + "-TC-E2E-0001";
        String newTwo = s.code() + "-TC-INT-0002";
        assertThat(s.ctx().jdbc().sql("SELECT id FROM test_case WHERE project_id = ? AND state = 'ACTIVE' ORDER BY case_no")
                .params(s.projectId()).query(String.class).list()).containsExactly(newThree, newOne, newTwo);
        assertThat(s.ctx().jdbc().sql("SELECT h.entity_id || ' ' || h.op || ' ' || COALESCE((SELECT STRING_AGG(hm.milestone_name, "
                + "',' ORDER BY hm.milestone_name) FROM history_milestone hm WHERE hm.history_id = h.id), '-') "
                + "FROM history h WHERE h.project_id = ? AND h.id > ? ORDER BY h.id")
                .params(s.projectId(), before).query(String.class).list()).containsExactly(
                        three + " EDIT -", newThree + " CREATE -",
                        one + " EDIT " + CLOSED + "," + MILESTONE, newOne + " CREATE -",
                        one + " UNLINK " + MILESTONE, newOne + " LINK " + MILESTONE,
                        two + " EDIT " + MILESTONE, newTwo + " CREATE -",
                        two + " UNLINK " + MILESTONE, newTwo + " LINK " + MILESTONE,
                        // the link of the specification names the new number, as one row of the specification
                        specId + " EDIT -");
    }

    private static void batch(Scenario s, BatchOpInput... ops) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(ops));
    }

    /** A task with the cases {@code a::one} and {@code a::two} whose author took the first out before it was met. */
    private static String taskWithout(Scenario s, String dropped, String kept) {
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("work that lost a case")), Scenario.REASON, MILESTONE)).id();
        batch(s, TestRuns.rule(s, "task", task, null, "CASE", dropped), TestRuns.rule(s, "task", task, null, "CASE", kept));
        batch(s, TestRuns.rule(s, "task", task, "EXCLUDE", "CASE", dropped));
        return task;
    }

    private static void complete(Scenario s, String task) {
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("task", task, s.task(task).version(), "COMPLETED", Scenario.EVIDENCE)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10431")
    @Test
    @DisplayName("a case that a reviewer asked back and the drop of it move to its new number: the work is complete once the new case is in its scope and passes")
    void theRequestForACaseFollowsItsNumber(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String old = earlierCase(s, "a::one", MILESTONE);
        String kept = earlierCase(s, "a::two", MILESTONE);
        String task = taskWithout(s, old, kept);
        TestRuns.publish(s, MILESTONE, "PASS", "a::two");
        complete(s, task);
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "task", task,
                s.task(task).version(), "ACTIVE", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.REVIEWER), null, null, null, List.of(old), null));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));

        renumber(s, new RenumberRequest(old, "INT"));

        String renumbered = s.code() + "-TC-INT-0001";
        assertThat(s.bean(TestCaseDemandRepository.class).ofOwner(new TestScopeRepository.Owner("TASK", task)))
                .extracting(TestCaseDemandRepository.Demand::caseId).containsExactly(renumbered);
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(renumbered);
        assertThat(history(s, HistoryEntity.TEST_SCOPE, task)).extracting(HistoryEntry::changes).map(String::valueOf)
                .filteredOn(changes -> changes.contains("cases_to_return") || changes.contains("dropped_case")).hasSize(2)
                .allSatisfy(changes -> assertThat(changes).contains(old, renumbered));
        TestRuns.publish(s, MILESTONE, "PASS", "a::two");
        assertThatThrownBy(() -> complete(s, task)).isInstanceOfSatisfying(TransitionException.class, e -> {
            assertThat(e.code()).isEqualTo(TransitionCode.CASES_NOT_RETURNED);
            assertThat(e.details()).containsEntry("cases", List.of(renumbered));
        });

        // the rule that takes the case out names its new number; without it the case is in the scope again
        batch(s, new BatchOpInput.TestLink(s.projectId(), "task", task, "remove", null, null, null, null, null, null, 3,
                Scenario.REASON));
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), null,
                MILESTONE, null, "linux", List.of(TestRuns.result(renumbered, "PASS")), Scenario.REASON));
        complete(s, task);
        assertThat(s.task(task).state().name()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10432")
    @Test
    @DisplayName("a drop in a milestone that was closed keeps the number that the milestone was closed with")
    void aDropOfAClosedMilestoneKeepsItsNumber(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String old = earlierCase(s, "a::one", MILESTONE);
        String task = taskWithout(s, old, earlierCase(s, "a::two", MILESTONE));
        s.ctx().jdbc().sql("UPDATE milestone SET status = 'CLOSED' WHERE project_id = ? AND name = ?")
                .params(s.projectId(), MILESTONE).update();

        renumber(s, new RenumberRequest(old, "INT"));

        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(old);
    }

    private static List<String> statementsOfRenumbering(Scenario s, String name, int count) {
        String specId = s.newSpec(name).id();
        RenumberRequest[] requests = IntStream.range(0, count).mapToObj(i -> {
            String caseId = earlierCase(s, name + "::" + i, MILESTONE);
            specLink(s, specId, caseId);
            return new RenumberRequest(caseId, "INT");
        }).toArray(RenumberRequest[]::new);
        s.ctx().spy().clear();
        renumber(s, requests);
        return s.ctx().spy().statements();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9907")
    @Test
    @DisplayName("the statements of a renumbering do not follow the number of its cases or of their links: the numbers of the cases and of the history are taken once")
    void statementsDoNotFollowTheCases(Scenario s) {
        TestRuns.enable(s, MILESTONE);

        List<String> ofTwo = statementsOfRenumbering(s, "two", 2);
        List<String> ofSix = statementsOfRenumbering(s, "six", 6);

        for (List<String> statements : List.of(ofTwo, ofSix)) {
            for (String numbers : List.of("UPDATE id_counter", "UPDATE test_case_seq", "UPDATE project SET next_tc_no")) {
                assertThat(statements).filteredOn(sql -> sql.startsWith(numbers)).as(numbers).hasSize(1);
            }
        }
        assertThat(ofSix).hasSameSizeAs(ofTwo);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9908")
    @Test
    @DisplayName("the same request again, and a case that has the kind already, change nothing and answer with the cases as they are")
    void theSameRequestAgain(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String old = earlierCase(s, "a::one", MILESTONE);
        String right = earlierCase(s, "a::two", MILESTONE);
        List<MigrationCase> first = renumber(s, new RenumberRequest(old, "INT"));
        State done = State.of(s);

        assertThat(renumber(s, new RenumberRequest(old, "INT"), new RenumberRequest(right, "UNIT"))).isEqualTo(first);
        assertThat(State.of(s)).isEqualTo(done);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9909")
    @Test
    @DisplayName("two requests at the same time give each case one new number")
    void twoRequestsAtOnce(Scenario s) throws Exception {
        TestRuns.enable(s, MILESTONE);
        String one = earlierCase(s, "a::one", MILESTONE);
        String two = earlierCase(s, "a::two", MILESTONE);
        RenumberRequest[] request = {new RenumberRequest(one, "INT"), new RenumberRequest(two, "INT")};

        List<MigrationCase> expected = List.of(new MigrationCase(s.code() + "-TC-INT-0001", "a::one"),
                new MigrationCase(s.code() + "-TC-INT-0002", "a::two"));

        HeldTransaction<List<MigrationCase>> first = HeldTransaction.start(s.ctx(), () -> renumber(s, request));

        assertThat(first.commitBefore(() -> renumber(s, request))).as("the second waits for the first").isEqualTo(expected);
        assertThat(first.release()).isEqualTo(expected);
        assertThat(s.testCaseCountInProject()).isEqualTo(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9910")
    @Test
    @DisplayName("one request that cannot be carried out refuses all of them: a case of another project, one that is retired or listed twice, a kind that is not active")
    void allOrNothing(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String good = earlierCase(s, "a::good", MILESTONE);
        String old = earlierCase(s, "a::old", MILESTONE);
        renumber(s, new RenumberRequest(old, "INT"));
        String foreign = TestRuns.caseOfAnotherProject(s);
        State before = State.of(s);
        RenumberRequest first = new RenumberRequest(good, "INT");

        assertThat(Expect.failure(() -> renumber(s, first, new RenumberRequest(foreign, "INT")), LookupCode.NOT_FOUND).args())
                .containsExactly("test_case", foreign);
        ValidationIssue retired = Expect.firstIssue(Expect.failure(() -> renumber(s, first, new RenumberRequest(old, "E2E")),
                ValidationCode.VALIDATION_FAILED));
        assertThat(retired.path()).isEqualTo("cases[1].case_id");
        assertThat(retired.reason()).isEqualTo(ValidationReason.TEST_CASES_RETIRED);
        Expect.refused(() -> renumber(s, first, first), "cases", ValidationReason.LISTED_TWICE, first.caseId());
        assertThat(Expect.firstIssue(Expect.failure(() -> renumber(s, first, new RenumberRequest(good, "NOPE")),
                ValidationCode.CODE_INVALID)).path()).isEqualTo("cases[1].kind");

        assertThat(State.of(s)).isEqualTo(before);
    }
}
