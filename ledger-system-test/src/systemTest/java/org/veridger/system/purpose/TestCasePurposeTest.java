// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.purpose.Owner.Input;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The work names its test cases by the numbers that the server gave, and it is done when real results met them. The owner of the
 * project of these tests asks for no other check, so that a refusal comes from the test cases alone.
 */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.TEST_CASES)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TestCasePurposeTest {

    private static final String SHOP = "shop";
    private static final String MILESTONE = "Spring";
    private static final String UNMET = "TESTS_INCOMPLETE";
    private static final List<String> TESTER = Stream.concat(Ledger.WORK_AND_REVIEW.stream(),
            Stream.of("test_sync", "test_upload", "test_scope")).toList();
    @AutoClose
    private final Ledger ledger;

    TestCasePurposeTest(@TempDir Path work) throws Exception {
        ledger = Ledger.install(work);
    }

    @BeforeAll
    void addProject() {
        ledger.project(SHOP, Map.of("test_cases", "Y"));
        ledger.withoutChecks(SHOP);
        tester().batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE, "create", true)))).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0096")
    @Test
    @DisplayName("the results of a real JUnit run reach the cases whose numbers the tests carry, and only work whose cases all passed is done")
    void aRealRunMeetsItsCases(@TempDir Path folder) throws Exception {
        Session agent = tester();
        Map<String, String> cases = new LinkedHashMap<>();
        for (String name : List.of("passes", "fails", "skipped", "partly", "nobody")) {
            cases.put(name, testCase(agent));
        }
        JUnitProject.Reports reports = new JUnitProject(ledger.product(), folder).run("""
                import static org.junit.jupiter.api.Assertions.assertEquals;
                import static org.junit.jupiter.api.Assumptions.assumeTrue;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class CartTest {
                    @Test @VeridgerCase("%s") void passes() { assertEquals(90, 100 - 10); }
                    @Test @VeridgerCase("%s") void fails() { assertEquals(90, 100); }
                    @Test @VeridgerCase("%s") void skipped() { assumeTrue(false, "no printer"); }
                    @ParameterizedTest @ValueSource(ints = {90, 80, 90}) @VeridgerCase("%s")
                    void partly(int total) { assertEquals(90, total); }
                    @Test void withoutNumber() { assertEquals(1, 1); }
                }
                """.formatted(cases.get("passes"), cases.get("fails"), cases.get("skipped"), cases.get("partly")));

        JsonNode synced = upload(agent, "ledger_test_sync", "tests-sync", reports.manifest(), Map.of("milestone", MILESTONE));
        assertThat(synced.path("linked_cases").asInt()).isEqualTo(4);
        assertThat(synced.path("unnumbered_tests").get(0).path("name").asString()).contains("withoutNumber");
        JsonNode run = upload(agent, "ledger_test_results", "tests-upload", reports.results(),
                Map.of("milestone", MILESTONE, "run_key", "run-1"));
        assertThat(List.of(run.path("pass").asInt(), run.path("fail").asInt() + run.path("error").asInt(), run.path("skip").asInt()))
                .as("passed, failed and skipped cases of the run").isEqualTo(List.of(1, 2, 1));

        cases.forEach((name, number) -> {
            String task = taskWithScope(agent, number);
            if (name.equals("passes")) {
                report(agent, Unit.TASK, task, Map.of()).data();
                assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
            } else {
                assertUnmet(agent, Unit.TASK, task);
            }
        });
        assertUnmet(agent, Unit.TASK, taskWithScope(agent, cases.get("passes"), cases.get("fails")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0115")
    @Test
    @DisplayName("no waiver makes a case met that did not pass: asking for one and approving one are refused, and only a pass counts")
    void noWaiverMeetsACase() {
        Session agent = tester();
        Session reviewer = tester();
        String number = testCase(agent);
        String task = taskWithScope(agent, number);
        results(agent, number, "FAIL");

        assertThat(agent.batch(List.of(operation("test_waiver", Map.of("project_id", SHOP, "action", "request", "milestone",
                MILESTONE, "case_id", number, "kind", "FAIL")))).refusal()).isEqualTo("VALIDATION_FAILED");
        assertThat(reviewer.ask("ledger_review", Map.of("entity", "test_waiver", "id", UUID.randomUUID().toString(),
                "expected_version", 0, "to", "APPROVED", "reason", Session.REASON)).refusal()).isEqualTo("VALIDATION_FAILED");
        assertUnmet(agent, Unit.TASK, task);

        results(agent, number, "PASS");
        report(agent, Unit.TASK, task, Map.of()).data();
        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0097")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("work that names no test case is not done")
    void workWithoutCasesIsNotDone(Unit unit) {
        Session agent = tester();

        assertUnmet(agent, unit, workOfMilestone(agent, unit));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0098")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("a new failure takes back an older pass, and a new pass meets the case again")
    void theNewestResultCounts(Unit unit) {
        Session agent = tester();
        String number = testCase(agent);
        String record = workOfMilestone(agent, unit);
        include(agent, unit, record, number);
        results(agent, number, "PASS");
        results(agent, number, "FAIL");
        assertUnmet(agent, unit, record);

        results(agent, number, "PASS");
        report(agent, unit, record, Map.of()).data();
        assertThat(agent.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0099")
    @Test
    @DisplayName("one failed value of a case that several values were tried for fails the case")
    void aFailedPartCannotHideInAPass() {
        Session agent = tester();
        String number = testCase(agent);
        String task = taskWithScope(agent, number);

        agent.ask("ledger_test_results", with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", "PASS",
                "parts", List.of(Map.of("name", "a", "outcome", "PASS"), Map.of("name", "b", "outcome", "FAIL"))))))).refusal();

        assertUnmet(agent, Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0100")
    @Test
    @DisplayName("results that a reviewer has already seen do not meet the case of work that was sent back")
    void oldResultsDoNotCountAfterAReturn() {
        Session agent = tester();
        Session reviewer = tester();
        String number = testCase(agent);
        String task = taskWithScope(agent, number);
        Map<String, Object> run = with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", "PASS"))));
        agent.does("ledger_test_results", run);
        report(agent, Unit.TASK, task, Map.of()).data();
        reviewer.reviews(Unit.TASK, task, Unit.TASK.working(), reviewer.evidence("The total is still 100")).data();
        assertUnmet(agent, Unit.TASK, task);

        assertThat(agent.does("ledger_test_results", run).path("replayed").asBoolean()).as("the old run sent again").isTrue();
        assertUnmet(agent, Unit.TASK, task);

        results(agent, number, "PASS");
        report(agent, Unit.TASK, task, Map.of()).data();
        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0101")
    @Test
    @DisplayName("a number that the server did not give takes no result and no test")
    void anUnknownNumberIsRefused() {
        Session agent = tester();
        String unknown = "SHOP-TC-UNIT-9999";
        String otherKind = testCase(agent).replace("UNIT", "E2E");

        for (String number : List.of(unknown, otherKind)) {
            agent.ask("ledger_test_results", with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", "PASS")))))
                    .refusal();
            agent.ask("ledger_test_sync", Map.of("project_id", SHOP, "suite", "unknown", "tests",
                    List.of(Map.of("name", "CartTest.unknown", "case_kind", "UNIT", "case_ids", List.of(number))),
                    "reason", Session.REASON)).refusal();
            agent.batch(List.of(include(Unit.TASK, workOfMilestone(agent, Unit.TASK), number))).refusal();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0102")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("an unmet case cannot be taken out of the way of open work without a word: its scope and its test stay, and retiring "
            + "the case tells who did it and why")
    void theScopeCannotBeMadeSmaller(Unit unit) {
        Session agent = tester();
        String met = testCase(agent);
        String unmet = testCase(agent);
        results(agent, met, "PASS");
        results(agent, unmet, "FAIL");
        String record = workOfMilestone(agent, unit);
        include(agent, unit, record, met);
        int selector = include(agent, unit, record, unmet);

        assertCannotShrink(agent, unit, record, unmet, selector);
        // a closed state and back again is no way around either
        String aside = unit == Unit.ISSUE ? "NOT_AN_ISSUE" : "CANCELLED";
        agent.moves(unit, record, aside, Map.of("attachment_id", agent.evidence("Nobody needs this"))).data();
        assertCannotShrink(agent, unit, record, unmet, selector);
        agent.moves(unit, record, unit.working(), Map.of("attachment_id", agent.evidence("Somebody does"))).data();
        assertUnmet(agent, unit, record);

        String reason = "Discounts are no longer subtracted from the total";
        agent.does("ledger_test_case_save", Map.of("project_id", SHOP, "id", unmet, "expected_version", version(agent, unmet), "state",
                "RETIRED", "reason", reason));
        assertThat(agent.history(unmet).valueStream().map(entry -> entry.path("reason").asString(""))).contains(reason);
        report(agent, unit, record, Map.of()).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0103")
    @Test
    @DisplayName("work cannot leave its unmet cases behind by leaving their milestone")
    void leavingTheMilestoneIsNoWayAround() {
        Session agent = tester();
        String unmet = testCase(agent);
        results(agent, unmet, "FAIL");
        String task = taskWithScope(agent, unmet);
        String elsewhere = "Summer";
        agent.batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", elsewhere, "create", true)))).data();
        String met = agent.does("ledger_test_case_save", with(newCase(), Map.of("milestones", List.of(elsewhere)))).path("id").asString();
        agent.does("ledger_test_results", with(run(), Map.of("milestone", elsewhere, "results",
                List.of(Map.of("case_id", met, "outcome", "PASS")))));

        agent.batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", elsewhere, "link_items",
                Map.of("task", List.of(task)))))).data();
        // which of these steps is refused is up to the product; the case has to hold the work after all of them
        agent.batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE, "unlink_items",
                Map.of("task", List.of(task))))));
        agent.batch(List.of(with(include(Unit.TASK, task, met), Map.of("milestone", elsewhere))));

        assertUnmet(agent, Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0104")
    @Test
    @DisplayName("a detour through a project without test cases does not make work done")
    void aDetourThroughAnotherProjectIsNoWayAround() {
        Session agent = tester();
        String elsewhere = "sketches";
        ledger.project(elsewhere, Map.of());
        ledger.withoutChecks(elsewhere);
        ledger.grant(agent, elsewhere, Ledger.WORK);
        String task = agent.createsNamedTask("untested-total");
        assertUnmet(agent, Unit.TASK, task);

        assertThat(agent.reportsTaskIn(elsewhere, task)).isNotEqualTo(List.of(SHOP, Unit.TASK.reported()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0106")
    @Test
    @DisplayName("only the owner completes work with unmet cases, and the work says so with the reason of the owner")
    void onlyTheOwnerGoesPastAnUnmetCase() {
        Session agent = tester();
        String task = taskWithScope(agent, testCase(agent));
        String reason = "The test machine is away";

        assertThat(report(agent, Unit.TASK, task, Map.of("tests_waived_reason", reason)).refusal()).isEqualTo(UNMET);
        assertUnmet(agent, Unit.TASK, task);

        ledger.owner().completes(task, agent.version(task), List.of(new Input("testsWaivedReason", reason)));
        assertThat(agent.completion(task).path("changes").path("tests_waived").get(1).asString()).isEqualTo(reason);
        assertThat(agent.completion(task).path("author_id").asString()).isEqualTo("user:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0116")
    @Test
    @DisplayName("work that has no case is reported for a reason, which its reviewer reads")
    void workWithoutACaseSaysWhy() {
        Session agent = tester();
        String task = agent.creates(Unit.TASK);
        String reason = "This is a study, there is nothing to run";
        assertUnmet(agent, Unit.TASK, task);

        report(agent, Unit.TASK, task, Map.of("tests_waived_reason", reason)).data();

        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
        assertThat(ledger.session(SHOP, Ledger.REVIEW).completion(task).path("changes").path("tests_waived").get(1).asString())
                .isEqualTo(reason);
    }

    /** Each way that would take the case out of the scope of the work without saying so is refused. */
    private static void assertCannotShrink(Session agent, Unit unit, String record, String unmet, int selector) {
        agent.batch(List.of(operation("test_scope", Map.of("project_id", SHOP, "entity", unit.token(), "id", record, "action", "remove",
                "selector_no", selector)))).refusal();
        agent.batch(List.of(with(include(unit, record, unmet), Map.of("mode", "EXCLUDE")))).refusal();
        agent.ask("ledger_test_sync", Map.of("project_id", SHOP, "milestone", MILESTONE, "suite", "suite-" + UUID.randomUUID(), "tests",
                List.of(Map.of("name", "CartTest.off", "case_kind", "UNIT", "case_ids", List.of(unmet), "disabled", true)),
                "reason", Session.REASON)).refusal();
    }

    private static long version(Session agent, String testCase) {
        return agent.does("ledger_tests", Map.of("project", SHOP, "view", "case", "id", testCase)).path("test_case").path("version")
                .asLong();
    }

    /** Neither way of reporting is open while a case of the work is not met. */
    private static void assertUnmet(Session agent, Unit unit, String record) {
        assertThat(report(agent, unit, record, Map.of()).refusal()).isEqualTo(UNMET);
        assertThat(agent.batch(List.of(operation("record_deliverable", with(agent.deliverable(unit, record),
                Map.of("attachment_id", agent.evidence("The change")))))).refusal()).isEqualTo(UNMET);
        assertThat(agent.state(record)).isNotEqualTo(unit.reported());
    }

    private static Session.Answer report(Session agent, Unit unit, String record, Map<String, String> more) {
        return agent.delivers(unit, record, with(Map.of("attachment_id", agent.evidence("The change of the total")), more));
    }

    private static Map<String, Object> newCase() {
        return Map.of("project_id", SHOP, "kind", "UNIT", "title", "The total subtracts the discount", "purpose",
                "A discounted cart costs less", "milestones", List.of(MILESTONE), "reason", Session.REASON);
    }

    private static String testCase(Session agent) {
        return agent.does("ledger_test_case_save", newCase()).path("id").asString();
    }

    private static Map<String, Object> run() {
        return Map.of("project_id", SHOP, "milestone", MILESTONE, "run_key", "run-" + UUID.randomUUID(), "reason", Session.REASON);
    }

    private static void results(Session agent, String number, String outcome) {
        agent.does("ledger_test_results", with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", outcome)))));
    }

    private static String workOfMilestone(Session agent, Unit unit) {
        return agent.does(unit.saveTool(), with(unit.fields(), Map.of("project_id", SHOP, "milestone", MILESTONE,
                "reason", Session.REASON))).path("id").asString();
    }

    private static String taskWithScope(Session agent, String... numbers) {
        String task = workOfMilestone(agent, Unit.TASK);
        for (String number : numbers) {
            include(agent, Unit.TASK, task, number);
        }
        return task;
    }

    /** Puts the case into the test scope of the work and answers the number of the selector. */
    private static int include(Session agent, Unit unit, String record, String number) {
        return agent.batch(List.of(include(unit, record, number))).data().path("results").get(0).path("selector_no").asInt();
    }

    private static Map<String, Object> include(Unit unit, String record, String number) {
        return operation("test_scope", Map.of("project_id", SHOP, "entity", unit.token(), "id", record, "action", "add",
                "mode", "INCLUDE", "kind", "CASE", "pattern", number));
    }

    /** Sends a file in the steps of the guide: the plan of the command line, the ticket of the tool, the file, the call that reads it. */
    private JsonNode upload(Session agent, String tool, String command, Path file, Map<String, Object> input) throws IOException {
        JsonMapper mapper = JsonMapper.builder().build();
        JsonNode plan = mapper.readTree(ledger.product().cli(command, "plan", file.toString()));
        Map<String, Object> announced = new LinkedHashMap<>();
        plan.forEachEntry((name, value) -> {
            if (List.of("size", "sha256", "format").contains(name)) {
                announced.put(name, value);
            }
        });
        Map<String, Object> call = with(input, Map.of("project_id", SHOP, "reason", Session.REASON));
        JsonNode staged = agent.does(tool, with(call, Map.of("upload", announced)));
        Path staging = Files.writeString(file.resolveSibling(tool + ".json"), mapper.writeValueAsString(staged), StandardCharsets.UTF_8);
        ledger.product().cli(command, "send", file.toString(), "--staging=" + staging, "--url=" + ledger.product().mcpAddress());
        return agent.does(tool, with(call, Map.of("ingest_id", staged.path("upload").path("ingest_id").asString())));
    }

    private Session tester() {
        return ledger.session(SHOP, TESTER);
    }
}
