// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestSyncResult.CaseWithoutTest;
import org.veridger.application.write.WriteResult.TestSyncResult.UnnumberedTest;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/**
 * How a sync links the tests of a suite to the cases whose numbers they carry: a suite is replaced as a whole and the others
 * stay, a number stands on one test of the project, and a sync that is refused for any reason changes nothing.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class SuiteSyncTest {

    private static final String MILESTONE = "15.1.0";
    private static final String BACKEND = "backend";
    private static final String WEB = "web";

    /** A unit test with these numbers. */
    private static TestInput test(String name, String... caseIds) {
        return new TestInput(name, "UNIT", List.of(caseIds), "junit5", null, null);
    }

    /** Syncs the tests as the whole suite, without a milestone. */
    private static TestSyncResult sync(Scenario s, String suite, TestInput... tests) {
        return s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null,
                null, null, null, suite, List.of(tests), null, Scenario.REASON));
    }

    private static List<LinkedTest> suite(Scenario s, String suite) {
        return s.bean(LinkedTestRepository.class).ofSuite(s.projectId(), suite);
    }

    private static LinkedTest link(String caseId, String suite, String name) {
        return new LinkedTest(caseId, suite, name, "junit5", null, false);
    }

    private static ValidationIssue refusal(Scenario s, TestInput... tests) {
        return Expect.firstIssue(Expect.failure(() -> sync(s, BACKEND, tests), ValidationCode.VALIDATION_FAILED));
    }

    /** What a sync may change: the links of both suites, the milestone links and the history. */
    private record State(List<LinkedTest> backend, List<LinkedTest> web, long milestoneLinks, long history) {

        private static State of(Scenario s) {
            return new State(suite(s, BACKEND), suite(s, WEB), s.testCaseMilestoneCountInProject(), s.historyCount());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9898")
    @Test
    @DisplayName("a suite replaces its own tests and leaves those of another suite; a renamed test keeps its case, a test of the same name moves over from another suite, and the cases that lost their test are named")
    void aSuiteReplacesItsOwnTestsOnly(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String one = TestRuns.newCase(s, "a::one").id();
        String two = TestRuns.newCase(s, "a::two").id();
        String three = TestRuns.newCase(s, "a::three").id();
        sync(s, BACKEND, test("Cart.one", one), test("Cart.two", two));
        sync(s, WEB, test("cart > three", three));

        TestSyncResult renamed = sync(s, BACKEND, test("Cart.first", one));
        assertThat(renamed.casesWithoutTest()).containsExactly(new CaseWithoutTest(two, "Cart.two"));
        assertThat(suite(s, BACKEND)).containsExactly(link(one, BACKEND, "Cart.first"));
        assertThat(suite(s, WEB)).containsExactly(link(three, WEB, "cart > three"));

        // the same test in another suite has moved there; one test may check several cases
        TestSyncResult moved = sync(s, WEB, test("cart > three", three, two), test("Cart.first", one));
        assertThat(moved.linkedCases()).isEqualTo(3);
        assertThat(moved.unlinkedCases()).isZero();
        assertThat(suite(s, BACKEND)).isEmpty();
        assertThat(suite(s, WEB)).containsExactlyInAnyOrder(link(one, WEB, "Cart.first"),
                link(two, WEB, "cart > three"), link(three, WEB, "cart > three"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9899")
    @Test
    @DisplayName("every refusal of a sync tells the cause and changes nothing: neither the suite, nor another suite, nor the milestone, nor the history")
    void aRefusedSyncChangesNothing(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "a::one", "a::two");
        String one = TestRuns.caseId(s, "a::one");
        String held = TestRuns.newCase(s, "w::held").id();
        String free = TestRuns.newCase(s, "a::free").id();
        sync(s, WEB, test("web.held", held));
        String retired = TestRuns.newCase(s, "a::retired").id();
        retire(s, retired);
        State before = State.of(s);

        ValidationIssue inOneList = refusal(s, test("Cart.a", free), test("Cart.b", free));
        assertThat(inOneList.path()).isEqualTo("tests[1].case_ids");
        assertThat(inOneList.reason()).isEqualTo(ValidationReason.TEST_NUMBER_ON_TWO_TESTS);
        assertThat(inOneList.reasonArgs()).containsExactly(free, "Cart.a", "Cart.b", BACKEND);

        ValidationIssue inAnotherSuite = refusal(s, test("Cart.held", held));
        assertThat(inAnotherSuite.reason()).isEqualTo(ValidationReason.TEST_NUMBER_ON_TWO_TESTS);
        assertThat(inAnotherSuite.reasonArgs()).containsExactly(held, "Cart.held", "web.held", WEB);

        assertThat(refusal(s, test("Cart.a", free), test("Cart.a")).reason()).isEqualTo(ValidationReason.TEST_KEY_TWICE);
        assertThat(refusal(s, new TestInput("Cart.a", null, List.of(free), null, null, null)).reason())
                .isEqualTo(ValidationReason.REQUIRED);
        LedgerException unknownKind = Expect.failure(() -> sync(s, BACKEND,
                new TestInput("Cart.a", "NOPE", List.of(), null, null, null)), ValidationCode.CODE_INVALID);
        assertThat(Expect.firstIssue(unknownKind).path()).isEqualTo("tests[0].case_kind");
        ValidationIssue otherKind = refusal(s, new TestInput("Cart.a", "INT", List.of(free), null, null, null));
        assertThat(otherKind.reason()).isEqualTo(ValidationReason.TEST_KIND_DIFFERS);
        assertThat(otherKind.reasonArgs()).containsExactly(free, "UNIT", "INT");
        assertThat(refusal(s, test("Cart.a", "not a number")).reason()).isEqualTo(ValidationReason.TEST_ID_FORMAT);

        ValidationIssue ofRetired = refusal(s, test("Cart.a", free), test("Cart.retired", retired));
        assertThat(ofRetired.reason()).isEqualTo(ValidationReason.TEST_CASES_RETIRED);
        assertThat(ofRetired.reasonArgs()).containsExactly(retired + " (Cart.retired)", "0");

        LedgerException turnedOff = Expect.failure(() -> TestRuns.sync(s, MILESTONE,
                List.of(TestRuns.test(s, "a::one", true), TestRuns.test(s, "a::two", false))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(turnedOff).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(Expect.firstIssue(turnedOff).reasonArgs()).containsExactly(one, MILESTONE);

        assertThat(State.of(s)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9900")
    @Test
    @DisplayName("a number of another project is answered as one that does not exist; the refusal names 20 numbers with their tests and counts the others")
    void unknownNumbersAreNamedAndCounted(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String foreign = TestRuns.caseOfAnotherProject(s);
        ValidationIssue ofOther = refusal(s, test("Cart.foreign", foreign));
        assertThat(ofOther.reason()).isEqualTo(ValidationReason.TEST_CASES_NOT_FOUND);
        assertThat(ofOther.reasonArgs()).containsExactly(foreign + " (Cart.foreign)", "0");

        TestInput[] unknown = IntStream.rangeClosed(1, 23)
                .mapToObj(i -> test("Cart.t" + i, s.code() + "-TC-UNIT-" + (9000 + i))).toArray(TestInput[]::new);
        ValidationIssue many = refusal(s, unknown);
        assertThat(many.reason()).isEqualTo(ValidationReason.TEST_CASES_NOT_FOUND);
        assertThat(many.reasonArgs()).hasSize(2).last().isEqualTo("3");
        assertThat(many.reasonArgs().getFirst()).startsWith(s.code() + "-TC-UNIT-9001 (Cart.t1), ")
                .endsWith(s.code() + "-TC-UNIT-9020 (Cart.t20)");
        assertThat(suite(s, BACKEND)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9901")
    @Test
    @DisplayName("tests without a number are reported and accepted, until the project requires a number: then the sync is refused with their names and changes nothing")
    void theSettingRefusesTestsWithoutANumber(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String one = TestRuns.newCase(s, "a::one").id();
        TestSyncResult accepted = sync(s, BACKEND, test("Cart.one", one), test("Cart.bare"));
        assertThat(accepted.unnumbered()).isEqualTo(1);
        assertThat(accepted.unnumberedTests()).containsExactly(new UnnumberedTest("Cart.bare", "UNIT"));

        TestRuns.attribute(s, "test_case_id_required", "Y");
        State before = State.of(s);
        ValidationIssue refused = refusal(s, test("Cart.bare"));
        assertThat(refused.reason()).isEqualTo(ValidationReason.TEST_CASE_ID_REQUIRED);
        assertThat(refused.reasonArgs()).containsExactly("Cart.bare", "0");
        assertThat(State.of(s)).isEqualTo(before);
        assertThat(sync(s, BACKEND, test("Cart.first", one)).linkedCases()).isEqualTo(1);

        TestRuns.attribute(s, "test_case_id_required", "N");
        assertThat(sync(s, BACKEND, test("Cart.bare")).unnumbered()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9902")
    @Test
    @DisplayName("of two suites that take the same case for different tests at the same time one is synced and the other is refused whole")
    void twoSuitesAtOnceNeverShareACase(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        for (int round = 1; round <= 5; round++) {
            String shared = TestRuns.newCase(s, "shared " + round).id();
            String back = TestRuns.newCase(s, "back " + round).id();
            String front = TestRuns.newCase(s, "front " + round).id();
            String backend = BACKEND + round;
            String web = WEB + round;
            List<Parallel.Outcome<TestSyncResult>> outcomes = Parallel.all(List.of(
                    () -> sync(s, backend, test("Cart.shared", shared), test("Cart.back" + back, back)),
                    () -> sync(s, web, test("cart > shared", shared), test("cart > front" + front, front))));

            List<Throwable> failures = new ArrayList<>();
            outcomes.stream().filter(o -> !o.succeeded()).map(Parallel.Outcome::failure).map(Objects::requireNonNull)
                    .forEach(failures::add);
            assertThat(failures).singleElement().isInstanceOfSatisfying(LedgerException.class, refused ->
                    assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_NUMBER_ON_TWO_TESTS));
            boolean backendWon = outcomes.getFirst().succeeded();
            assertThat(suite(s, backend)).hasSize(backendWon ? 2 : 0);
            assertThat(suite(s, web)).hasSize(backendWon ? 0 : 2);
        }
    }

    private static void retire(Scenario s, String caseId) {
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                caseId, 0L, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null,
                null, Scenario.REASON));
    }
}
