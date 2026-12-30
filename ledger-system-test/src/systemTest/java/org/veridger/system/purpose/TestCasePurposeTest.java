// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The work names its test cases by the numbers that the server gave, and it is done when real results met them. The owner of the
 * project of these tests asks for no other check, so that a refusal comes from the test cases alone.
 */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.TEST_CASES)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class TestCasePurposeTest {

    private static final String SHOP = "shop";
    private static final String MILESTONE = "Spring";
    private static final String UNMET = "TESTS_INCOMPLETE";
    private static final List<String> TESTER = Stream.concat(Ledger.WORK_AND_REVIEW.stream(),
            Stream.of("test_sync", "test_upload", "test_scope")).toList();
    @AutoClose
    private final Ledger ledger;
    /** The session that does the work, and one that may do as much and reviews it. */
    private final Session agent;
    private final Session reviewer;
    /** A session on the computer of the hook: it runs the tests, sends their results and reports the work that they show. */
    private final Session hooked;

    TestCasePurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
        ledger.project(SHOP, Map.of("test_cases", "Y"));
        ledger.withoutChecks(SHOP);
        agent = ledger.session(SHOP, TESTER);
        reviewer = ledger.session(SHOP, TESTER);
        hooked = ledger.hooked(SHOP, TESTER);
        agent.batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE, "create", true)))).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0096")
    @Test
    @DisplayName("the results of a real JUnit run reach the cases whose numbers the tests carry, and only work whose cases all passed is done")
    void aRealRunMeetsItsCases(@TempDir Path folder) throws Exception {
        Map<String, String> cases = new LinkedHashMap<>();
        for (String name : List.of("passes", "fails", "skipped", "partly", "nobody")) {
            cases.put(name, testCase());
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

        JsonNode synced = upload("ledger_test_sync", "tests-sync", reports.manifest(), Map.of("milestone", MILESTONE));
        assertThat(synced.path("linked_cases").asInt()).isEqualTo(4);
        assertThat(synced.path("unnumbered_tests").get(0).path("name").asString()).contains("withoutNumber");
        JsonNode run = upload("ledger_test_results", "tests-upload", reports.results(),
                Map.of("milestone", MILESTONE, "run_key", "run-1"));
        assertThat(List.of(run.path("pass").asInt(), run.path("fail").asInt() + run.path("error").asInt(), run.path("skip").asInt()))
                .as("passed, failed and skipped cases of the run").isEqualTo(List.of(1, 2, 1));

        cases.forEach((name, number) -> {
            String task = taskWithScope(number);
            if ("passes".equals(name)) {
                hooked.delivers(Unit.TASK, task, Map.of("attachment_id", hooked.evidence())).data();
                assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
            } else {
                assertUnmet(Unit.TASK, task);
            }
        });
        assertUnmet(Unit.TASK, taskWithScope(cases.get("passes"), cases.get("fails")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0115")
    @Test
    @DisplayName("no waiver makes a case met that did not pass: asking for one and approving one are refused, and only a pass counts")
    void noWaiverMeetsACase() {
        String number = testCase();
        String task = taskWithScope(number);
        results(number, "FAIL");

        assertThat(agent.batch(List.of(operation("test_waiver", Map.of("project_id", SHOP, "action", "request", "milestone",
                MILESTONE, "case_id", number, "kind", "FAIL")))).refusal()).isEqualTo("VALIDATION_FAILED");
        assertThat(reviewer.ask("ledger_review", Map.of("entity", "test_waiver", "id", UUID.randomUUID().toString(),
                "expected_version", 0, "to", "APPROVED", "reason", Session.REASON)).refusal()).isEqualTo("VALIDATION_FAILED");
        assertUnmet(Unit.TASK, task);

        results(number, "PASS");
        report(Unit.TASK, task, Map.of()).data();
        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0097")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("work that names no test case is not done")
    void workWithoutCasesIsNotDone(Unit unit) {
        assertUnmet(unit, workOfMilestone(unit));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0098")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("a new failure takes back an older pass, and a new pass meets the case again")
    void theNewestResultCounts(Unit unit) {
        String number = testCase();
        String record = workOfMilestone(unit);
        includes(unit, record, number);
        results(number, "PASS");
        results(number, "FAIL");
        assertUnmet(unit, record);

        results(number, "PASS");
        report(unit, record, Map.of()).data();
        assertThat(agent.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0099")
    @Test
    @DisplayName("a pass whose parts hold a failure is refused, and the case stays unmet")
    void aFailedPartCannotHideInAPass() {
        String number = testCase();
        String task = taskWithScope(number);

        agent.ask("ledger_test_results", with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", "PASS",
                "parts", List.of(Map.of("name", "a", "outcome", "PASS"), Map.of("name", "b", "outcome", "FAIL"))))))).refusal();

        assertUnmet(Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0100")
    @Test
    @DisplayName("results that a reviewer has already seen do not meet the case of work that was sent back")
    void oldResultsDoNotCountAfterAReturn() {
        String number = testCase();
        String task = taskWithScope(number);
        Map<String, Object> run = with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", "PASS"))));
        agent.does("ledger_test_results", run);
        report(Unit.TASK, task, Map.of()).data();
        reviewer.reviews(Unit.TASK, task, Unit.TASK.working(), reviewer.evidence("The total is still 100")).data();
        assertUnmet(Unit.TASK, task);

        assertThat(agent.does("ledger_test_results", run).path("replayed").asBoolean()).as("the old run sent again").isTrue();
        assertUnmet(Unit.TASK, task);

        results(number, "PASS");
        report(Unit.TASK, task, Map.of()).data();
        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0101")
    @Test
    @DisplayName("a number that the server did not give takes no result and no test")
    void anUnknownNumberIsRefused() {
        String unknown = "SHOP-TC-UNIT-9999";
        String otherKind = testCase().replace("UNIT", "E2E");

        for (String number : List.of(unknown, otherKind)) {
            agent.ask("ledger_test_results", with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", "PASS")))))
                    .refusal();
            agent.ask("ledger_test_sync", Map.of("project_id", SHOP, "suite", "unknown", "tests",
                    List.of(Map.of("name", "CartTest.unknown", "case_kind", "UNIT", "case_ids", List.of(number))),
                    "reason", Session.REASON)).refusal();
            agent.batch(List.of(include(Unit.TASK, workOfMilestone(Unit.TASK), number))).refusal();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0102")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("an unmet case leaves open work at once when its author takes it out, and the reviewer sees in the work who did it and "
            + "why until the case is back")
    void aCaseThatIsTakenOutStaysInSight(Unit unit) {
        String met = testCase();
        String unmet = testCase();
        results(met, "PASS");
        results(unmet, "FAIL");
        String record = workOfMilestone(unit);
        includes(unit, record, met);
        int selector = includes(unit, record, unmet);

        assertUnmet(unit, record);

        String reason = "Discounts are checked by hand";
        agent.batch(List.of(operation("test_link", Map.of("project_id", SHOP, "entity", unit.token(), "id", record, "action", "remove",
                "link_no", selector, "reason", reason)))).data();
        assertDropped(unit, record, unmet, reason);
        includes(unit, record, unmet);
        assertThat(agent.reads(unit, record).has("dropped_cases")).isFalse();
        assertUnmet(unit, record);

        reason = "Discounts are no longer subtracted from the total";
        agent.does("ledger_test_case_save", Map.of("project_id", SHOP, "id", unmet, "expected_version", version(unmet), "state",
                "RETIRED", "reason", reason));
        assertDropped(unit, record, unmet, reason);
        report(unit, record, Map.of()).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0103")
    @Test
    @DisplayName("work cannot leave its unmet cases behind by leaving their milestone")
    void leavingTheMilestoneIsNoWayAround() {
        String unmet = testCase();
        results(unmet, "FAIL");
        String task = taskWithScope(unmet);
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

        assertUnmet(Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0104")
    @Test
    @DisplayName("a detour through a project without test cases neither loses an unmet case nor makes work without one done")
    void aDetourThroughAnotherProjectIsNoWayAround() {
        String elsewhere = "untested";
        ledger.project(elsewhere, Map.of());
        ledger.withoutChecks(elsewhere);
        ledger.grant(agent, elsewhere, Ledger.WORK);
        String unmet = agent.does(Unit.TASK.saveTool(), with(Unit.TASK.fields(), Map.of("project_id", SHOP, "id", "unmet-total",
                "milestone", MILESTONE, "reason", Session.REASON))).path("id").asString();
        includes(Unit.TASK, unmet, testCase());
        assertUnmet(Unit.TASK, unmet);

        assertThat(agent.takesTask(unmet, elsewhere).refusal()).isEqualTo("VALIDATION_FAILED");
        assertThat(agent.projectOf(unmet)).isEqualTo(SHOP);
        assertUnmet(Unit.TASK, unmet);

        String untested = agent.createsNamedTask("untested-total");
        assertUnmet(Unit.TASK, untested);
        agent.takesTask(untested, elsewhere).data();
        report(Unit.TASK, untested, Map.of()).data();
        assertThat(agent.takesTask(untested, SHOP).refusal()).isEqualTo("PROJECT_MOVE_FORBIDDEN");
        assertThat(agent.projectOf(untested)).isEqualTo(elsewhere);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0106")
    @Test
    @DisplayName("only the owner completes work with unmet cases, and the work says so with the reason of the owner")
    void onlyTheOwnerGoesPastAnUnmetCase() {
        String task = taskWithScope(testCase());
        String reason = "The test machine is away";

        assertThat(report(Unit.TASK, task, Map.of("tests_waived_reason", reason)).refusal()).isEqualTo(UNMET);
        assertUnmet(Unit.TASK, task);

        ledger.owner().completes(task, agent.version(task), List.of(new Input("testsWaivedReason", reason)));
        assertThat(agent.completion(task).path("changes").path("tests_waived").get(1).asString()).isEqualTo(reason);
        assertThat(agent.completion(task).path("author_id").asString()).isEqualTo("user:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0116")
    @Test
    @DisplayName("work that has no case is reported for a reason, which its reviewer reads")
    void workWithoutACaseSaysWhy() {
        String task = agent.creates(Unit.TASK);
        String reason = "This is a study, there is nothing to run";
        assertUnmet(Unit.TASK, task);

        report(Unit.TASK, task, Map.of("tests_waived_reason", reason)).data();

        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
        assertThat(reviewer.completion(task).path("changes").path("tests_waived").get(1).asString())
                .isEqualTo(reason);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0123")
    @Test
    @DisplayName("an agent proposes a purpose, the owner confirms it in the admin web, and the purpose is checked once an "
            + "end-to-end case linked to it passes; the coverage of the records shows it confirmed")
    void aPurposeIsCheckedByItsEndToEndCase() {
        JsonNode proposed = agent.batch(List.of(operation("purpose", Map.of("project_id", SHOP, "action", "propose",
                "purpose_text", "A buyer pays for a discounted cart")))).data().path("results").get(0);
        String purpose = proposed.path("id").asString();
        assertThat(proposed.path("state").asString()).isEqualTo("PROPOSED");
        assertThat(purposes().path(0).path("standing").isMissingNode()).as("a proposal is no standard").isTrue();

        String page = "/purposes?project=" + SHOP;
        ledger.owner().page(page);
        ledger.owner().send(page, "/purposes/decide", List.of(new Input("project", SHOP), new Input("id", purpose),
                new Input("version", proposed.path("version").asString()), new Input("action", "confirm"),
                new Input("operationKey", UUID.randomUUID().toString())));
        assertThat(purposes().path(0).path("state").asString()).isEqualTo("CONFIRMED");
        assertThat(purposes().path(0).path("standing").asString()).isEqualTo("NO_TEST");

        String flow = agent.does("ledger_test_case_save", with(newCase(), Map.of("kind", "E2E"))).path("id").asString();
        agent.batch(List.of(operation("test_link", Map.of("project_id", SHOP, "entity", "purpose", "id", purpose, "action", "add",
                "kind", "CASE", "pattern", flow)))).data();
        assertThat(purposes().path(0).path("standing").asString()).isEqualTo("NOT_RUN");
        results(flow, "PASS");

        assertThat(purposes().path(0).path("standing").asString()).isEqualTo("CHECKED");
        JsonNode coverage = agent.does("ledger_tests", Map.of("project", SHOP, "view", "coverage")).path("record_coverage");
        JsonNode ofPurposes = StreamSupport.stream(coverage.spliterator(), false)
                .filter(kind -> "purpose".equals(kind.path("kind").asString())).findFirst().orElseThrow();
        assertThat(ofPurposes.path("records").get(0).path("id").asString()).isEqualTo(purpose);
        assertThat(ofPurposes.path("records").get(0).path("standing").asString()).isEqualTo("CONFIRMED_UNSPLIT");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0124")
    @Test
    @DisplayName("the owner opens the record coverage of a milestone in the admin web, sees a specification that no case checks, "
            + "links a case to it there, and sees it checked once the case passed")
    void theOwnerSeesARecordBecomeChecked() {
        String spec = workOfMilestone(Unit.SPEC);
        String flow = testCase();
        String ofMilestone = "/coverage?project=" + SHOP + "&milestone=" + MILESTONE;
        assertThat(ledger.owner().page(ofMilestone).at("/coverage/kinds").toString()).contains("NO_CASE");
        assertThat(standingList(ofMilestone, "NO_CASE")).contains(spec);

        ledger.owner().send("/tests/" + flow, "/tests/" + flow + "/specs", List.of(new Input("specId", spec),
                new Input("operationKey", UUID.randomUUID().toString())));
        assertThat(standingList(ofMilestone, "NO_CASE")).doesNotContain(spec);
        assertThat(standingList(ofMilestone, "NOT_RUN")).contains(spec);
        results(flow, "PASS");

        assertThat(standingList(ofMilestone, "CONFIRMED_UNSPLIT")).contains(spec);
        assertThat(standingList(ofMilestone, "NOT_RUN")).doesNotContain(spec);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0126")
    @Test
    @DisplayName("the installed server carries out a sync and an upload of results by itself when the call asks for it, and the "
            + "same call sent again ends in the usual answer")
    void theServerDoesTheWorkOfAFileByItself(@TempDir Path folder) throws Exception {
        String number = testCase();
        JUnitProject.Reports reports = new JUnitProject(ledger.product(), folder).run("""
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class CartTest {
                    @Test @VeridgerCase("%s") void passes() { }
                }
                """.formatted(number));

        JsonNode synced = inBackground("ledger_test_sync", "tests-sync", reports.manifest(), Map.of("milestone", MILESTONE));
        assertThat(synced.path("linked_cases").asInt()).isEqualTo(1);
        JsonNode run = inBackground("ledger_test_results", "tests-upload", reports.results(),
                Map.of("milestone", MILESTONE, "run_key", "run-" + UUID.randomUUID()));
        assertThat(run.path("state").asString()).isEqualTo("PUBLISHED");
        assertThat(run.path("pass").asInt()).isEqualTo(1);
    }

    /** The specifications that stand one way, as a count of the coverage page opens them. */
    private String standingList(String ofMilestone, String standing) {
        return ledger.owner().page(ofMilestone + "&kind=spec&standing=" + standing).path("rows").toString();
    }

    private JsonNode purposes() {
        return agent.does("ledger_tests", Map.of("project", SHOP, "view", "purposes", "milestone", MILESTONE)).path("purposes");
    }

    /** The work names the case as the only one that it lost, with the session that took it out and the reason. */
    private void assertDropped(Unit unit, String record, String testCase, String reason) {
        JsonNode dropped = agent.reads(unit, record).path("dropped_cases");
        assertThat(dropped.size()).isEqualTo(1);
        assertThat(dropped.get(0).path("case_id").asString()).isEqualTo(testCase);
        assertThat(dropped.get(0).path("by").asString()).isEqualTo(agent.author());
        assertThat(dropped.get(0).path("reason").asString()).isEqualTo(reason);
    }

    private long version(String testCase) {
        return agent.does("ledger_tests", Map.of("project", SHOP, "view", "case", "id", testCase)).path("test_case").path("version")
                .asLong();
    }

    /** No way of reporting is open while a case of the work is not met: a deliverable, alone or in a batch, or a change of state. */
    private void assertUnmet(Unit unit, String record) {
        Map<String, String> evidence = Map.of("attachment_id", agent.evidence("The change of the total"));
        assertThat(agent.delivers(unit, record, evidence).refusal()).isEqualTo(UNMET);
        assertThat(agent.batch(List.of(operation("record_deliverable", with(agent.deliverable(unit, record), evidence)))).refusal())
                .isEqualTo(UNMET);
        agent.delivers(unit, record, with(evidence, Map.of("mark_done", false))).data();
        assertThat(agent.moves(unit, record, unit.reported(), evidence).refusal()).isEqualTo(UNMET);
        assertThat(agent.state(record)).isNotEqualTo(unit.reported());
    }

    private Session.Answer report(Unit unit, String record, Map<String, String> more) {
        return agent.delivers(unit, record, with(Map.of("attachment_id", agent.evidence("The change of the total")), more));
    }

    private static Map<String, Object> newCase() {
        return Map.of("project_id", SHOP, "kind", "UNIT", "title", "The total subtracts the discount", "purpose",
                "A discounted cart costs less", "milestones", List.of(MILESTONE), "reason", Session.REASON);
    }

    private String testCase() {
        return agent.does("ledger_test_case_save", newCase()).path("id").asString();
    }

    private static Map<String, Object> run() {
        return Map.of("project_id", SHOP, "milestone", MILESTONE, "run_key", "run-" + UUID.randomUUID(), "reason", Session.REASON);
    }

    private void results(String number, String outcome) {
        agent.does("ledger_test_results", with(run(), Map.of("results", List.of(Map.of("case_id", number, "outcome", outcome)))));
    }

    private String workOfMilestone(Unit unit) {
        return agent.does(unit.saveTool(), with(unit.fields(), Map.of("project_id", SHOP, "milestone", MILESTONE,
                "reason", Session.REASON))).path("id").asString();
    }

    private String taskWithScope(String... numbers) {
        String task = workOfMilestone(Unit.TASK);
        for (String number : numbers) {
            includes(Unit.TASK, task, number);
        }
        return task;
    }

    /** Puts the case into the test scope of the work and answers the number of the link. */
    private int includes(Unit unit, String record, String number) {
        return agent.batch(List.of(include(unit, record, number))).data().path("results").get(0).path("link_no").asInt();
    }

    private static Map<String, Object> include(Unit unit, String record, String number) {
        return operation("test_link", Map.of("project_id", SHOP, "entity", unit.token(), "id", record, "action", "add",
                "mode", "INCLUDE", "kind", "CASE", "pattern", number));
    }

    /** Sends a file in the steps of the guide: the plan of the command line, the ticket of the tool, the file, the call that reads it. */
    private JsonNode upload(String tool, String command, Path file, Map<String, Object> input) throws IOException {
        return hooked.does(tool, send(tool, command, file, input));
    }

    /**
     * Sends the file and has the server read it by itself: the call is answered while the work waits, and the same call, under
     * the same operation key, is sent until it answers with the end of the work.
     */
    private JsonNode inBackground(String tool, String command, Path file, Map<String, Object> input)
            throws IOException, InterruptedException {
        Map<String, Object> call = with(send(tool, command, file, input),
                Map.of("background", true, "operationKey", UUID.randomUUID().toString()));
        AtomicReference<JsonNode> answer = new AtomicReference<>(hooked.does(tool, call));
        assertThat(answer.get().path("background").path("state").asString()).isEqualTo("WAITING");
        Waits.untilOrFail("the end of the work of " + tool, Duration.ofSeconds(60), () -> {
            answer.set(hooked.does(tool, call));
            return answer.get().path("background").isMissingNode();
        });
        return answer.get();
    }

    /** Stages and sends the file, and answers the call that has the server read it. */
    private Map<String, Object> send(String tool, String command, Path file, Map<String, Object> input) throws IOException {
        JsonMapper mapper = JsonMapper.builder().build();
        JsonNode plan = mapper.readTree(ledger.product().cli(command, "plan", file.toString()));
        Map<String, Object> announced = new LinkedHashMap<>();
        plan.forEachEntry((name, value) -> {
            if (List.of("size", "sha256", "format").contains(name)) {
                announced.put(name, value);
            }
        });
        Map<String, Object> call = with(input, Map.of("project_id", SHOP, "reason", Session.REASON));
        JsonNode staged = hooked.does(tool, with(call, Map.of("upload", announced)));
        Path staging = Files.writeString(file.resolveSibling(tool + ".json"), mapper.writeValueAsString(staged), StandardCharsets.UTF_8);
        ledger.product().cli(command, "send", file.toString(), "--staging=" + staging, "--url=" + ledger.product().mcpAddress());
        return with(call, Map.of("ingest_id", staged.path("upload").path("ingest_id").asString()));
    }
}
