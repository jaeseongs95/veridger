// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assertj.core.groups.Tuple;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.TestCaseCalls;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import tools.jackson.databind.JsonNode;

/**
 * The test case catalog tools over MCP: {@code ledger_test_case_save}, {@code ledger_test_sync},
 * {@code ledger_test_results}, {@code ledger_link(kind=test_case_milestone)}, {@code ledger_batch(op=test_case_save)},
 * {@code ledger_tests}, and the cases that work lost.
 */
@VeridgerKind("INT")
@McpServerTest
class TestCaseToolsTest {

    private static final String MILESTONE = "M1";
    private static final String MILESTONE_TWO = "M2";
    private static final String SUITE = "backend";

    private static Map<String, Object> call(String author, Object... pairs) {
        return Calls.write(author, pairs);
    }

    private static Map<String, Object> read(String project, Object... pairs) {
        Map<String, Object> arguments = Calls.pairs(pairs);
        arguments.put("project", project);
        return arguments;
    }

    private static Map<String, Object> result(String caseId, String outcome) {
        return TestCaseCalls.result(caseId, outcome);
    }

    private static void enableTests(Scenario scenario) {
        TestCaseCalls.enable(scenario);
    }

    private static void turnOnTestGate(Scenario scenario) {
        TestCaseCalls.attribute(scenario, "test_gate", true);
    }

    private static String milestoneId(Scenario scenario, String name) {
        return scenario.bean(MilestoneService.class).list(scenario.projectId(), true).stream()
                .filter(m -> name.equals(m.name())).findFirst().orElseThrow().id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0847")
    @Test
    @DisplayName("TCM-MCP-01: ledger_test_case_save, ledger_test_sync, and ledger_test_results are write tools, and ledger_tests is a read tool with its views and filters")
    void theToolsHaveTheirContract(McpSession session) {
        assertThat(ToolContract.WRITE).contains("ledger_test_case_save", "ledger_test_sync", "ledger_test_results");
        assertThat(ToolContract.READ).contains("ledger_tests");

        SchemaView save = SchemaView.of(session.mapper(), session.tool("ledger_test_case_save").inputSchema());
        assertThat(save.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(save.properties()).containsKeys("id", "expected_version", "kind", "title", "purpose",
                "preconditions", "inputs", "steps", "expected_result", "postconditions", "environment", "priority",
                "tags", "state", "milestone_ids", "milestones", "_hostAttestation").doesNotContainKey("spec_ids");
        assertThat(save.at("priority").orElseThrow().allowed()).containsExactly("", "P1", "P2", "P3");
        assertThat(save.at("state").orElseThrow().allowed()).containsExactly("ACTIVE", "RETIRED");

        SchemaView sync = SchemaView.of(session.mapper(), session.tool("ledger_test_sync").inputSchema());
        assertThat(sync.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(sync.properties()).containsKeys("milestone_id", "milestone", "milestone_ids", "milestones",
                "suite", "tests", "upload", "ingest_id", "source_ref", "_hostAttestation");
        assertThat(sync.at("tests[].case_kind").orElseThrow().allowed()).contains("UNIT", "INT", "E2E");
        // a manifest file is always a manifest, so its upload names no format
        assertThat(sync.at("upload").orElseThrow().properties()).containsOnlyKeys("size", "sha256");

        SchemaView results = SchemaView.of(session.mapper(), session.tool("ledger_test_results").inputSchema());
        assertThat(results.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(results.properties()).containsKeys("results", "upload", "ingest_id", "_hostAttestation");
        assertThat(results.at("results[].outcome").orElseThrow().allowed())
                .containsExactlyInAnyOrder("PASS", "FAIL", "ERROR", "SKIP");
        assertThat(results.at("results[].parts[].outcome").orElseThrow().allowed())
                .containsExactlyInAnyOrder("PASS", "FAIL", "ERROR", "SKIP");
        assertThat(results.at("upload.format").orElseThrow().allowed()).containsExactlyInAnyOrder("JUNIT_XML", "TEST_NDJSON");

        SchemaView tests = SchemaView.of(session.mapper(), session.tool("ledger_tests").inputSchema());
        assertThat(tests.required()).containsExactly("project");
        assertThat(tests.properties()).containsKeys("view", "milestone_id", "milestone", "id", "kind", "state",
                "priority", "spec_id", "without_test", "contains", "unmet_only", "_hostAttestation");
        assertThat(tests.at("view").orElseThrow().allowed())
                .containsExactly("catalog", "case", "runs", "run", "gaps", "links", "tags", "purposes", "coverage");
        assertThat(tests.at("state").orElseThrow().allowed()).containsExactly("ACTIVE", "RETIRED");
        assertThat(tests.at("priority").orElseThrow().allowed()).containsExactly("P1", "P2", "P3");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7502")
    @Test
    @DisplayName("TCM-MCP-02: a project without test cases refuses writes with TESTS_DISABLED; with them on, an agent syncs three cases, records a run with one failure, and reads catalog+tally, case detail, gaps, runs, unmet results, and paged/filtered catalog; removed views revision/diff are rejected")
    void aCatalogARunAndTheirReads(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        assertThat(session.failed("ledger_test_sync", TestCaseCalls.sync(project, SUITE,
                List.of(TestCaseCalls.test("a.CaseTest.one()", "UNIT")), "milestone", MILESTONE)).code())
                .isEqualTo("TESTS_DISABLED");
        assertThat(session.failed("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "kind",
                "UNIT", "title", "Blocked case", "purpose", "Should be refused while disabled")).code())
                .isEqualTo("TESTS_DISABLED");
        enableTests(scenario);
        String one = TestCaseCalls.create(session, project, "UNIT", "Case one of CaseTest");
        String two = TestCaseCalls.create(session, project, "UNIT", "Case two of CaseTest");
        String three = TestCaseCalls.create(session, project, "UNIT", "Case three of OtherTest");

        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", TestCaseCalls.sync(project, SUITE,
                List.of(TestCaseCalls.test("a.CaseTest.one()", "UNIT", one),
                        TestCaseCalls.test("a.CaseTest.two()", "UNIT", two),
                        TestCaseCalls.test("b.OtherTest.three()", "UNIT", three)), "milestone", MILESTONE),
                WriteOutputs.TestSynced.class);
        assertThat(synced.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(synced.tests()).isEqualTo(3);
        assertThat(synced.linkedCases()).isEqualTo(3);
        assertThat(synced.milestoneLinked()).isEqualTo(3);
        assertThat(synced.milestoneIds()).hasSize(1);

        WriteOutputs.TestResultsRecorded run = session.ok("ledger_test_results", call(Scenario.AUTHOR, "project_id",
                project, "milestone", MILESTONE, "run_key", "ci-1", "results", List.of(result(one, "PASS"),
                        result(two, "FAIL"), result(three, "PASS"))),
                WriteOutputs.TestResultsRecorded.class);
        assertThat(run.pass()).isEqualTo(2);
        assertThat(run.fail()).isEqualTo(1);
        assertThat(run.met()).isEqualTo(2);
        assertThat(run.unmet()).isEqualTo(1);

        TestOutputs.Tests catalogWithTally = session.ok("ledger_tests", read(project, "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(catalogWithTally.view()).isEqualTo("catalog");
        assertThat(catalogWithTally.cases()).hasSize(3);
        TestOutputs.Tally tally = Objects.requireNonNull(catalogWithTally.tally());
        assertThat(tally.members()).isEqualTo(3);
        assertThat(tally.met()).isEqualTo(2);
        assertThat(tally.failed()).isEqualTo(1);
        assertThat(tally.satisfied()).isFalse();

        String firstCaseId = Objects.requireNonNull(catalogWithTally.cases()).getFirst().id();
        TestOutputs.Tests singleCase = session.ok("ledger_tests", read(project, "view", "case", "id", firstCaseId),
                TestOutputs.Tests.class);
        assertThat(singleCase.view()).isEqualTo("case");
        TestOutputs.Case firstCase = Objects.requireNonNull(singleCase.testCase());
        assertThat(firstCase.id()).isEqualTo(firstCaseId);
        assertThat(firstCase.kind()).isEqualTo("UNIT");
        assertThat(firstCase.title()).isEqualTo("Case one of CaseTest");
        assertThat(firstCase.purpose()).isEqualTo("Verify Case one of CaseTest");
        assertThat(Objects.requireNonNull(firstCase.test()).name()).isEqualTo("a.CaseTest.one()");
        assertThat(firstCase.milestoneIds()).containsExactlyElementsOf(synced.milestoneIds());

        // Removed v16 views revision and diff are rejected with VALIDATION_FAILED
        for (String removedView : List.of("revision", "diff")) {
            ToolError badView = session.failed("ledger_tests", read(project, "view", removedView, "milestone", MILESTONE));
            assertThat(badView.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(badView.issues()).extracting(ToolError.Issue::path).containsExactly("view");
        }

        TestOutputs.Tests gaps = session.ok("ledger_tests", read(project, "view", "gaps", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(gaps.gaps()).extracting(TestOutputs.Gap::caseId, TestOutputs.Gap::standing)
                .containsExactly(Tuple.tuple(two, "FAIL"));

        TestOutputs.Tests runs = session.ok("ledger_tests", read(project, "view", "runs", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(runs.runs()).extracting(TestOutputs.Run::id).containsExactly(run.runId());

        TestOutputs.Tests unmet = session.ok("ledger_tests", read(project, "view", "run", "id", run.runId(),
                "unmet_only", true), TestOutputs.Tests.class);
        assertThat(unmet.results()).extracting(TestOutputs.Result::caseId, TestOutputs.Result::outcome)
                .containsExactly(Tuple.tuple(two, "FAIL"));

        TestOutputs.Tests first = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2),
                TestOutputs.Tests.class);
        assertThat(first.cases()).hasSize(2);
        assertThat(first.truncated()).isTrue();
        TestOutputs.Tests second = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2,
                "cursor", Objects.requireNonNull(first.nextCursor())), TestOutputs.Tests.class);
        assertThat(second.cases()).extracting(TestOutputs.Case::id).containsExactly(three);
        assertThat(second.truncated()).isFalse();
        TestOutputs.Tests numbers = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2,
                "fields", List.of("cases.id")), TestOutputs.Tests.class);
        assertThat(numbers.truncated()).as("a page of chosen fields says that there is more").isTrue();
        assertThat(numbers.nextCursor()).isEqualTo(first.nextCursor());

        TestOutputs.Tests filtered = session.ok("ledger_tests", read(project, "view", "catalog", "contains",
                "casetest"), TestOutputs.Tests.class);
        assertThat(filtered.cases()).extracting(TestOutputs.Case::id).containsExactly(one, two);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10072")
    @Test
    @DisplayName("ledger_issue and ledger_task list the cases that the work lost before they were met, with who took them out, when and why, and leave the list out when there are none")
    void theWorkListsTheCasesItLost(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        enableTests(scenario);
        String lost = TestCaseCalls.create(session, project, "UNIT", "The export keeps its columns", "milestones",
                List.of(MILESTONE));
        String task = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(project, "work that loses a case", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();
        String issue = session.ok("ledger_issue_save", Args.from(session.mapper(),
                Calls.IssueSave.create(project, "issue that loses a case", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();
        Map<String, String> work = Map.of("task", task, "issue", issue);
        String why = "The export was removed";
        for (Map<String, Object> change : List.of(Map.<String, Object>of("action", "add", "kind", "CASE", "pattern", lost),
                Map.<String, Object>of("action", "remove", "link_no", 1))) {
            work.forEach((entity, id) -> {
                assertThat(session.ok("ledger_" + entity, Args.of().with("id", id), JsonNode.class).has("dropped_cases"))
                        .isFalse();
                Map<String, Object> op = new HashMap<>(change);
                op.putAll(Map.of("op", "test_link", "project_id", project, "entity", entity, "id", id, "reason", why));
                Map<String, Object> ops = call(Scenario.AUTHOR, "ops", List.of(op));
                ops.remove("reason");
                session.ok("ledger_batch", ops, JsonNode.class);
            });
        }

        work.forEach((entity, id) -> {
            JsonNode dropped = session.ok("ledger_" + entity, Args.of().with("id", id), JsonNode.class)
                    .path("dropped_cases");
            assertThat(dropped.size()).as(entity).isEqualTo(1);
            assertThat(dropped.get(0).path("case_id").asString()).isEqualTo(lost);
            assertThat(dropped.get(0).path("title").asString()).isEqualTo("The export keeps its columns");
            assertThat(dropped.get(0).path("by").asString()).isEqualTo(Scenario.AUTHOR);
            assertThat(dropped.get(0).path("at").asString()).isNotBlank();
            assertThat(dropped.get(0).path("reason").asString()).isEqualTo(why);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10276")
    @Test
    @DisplayName("ledger_batch takes the action and the entity of test_link and test_tag in any case and an empty mode as INCLUDE, as it always has and as the schema allows; a value that is none of them is refused with its name")
    void otherSpellingsStayValid(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        enableTests(scenario);
        TestCaseCalls.create(session, project, "UNIT", "Case one", "milestones", List.of(MILESTONE));
        String task = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(project, "scoped task", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();
        Map<String, Object> scope = Map.of("op", "test_link", "project_id", project, "entity", "TASK", "id", task, "action", "ADD",
                "mode", "", "kind", "KIND", "pattern", "UNIT", "reason", Scenario.REASON);
        Map<String, Object> tag = Map.of("op", "test_tag", "project_id", project, "action", "CREATE", "code", "SLOW", "name", "slow",
                "reason", Scenario.REASON);

        session.ok("ledger_batch", batch(List.of(scope, tag)), JsonNode.class);

        assertThat(Objects.requireNonNull(session.ok("ledger_tests", read(project, "view", "links", "id", task),
                TestOutputs.Tests.class).links()).links()).extracting(TestOutputs.Link::mode).containsExactly("INCLUDE");
        for (Map<String, Object> op : List.of(scope, tag)) {
            Map<String, Object> unknown = new HashMap<>(op);
            unknown.put("action", "ERASE");
            ToolError refused = session.failed("ledger_batch", batch(List.of(unknown)));
            assertThat(refused.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(refused.issues()).extracting(ToolError.Issue::path).allSatisfy(path -> assertThat(path).endsWith("action"));
        }
    }

    private static Map<String, Object> batch(List<Map<String, Object>> ops) {
        Map<String, Object> arguments = call(Scenario.AUTHOR, "ops", ops);
        arguments.remove("reason");
        return arguments;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0849")
    @Test
    @DisplayName("TCM-MCP-03: in one batch an agent gives a task of the milestone a test scope and asks for a waiver of a case; a reviewer approves the waiver with ledger_review, test_plan is rejected by ledger_review, and ledger_tests shows the waived case")
    void aScope(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        enableTests(scenario);
        String one = TestCaseCalls.create(session, project, "UNIT", "Case one", "milestones", List.of(MILESTONE));
        String two = TestCaseCalls.create(session, project, "UNIT", "Case two", "milestones", List.of(MILESTONE));
        TestCaseCalls.create(session, project, "E2E", "Case out of the scope", "milestones", List.of(MILESTONE));
        String task = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(project, "scoped task", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();

        Map<String, Object> ops = call(Scenario.AUTHOR, "ops", List.of(
                Map.of("op", "test_link", "project_id", project, "entity", "task", "id", task, "action", "add",
                        "kind", "KIND", "pattern", "UNIT", "reason", Scenario.REASON)));
        ops.remove("reason");
        JsonNode batch = session.ok("ledger_batch", ops, JsonNode.class);
        JsonNode scoped = batch.path("results").get(0);
        assertThat(scoped.path("link_no").asInt()).isEqualTo(1);
        assertThat(scoped.path("members").asInt()).isEqualTo(2);

        // Removed test_plan entity is rejected by ledger_review
        ToolError badEntity = session.failed("ledger_review", call(Scenario.REVIEWER, "entity", "test_plan",
                "id", project, "expected_version", 0L, "to", "VERIFIED"));
        assertThat(badEntity.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badEntity.issues()).extracting(ToolError.Issue::path).containsExactly("entity");

        TestOutputs.Tests scope = session.ok("ledger_tests", read(project, "view", "links", "id", task),
                TestOutputs.Tests.class);
        assertThat(Objects.requireNonNull(scope.links()).links()).extracting(TestOutputs.Link::pattern)
                .containsExactly("UNIT");
        assertThat(scope.gaps()).extracting(TestOutputs.Gap::caseId, TestOutputs.Gap::standing).containsExactlyInAnyOrder(
                Tuple.tuple(one, "NOT_RUN"),
                Tuple.tuple(two, "NOT_RUN"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7503")
    @Test
    @DisplayName("TCM-MCP-06: ledger_test_case_save creates and edits manual/automated cases with optimistic locking and validation, ledger_batch(op=test_case_save) runs atomically, and ledger_tests filters by kind/priority/state")
    void testCaseSaveCreateEditLockValidationAndBatch(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        enableTests(scenario);

        // 1. Create a manual test case with full QA specification fields linked to M1
        WriteOutputs.TestCaseSaved created = session.ok("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project,
                "kind", "MANUAL",
                "title", "Verify manual login lockout",
                "purpose", "Ensure repeated failed logins lock the account cleanly",
                "preconditions", "A seeded user account exists",
                "steps", "1. Enter wrong password 5 times\n2. Attempt valid login",
                "expected_result", "Account returns locked error on the 6th attempt",
                "priority", "P1",
                "tags", TestCaseCalls.tags(session, project, "SMOKE", "AUTH"),
                "milestones", List.of(MILESTONE)),
                WriteOutputs.TestCaseSaved.class);
        assertThat(created.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(created.id()).isEqualTo(scenario.code() + "-TC-MANUAL-0001");
        assertThat(created.kind()).isEqualTo("MANUAL");
        assertThat(created.state()).isEqualTo("ACTIVE");
        assertThat(created.version()).isZero();
        assertThat(created.milestoneIds()).containsExactly(milestoneId(scenario, MILESTONE));

        // 2. Read back via view=case (and default view when id is given)
        TestOutputs.Tests detail = session.ok("ledger_tests", read(project, "id", created.id()),
                TestOutputs.Tests.class);
        assertThat(detail.view()).isEqualTo("case");
        TestOutputs.Case detailCase = Objects.requireNonNull(detail.testCase());
        assertThat(detailCase.title()).isEqualTo("Verify manual login lockout");
        assertThat(detailCase.purpose()).isEqualTo("Ensure repeated failed logins lock the account cleanly");
        assertThat(detailCase.preconditions()).isEqualTo("A seeded user account exists");
        assertThat(detailCase.priority()).isEqualTo("P1");
        assertThat(detailCase.test()).isNull();
        assertThat(detailCase.tags()).containsExactly("AUTH", "SMOKE");
        assertThat(session.ok("ledger_tests", read(project, "view", "tags"), TestOutputs.Tests.class).tags())
                .containsExactly(new TestOutputs.Tag("AUTH", "auth", "ACTIVE", 0L),
                        new TestOutputs.Tag("SMOKE", "smoke", "ACTIVE", 0L));
        ToolError unknownTag = session.failed("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project,
                "kind", "MANUAL", "title", "t", "purpose", "p", "tags", List.of("smoke")));
        assertThat(unknownTag.code()).isEqualTo("CODE_INVALID");
        assertThat(unknownTag.message()).contains("AUTH, SMOKE");
        assertThat(detailCase.version()).isZero();

        // 3. Record manual result by case_id
        WriteOutputs.TestResultsRecorded manualRun = session.ok("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone", MILESTONE, "run_key", "manual-run-1",
                "results", List.of(Map.of("case_id", created.id(), "outcome", "PASS"))),
                WriteOutputs.TestResultsRecorded.class);
        assertThat(manualRun.pass()).isEqualTo(1);
        assertThat(manualRun.met()).isEqualTo(1);

        // 4. Edit with expected_version=0: update title, clear preconditions with "", keep purpose unchanged
        WriteOutputs.TestCaseSaved edited = session.ok("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project,
                "id", created.id(),
                "expected_version", 0L,
                "title", "Verify manual login lockout threshold",
                "preconditions", ""),
                WriteOutputs.TestCaseSaved.class);
        assertThat(edited.version()).isEqualTo(1L);
        assertThat(edited.title()).isEqualTo("Verify manual login lockout threshold");

        TestOutputs.Case afterEdit = Objects.requireNonNull(session.ok("ledger_tests",
                read(project, "view", "case", "id", created.id()), TestOutputs.Tests.class).testCase());
        assertThat(afterEdit.title()).isEqualTo("Verify manual login lockout threshold");
        assertThat(afterEdit.purpose()).isEqualTo("Ensure repeated failed logins lock the account cleanly");
        assertThat(afterEdit.preconditions()).isNull();
        assertThat(afterEdit.version()).isEqualTo(1L);

        // 5. Validation & optimistic-lock refusals
        ToolError stale = session.failed("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "id", created.id(), "expected_version", 0L, "title", "Stale update"));
        assertThat(stale.code()).isEqualTo("VERSION_CONFLICT");

        ToolError immutableKind = session.failed("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "id", created.id(), "expected_version", 1L, "kind", "SEC"));
        assertThat(immutableKind.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(immutableKind.issues()).extracting(ToolError.Issue::path).containsExactly("kind");

        ToolError blankTitle = session.failed("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "id", created.id(), "expected_version", 1L, "title", ""));
        assertThat(blankTitle.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(blankTitle.issues()).extracting(ToolError.Issue::path).containsExactly("title");

        // 6. ledger_batch(op="test_case_save"): create an SEC case and edit the MANUAL case atomically
        Map<String, Object> batchCall = call(Scenario.AUTHOR, "ops", List.of(
                Map.of("op", "test_case_save", "project_id", project, "kind", "SEC",
                        "title", "Reject forged attestation",
                        "purpose", "Verify server rejects tampered attestation signatures",
                        "priority", "P2", "reason", Scenario.REASON),
                Map.of("op", "test_case_save", "project_id", project, "id", created.id(),
                        "expected_version", 1L, "priority", "P2", "reason", Scenario.REASON)));
        batchCall.remove("reason");
        JsonNode batch = session.ok("ledger_batch", batchCall, JsonNode.class);
        assertThat(batch.path("count").asInt()).isEqualTo(2);
        String secId = batch.path("results").get(0).path("id").asString();
        assertThat(secId).isEqualTo(scenario.code() + "-TC-SEC-0001");
        assertThat(batch.path("results").get(1).path("version").asLong()).isEqualTo(2L);

        // 7. Filter catalog by kind, priority, and state
        TestOutputs.Tests secOnly = session.ok("ledger_tests", read(project, "view", "catalog",
                "kind", "SEC", "priority", "P2", "state", "ACTIVE"), TestOutputs.Tests.class);
        assertThat(secOnly.cases()).extracting(TestOutputs.Case::id, TestOutputs.Case::kind, TestOutputs.Case::priority)
                .containsExactly(Tuple.tuple(secId, "SEC", "P2"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10063")
    @Test
    @DisplayName("the catalog of ledger_tests is narrowed to the cases that carry a tag, in its own project and together with the "
            + "other filters; a code that the project does not have is refused")
    void theCatalogIsNarrowedByATag(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        Scenario other = scenario.anotherProject();
        enableTests(other);
        TestCaseCalls.tags(session, project, "SMOKE", "SLOW");
        TestCaseCalls.tags(session, other.projectId(), "SMOKE");
        String smoke = taggedCase(session, project, "UNIT", "SMOKE", "SLOW");
        taggedCase(session, project, "UNIT", "SLOW");
        taggedCase(session, project, "UNIT");
        String smokeByHand = taggedCase(session, project, "MANUAL", "SMOKE");
        taggedCase(session, other.projectId(), "UNIT", "SMOKE");

        TestOutputs.Tests first = session.ok("ledger_tests", read(project, "view", "catalog", "tag", "SMOKE", "max_rows", 1),
                TestOutputs.Tests.class);
        assertThat(first.cases()).extracting(TestOutputs.Case::id).containsExactly(smoke);
        assertThat(session.ok("ledger_tests", read(project, "view", "catalog", "tag", "SMOKE", "max_rows", 1, "cursor",
                Objects.requireNonNull(first.nextCursor())), TestOutputs.Tests.class).cases())
                .extracting(TestOutputs.Case::id).containsExactly(smokeByHand);
        assertThat(session.ok("ledger_tests", read(project, "view", "catalog", "tag", "SMOKE", "kind", "MANUAL"),
                TestOutputs.Tests.class).cases()).extracting(TestOutputs.Case::id).containsExactly(smokeByHand);
        assertThat(session.failed("ledger_tests", read(project, "view", "catalog", "tag", "smoke")).code())
                .isEqualTo("NOT_FOUND");
    }

    private static String taggedCase(McpSession session, String project, String kind, String... tags) {
        return session.ok("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "kind", kind, "title",
                "Tagged case", "purpose", "Is found by its tags", "tags", List.of(tags)), WriteOutputs.TestCaseSaved.class).id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9675")
    @Test
    @DisplayName("an empty priority clears the priority of a case in ledger_test_case_save and in ledger_batch; another text is "
            + "refused with the allowed values")
    void anEmptyPriorityClearsItOnEdit(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        String single = priorityCase(session, project, "prio.single");
        String batched = priorityCase(session, project, "prio.batch");

        session.ok("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "id", single,
                "expected_version", 0L, "priority", ""), WriteOutputs.TestCaseSaved.class);
        session.ok("ledger_batch", batchOf(Map.of("op", "test_case_save", "project_id", project, "id", batched,
                "expected_version", 0L, "priority", "", "reason", Scenario.REASON)), JsonNode.class);

        assertThat(priorityOf(session, project, single)).isNull();
        assertThat(priorityOf(session, project, batched)).isNull();

        ToolError unknown = session.failed("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project,
                "id", single, "expected_version", 1L, "priority", "P9"));
        assertThat(unknown.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(unknown.issues()).extracting(ToolError.Issue::path).containsExactly("priority");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9676")
    @Test
    @DisplayName("an edit without tags keeps the tags of a case and an empty list of tags clears them, in ledger_test_case_save and in "
            + "ledger_batch")
    void anEmptyListOfTagsClearsThemOnEdit(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        TestCaseCalls.tags(session, project, "SMOKE");
        String single = TestCaseCalls.create(session, project, "UNIT", "Saved alone", "tags", List.of("SMOKE"));
        String batched = TestCaseCalls.create(session, project, "UNIT", "Saved in a batch", "tags", List.of("SMOKE"));

        session.ok("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "id", single,
                "expected_version", 0L, "title", "Renamed alone"), WriteOutputs.TestCaseSaved.class);
        session.ok("ledger_batch", batchOf(Map.of("op", "test_case_save", "project_id", project, "id", batched,
                "expected_version", 0L, "title", "Renamed in a batch", "reason", Scenario.REASON)), JsonNode.class);
        assertThat(tagsOf(session, project, single)).containsExactly("SMOKE");
        assertThat(tagsOf(session, project, batched)).containsExactly("SMOKE");

        session.ok("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "id", single,
                "expected_version", 1L, "tags", List.of()), WriteOutputs.TestCaseSaved.class);
        session.ok("ledger_batch", batchOf(Map.of("op", "test_case_save", "project_id", project, "id", batched,
                "expected_version", 1L, "tags", List.of(), "reason", Scenario.REASON)), JsonNode.class);
        assertThat(tagsOf(session, project, single)).isEmpty();
        assertThat(tagsOf(session, project, batched)).isEmpty();
    }

    /** A call of {@code ledger_batch} with one operation, which carries its reason itself. */
    private static Map<String, Object> batchOf(Map<String, Object> op) {
        Map<String, Object> batch = call(Scenario.AUTHOR, "ops", List.of(op));
        batch.remove("reason");
        return batch;
    }

    /** The tags of the case as the tool answers them; the answer has no such field for a case without tags. */
    private static List<String> tagsOf(McpSession session, String project, String id) {
        JsonNode found = session.ok("ledger_tests", read(project, "view", "case", "id", id), JsonNode.class).path("test_case");
        assertThat(found.path("id").asString()).isEqualTo(id);
        return found.path("tags").valueStream().map(JsonNode::asString).toList();
    }

    private static String priorityCase(McpSession session, String project, String title) {
        return TestCaseCalls.create(session, project, "UNIT", title, "priority", "P1");
    }

    private static @Nullable String priorityOf(McpSession session, String project, String id) {
        return Objects.requireNonNull(session.ok("ledger_tests", read(project, "view", "case", "id", id),
                TestOutputs.Tests.class).testCase()).priority();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7504")
    @Test
    @DisplayName("TCM-MCP-07: ledger_link(test_case_milestone) links/unlinks across milestones, results for a milestone without cases or for a case outside it are refused, a sync that leaves a case out keeps its milestones, and a case without a result that an open task counts by its tag takes other tags, leaves a milestone and is retired")
    void casesAreLinkedUnlinkedAndRetired(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        scenario.bean(MilestoneService.class).add(project, MILESTONE_TWO, null);
        String m1Id = milestoneId(scenario, MILESTONE);
        String m2Id = milestoneId(scenario, MILESTONE_TWO);
        enableTests(scenario);
        turnOnTestGate(scenario);

        // Create two cases without linking them to any milestone yet
        TestCaseCalls.tags(session, project, "GUARD", "OTHER");
        String caseA = TestCaseCalls.create(session, project, "UNIT", "Case A", "tags", List.of("GUARD"));
        String caseB = TestCaseCalls.create(session, project, "UNIT", "Case B", "tags", List.of("GUARD"));

        // Recording results on a milestone with zero linked cases fails TEST_MILESTONE_EMPTY
        ToolError emptyMs = session.failed("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "empty-1",
                "results", List.of(result(caseA, "PASS"))));
        assertThat(emptyMs.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(emptyMs.issues()).extracting(ToolError.Issue::path).containsExactly("milestone_id");

        // Link caseA to M1 and M2 via ledger_link(kind=test_case_milestone)
        WriteOutputs.Linked linkedM1 = session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA, "b", m1Id), WriteOutputs.Linked.class);
        assertThat(linkedM1.removed()).isFalse();
        session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA, "b", m2Id), WriteOutputs.Linked.class);

        TestOutputs.Case loadedA = Objects.requireNonNull(session.ok("ledger_tests",
                read(project, "view", "case", "id", caseA), TestOutputs.Tests.class).testCase());
        assertThat(loadedA.milestoneIds()).containsExactlyInAnyOrder(m1Id, m2Id);

        // Submitting results for unlinked caseB on M1 fails TEST_CASE_NOT_IN_MILESTONE
        ToolError notInMs = session.failed("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "unlinked-1",
                "results", List.of(result(caseB, "PASS"))));
        assertThat(notInMs.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(notInMs.issues()).extracting(ToolError.Issue::path).containsExactly("results[0]");

        // A sync of tests that leaves caseA out keeps it in the milestone
        session.ok("ledger_test_sync", TestCaseCalls.sync(project, SUITE,
                List.of(TestCaseCalls.test("ag.GuardTest.b()", "UNIT", caseB))), WriteOutputs.TestSynced.class);
        assertThat(TestCaseCalls.read(session, project, caseA).milestoneIds()).containsExactlyInAnyOrder(m1Id, m2Id);

        // An open task counts both cases by their tag, which keeps neither the tag nor the milestone nor the state of a case
        session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseB, "b", m1Id), WriteOutputs.Linked.class);
        String task = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(project, "protected task", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();
        Map<String, Object> scopeBatch = call(Scenario.AUTHOR, "ops", List.of(
                Map.of("op", "test_link", "project_id", project, "entity", "task", "id", task, "action", "add",
                        "kind", "TAG", "pattern", "GUARD", "reason", Scenario.REASON)));
        scopeBatch.remove("reason");
        session.ok("ledger_batch", scopeBatch, JsonNode.class);

        session.ok("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "id", caseA, "expected_version", 0L, "tags", List.of("OTHER")), JsonNode.class);

        // The case has no result yet; it leaves M1 and keeps its link to M2, and then it is retired
        WriteOutputs.Linked unlinked = session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA, "b", m1Id, "remove", true),
                WriteOutputs.Linked.class);
        assertThat(unlinked.removed()).isTrue();
        TestOutputs.Case afterUnlink = Objects.requireNonNull(session.ok("ledger_tests",
                read(project, "view", "case", "id", caseA), TestOutputs.Tests.class).testCase());
        assertThat(afterUnlink.milestoneIds()).containsExactly(m2Id);
        session.ok("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "id", caseA, "expected_version", 1L, "state", "RETIRED"), JsonNode.class);
        assertThat(TestCaseCalls.read(session, project, caseA).state()).isEqualTo("RETIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9677")
    @Test
    @DisplayName("TCM-MCP-08: the view without a name follows the ID (TC- or TR-), and the milestones of a "
            + "sync are told apart when an operation key is used again")
    void defaultViewsAndReceipts(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        String m1Id = milestoneId(scenario, MILESTONE);
        enableTests(scenario);

        // 1) Default view resolves TC- -> case and TR- -> run automatically
        String caseId = TestCaseCalls.create(session, project, "SEC", "Case of the default view", "milestone_ids",
                List.of(m1Id));
        WriteOutputs.TestResultsRecorded run = session.ok("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "rt-run-1",
                "results", List.of(result(caseId, "PASS"))), WriteOutputs.TestResultsRecorded.class);
        TestOutputs.Tests defaultCaseView = session.ok("ledger_tests", read(project, "id", caseId),
                TestOutputs.Tests.class);
        assertThat(defaultCaseView.view()).isEqualTo("case");
        assertThat(Objects.requireNonNull(defaultCaseView.testCase()).id()).isEqualTo(caseId);
        TestOutputs.Tests defaultRunView = session.ok("ledger_tests", read(project, "id", run.runId()),
                TestOutputs.Tests.class);
        assertThat(defaultRunView.view()).isEqualTo("run");
        assertThat(Objects.requireNonNull(defaultRunView.run()).id()).isEqualTo(run.runId());

        // 2) Unambiguous receipt framing: reusing an operationKey with ["a,b"] vs ["a","b"] fails OPERATION_CONFLICT
        String sharedKey = java.util.UUID.randomUUID().toString();
        scenario.bean(MilestoneService.class).add(project, "a,b", null);
        scenario.bean(MilestoneService.class).add(project, "a", null);
        scenario.bean(MilestoneService.class).add(project, "b", null);
        Map<String, Object> firstSync = call(Scenario.AUTHOR, "project_id", project, "milestones", List.of("a,b"),
                "suite", SUITE, "tests", List.of(TestCaseCalls.test("receipt.framing()", "UNIT")));
        firstSync.put("operationKey", sharedKey);
        session.ok("ledger_test_sync", firstSync, WriteOutputs.TestSynced.class);

        Map<String, Object> collidingSync = call(Scenario.AUTHOR, "project_id", project, "milestones", List.of("a", "b"),
                "suite", SUITE, "tests", List.of(TestCaseCalls.test("receipt.framing()", "UNIT")));
        collidingSync.put("operationKey", sharedKey);
        ToolError conflict = session.failed("ledger_test_sync", collidingSync);
        assertThat(conflict.code()).isEqualTo("OPERATION_CONFLICT");
    }

    private static Map<String, Object> fullCase(String prefix, String kind) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("kind", kind);
        fields.put("title", prefix + " title");
        fields.put("purpose", prefix + " purpose");
        fields.put("preconditions", prefix + " preconditions");
        fields.put("inputs", prefix + " inputs");
        fields.put("steps", prefix + " steps");
        fields.put("expected_result", prefix + " expected result");
        fields.put("postconditions", prefix + " postconditions");
        fields.put("environment", prefix + " environment");
        fields.put("priority", "P2");
        fields.put("tags", List.of(code(prefix, "B"), code(prefix, "A")));
        fields.put("milestones", List.of(MILESTONE));
        return fields;
    }

    /** The code of a tag of the case with this prefix. */
    private static String code(String prefix, String name) {
        return prefix.toUpperCase(Locale.ROOT) + "_" + name;
    }

    private static void assertStored(TestOutputs.Case row, String prefix, String kind, String milestoneId) {
        assertThat(row.kind()).isEqualTo(kind);
        assertThat(row.title()).isEqualTo(prefix + " title");
        assertThat(row.purpose()).isEqualTo(prefix + " purpose");
        assertThat(row.preconditions()).isEqualTo(prefix + " preconditions");
        assertThat(row.inputs()).isEqualTo(prefix + " inputs");
        assertThat(row.steps()).isEqualTo(prefix + " steps");
        assertThat(row.expectedResult()).isEqualTo(prefix + " expected result");
        assertThat(row.postconditions()).isEqualTo(prefix + " postconditions");
        assertThat(row.environment()).isEqualTo(prefix + " environment");
        assertThat(row.priority()).isEqualTo("P2");
        assertThat(row.tags()).containsExactly(code(prefix, "A"), code(prefix, "B"));
        assertThat(row.state()).isEqualTo("ACTIVE");
        assertThat(row.milestoneIds()).containsExactly(milestoneId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9678")
    @Test
    @DisplayName("TCM-MCP-09: every field keeps its own value through ledger_test_case_save and ledger_batch(op=test_case_save); "
            + "a batch with a failing operation leaves no case behind and uses up no number")
    void everyFieldKeepsItsValueThroughSaveAndBatch(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        String m1Id = milestoneId(scenario, MILESTONE);
        enableTests(scenario);

        TestCaseCalls.tags(session, project, "SAVE_A", "SAVE_B", "BATCH_A", "BATCH_B");
        Map<String, Object> saveArgs = call(Scenario.AUTHOR, "project_id", project);
        saveArgs.putAll(fullCase("save", "INT"));
        WriteOutputs.TestCaseSaved saved = session.ok("ledger_test_case_save", saveArgs, WriteOutputs.TestCaseSaved.class);
        assertThat(saved.id()).isEqualTo(scenario.code() + "-TC-INT-0001");
        assertThat(saved.kind()).isEqualTo("INT");
        assertThat(saved.title()).isEqualTo("save title");
        assertThat(saved.state()).isEqualTo("ACTIVE");
        assertThat(saved.milestoneIds()).containsExactly(m1Id);
        assertStored(Objects.requireNonNull(session.ok("ledger_tests", read(project, "view", "case", "id", saved.id()),
                TestOutputs.Tests.class).testCase()), "save", "INT", m1Id);

        Map<String, Object> valid = new LinkedHashMap<>(fullCase("batch", "E2E"));
        valid.put("op", "test_case_save");
        valid.put("project_id", project);
        valid.put("reason", Scenario.REASON);
        Map<String, Object> untitled = new LinkedHashMap<>(valid);
        untitled.remove("title");
        Map<String, Object> failing = call(Scenario.AUTHOR, "ops", List.of(valid, untitled));
        failing.remove("reason");
        session.refused("ledger_batch", failing, "ops[1].title", "is required");
        assertThat(session.ok("ledger_tests", read(project, "view", "catalog", "kind", "E2E"), TestOutputs.Tests.class)
                .cases()).isEmpty();

        Map<String, Object> passing = call(Scenario.AUTHOR, "ops", List.of(valid));
        passing.remove("reason");
        JsonNode batch = session.ok("ledger_batch", passing, JsonNode.class);
        String batchId = batch.path("results").get(0).path("id").asString();
        assertThat(batchId).as("the failed batch used up no number").isEqualTo(scenario.code() + "-TC-E2E-0001");
        assertThat(batch.path("results").get(0).path("kind").asString()).isEqualTo("E2E");
        assertThat(batch.path("results").get(0).path("title").asString()).isEqualTo("batch title");
        assertStored(Objects.requireNonNull(session.ok("ledger_tests", read(project, "view", "case", "id", batchId),
                TestOutputs.Tests.class).testCase()), "batch", "E2E", m1Id);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9679")
    @Test
    @DisplayName("TCM-MCP-12: with the test gate on, ledger_record_deliverable and ledger_transition refuse to complete an issue and "
            + "a task without a test scope as TESTS_INCOMPLETE and write nothing; tests_waived_reason completes them")
    void workWithoutATestScopeCompletesOnlyWithAReason(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        turnOnTestGate(scenario);
        String attachment = Ledger.attachmentOf(scenario, Scenario.AUTHOR);
        String issue = session.ok("ledger_issue_save", Calls.IssueSave.create(project, "unscoped issue", Scenario.AUTHOR),
                WriteOutputs.Saved.class).id();
        String task = session.ok("ledger_task_save", Calls.TaskSave.create(project, "unscoped task", Scenario.AUTHOR),
                WriteOutputs.Saved.class).id();
        Args resolve = Ledger.withAttachment(session, Calls.RecordDeliverable.ofIssue(issue, "rev-gate-1", Scenario.AUTHOR),
                attachment);
        Args complete = Ledger.withAttachment(session, Calls.Transition.of("task", task, 1, "COMPLETED", Scenario.AUTHOR),
                attachment);
        List<ReadOutputs.History> before = Ledger.history(session, project);

        ToolError issueRefused = session.failed("ledger_record_deliverable", resolve);
        ToolError taskRefused = session.failed("ledger_transition", complete);

        assertThat(issueRefused.code()).isEqualTo("TESTS_INCOMPLETE");
        assertThat(issueRefused.details()).containsEntry("target", List.of("issue", issue))
                .containsEntry("members", List.of("0")).doesNotContainKey("milestone_id");
        assertThat(taskRefused.code()).isEqualTo("TESTS_INCOMPLETE");
        assertThat(taskRefused.details()).containsEntry("target", List.of("task", task))
                .containsEntry("members", List.of("0")).doesNotContainKey("milestone_id");
        assertThat(Ledger.history(session, project)).isEqualTo(before);

        String reason = "No automated test covers this change";
        assertThat(session.ok("ledger_record_deliverable", resolve.with("tests_waived_reason", reason),
                WriteOutputs.DeliverableRecorded.class).targetState()).isEqualTo("RESOLVED");
        assertThat(session.ok("ledger_transition", complete.with("tests_waived_reason", reason),
                WriteOutputs.Transitioned.class).to()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10357")
    @Test
    @DisplayName("ledger_review takes cases_to_return, ledger_task and ledger_issue list them with whether each is met, and "
            + "ledger_review_correct takes one of them back")
    void aReviewerAsksCasesBack(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        TestCaseCalls.attribute(scenario, "test_gate", false);
        String evidence = Ledger.attachmentOf(scenario, Scenario.REVIEWER);
        for (String kind : List.of("issue", "task")) {
            boolean issue = "issue".equals(kind);
            String id = issue
                    ? session.ok("ledger_issue_save", Calls.IssueSave.create(project, "work with cases", Scenario.AUTHOR),
                            WriteOutputs.Saved.class).id()
                    : session.ok("ledger_task_save", Calls.TaskSave.create(project, "work with cases", Scenario.AUTHOR),
                            WriteOutputs.Saved.class).id();
            String milestone = "back-" + kind;
            scenario.bean(MilestoneService.class).add(project, milestone, null);
            String one = TestCaseCalls.create(session, project, "UNIT", kind + " one", "milestones", List.of(milestone));
            String two = TestCaseCalls.create(session, project, "UNIT", kind + " two", "milestones", List.of(milestone));
            session.ok("ledger_batch", batch(List.of(
                    Map.of("op", "milestone", "project_id", project, "name", milestone, "link_items", Map.of(kind, List.of(id)),
                            "reason", Scenario.REASON),
                    scopeOp(project, kind, id, "INCLUDE", one), scopeOp(project, kind, id, "INCLUDE", two),
                    scopeOp(project, kind, id, "EXCLUDE", one), scopeOp(project, kind, id, "EXCLUDE", two))),
                    JsonNode.class);
            long reported = issue
                    ? session.ok("ledger_record_deliverable", Ledger.withAttachment(session, Calls.RecordDeliverable.ofIssue(id,
                            "rev-back", Scenario.AUTHOR), Ledger.attachmentOf(scenario, Scenario.AUTHOR)),
                            WriteOutputs.DeliverableRecorded.class).version()
                    : session.ok("ledger_transition", Ledger.withAttachment(session, Calls.Transition.of(kind, id, 1, "COMPLETED",
                            Scenario.AUTHOR), Ledger.attachmentOf(scenario, Scenario.AUTHOR)),
                            WriteOutputs.Transitioned.class).version();
            Args review = Ledger.withAttachment(session, Calls.Review.of(kind, id, reported, issue ? "OPEN" : "ACTIVE",
                    Scenario.REVIEWER), evidence);
            long returned = session.ok("ledger_review", review.with("cases_to_return", List.of(one, two)),
                    WriteOutputs.Transitioned.class).historyId();

            assertThat(askedBack(session, kind, id)).extracting(ReadOutputs.AskedCase::caseId, ReadOutputs.AskedCase::historyId,
                    ReadOutputs.AskedCase::met).containsExactly(tuple(one, returned, false), tuple(two, returned, false));

            session.ok("ledger_review_correct", Args.from(session.mapper(), Calls.Correct.of(returned, Scenario.REVIEWER))
                    .with("cases", List.of(one)), WriteOutputs.Corrected.class);
            assertThat(askedBack(session, kind, id)).extracting(ReadOutputs.AskedCase::caseId).containsExactly(two);
        }
    }

    private static Map<String, Object> scopeOp(String project, String kind, String id, String mode, String caseId) {
        return Map.of("op", "test_link", "project_id", project, "entity", kind, "id", id, "action", "add", "mode", mode, "kind",
                "CASE", "pattern", caseId, "reason", Scenario.REASON);
    }

    private static List<ReadOutputs.AskedCase> askedBack(McpSession session, String kind, String id) {
        Map<String, Object> read = Map.of("id", id, "_hostAttestation", Scenario.AUTHOR);
        return Objects.requireNonNull("issue".equals(kind)
                ? session.ok("ledger_issue", read, ReadOutputs.Issue.class).casesToReturn()
                : session.ok("ledger_task", read, ReadOutputs.Task.class).casesToReturn());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9680")
    @Test
    @DisplayName("TCM-MCP-10: ledger_test_sync links the union of milestone_id, milestone, milestone_ids and milestones, "
            + "50 in all, and takes 2000 copies of one name as that one milestone")
    void syncLinksTheUnionOfItsMilestones(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        MilestoneService milestones = scenario.bean(MilestoneService.class);
        List<String> names = java.util.stream.IntStream.rangeClosed(1, 50).mapToObj(i -> "U" + i).toList();
        names.forEach(name -> milestones.add(project, name, null));
        enableTests(scenario);
        Map<String, String> idOf = milestones.list(project, true).stream()
                .collect(Collectors.toMap(MilestoneService.Milestone::name, MilestoneService.Milestone::id));
        String a = idOf.get("U1");
        String b = idOf.get("U2");
        String caseId = TestCaseCalls.create(session, project, "UNIT", "Case of many milestones");
        List<Map<String, Object>> tests = List.of(TestCaseCalls.test("union.pair()", "UNIT", caseId));

        WriteOutputs.TestSynced pair = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone_id", a, "milestone", "U2", "suite", SUITE, "tests", tests), WriteOutputs.TestSynced.class);
        assertThat(pair.milestoneIds()).containsExactlyInAnyOrder(a, b);
        assertThat(TestCaseCalls.read(session, project, caseId).milestoneIds()).containsExactlyInAnyOrder(a, b);

        // 50 in all across the four arguments are taken: one id, one name, 24 ids and 24 names
        List<String> ids = names.subList(2, 26).stream().map(idOf::get).toList();
        WriteOutputs.TestSynced fifty = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone_id", a, "milestone", "U2", "milestone_ids", ids, "milestones", names.subList(26, 50),
                "suite", SUITE, "tests", tests), WriteOutputs.TestSynced.class);
        assertThat(fifty.milestoneIds()).hasSize(50);

        WriteOutputs.TestSynced copies = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestones", java.util.Collections.nCopies(2000, "U1"), "suite", SUITE, "tests", tests), WriteOutputs.TestSynced.class);
        assertThat(copies.milestoneIds()).containsExactly(a);
    }
}
