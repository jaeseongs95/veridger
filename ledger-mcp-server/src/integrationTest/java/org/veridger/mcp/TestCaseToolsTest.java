// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.assertj.core.groups.Tuple;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * The v17 test case catalog tools over MCP: {@code ledger_test_case_save}, {@code ledger_test_sync},
 * {@code ledger_test_results}, {@code ledger_link(kind=test_case_milestone)}, {@code ledger_batch(op=test_case_save)},
 * {@code ledger_tests}, and Anti-Gaming protections.
 */
@McpServerTest
class TestCaseToolsTest {

    private static final String MILESTONE = "M1";
    private static final String MILESTONE_TWO = "M2";

    private static Map<String, Object> call(String author, Object... pairs) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            arguments.put((String) pairs[i], pairs[i + 1]);
        }
        arguments.putIfAbsent("reason", Scenario.REASON);
        arguments.put("operationKey", Calls.freshKey());
        arguments.put("_hostAttestation", author);
        return arguments;
    }

    private static Map<String, Object> read(String project, Object... pairs) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("project", project);
        for (int i = 0; i < pairs.length; i += 2) {
            arguments.put((String) pairs[i], pairs[i + 1]);
        }
        return arguments;
    }

    private static List<Map<String, Object>> cases(String... refs) {
        return Stream.of(refs).map(ref -> Map.<String, Object>of(
                "kind", "UNIT",
                "test_ref", ref,
                "title", "Test " + ref,
                "purpose", "Verify " + ref,
                "framework", "junit")).toList();
    }

    private static Map<String, Object> result(String testRef, String outcome) {
        return Map.of("test_ref", testRef, "outcome", outcome);
    }

    private static void enableTests(Scenario scenario) {
        scenario.bean(ProjectAttributeService.class).set(scenario.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
    }

    private static void setTestGate(Scenario scenario, boolean enabled) {
        scenario.bean(ProjectAttributeService.class).set(scenario.projectId(),
                List.of(new ProjectAttrInput("test_gate", List.of(enabled ? "Y" : "N"), null)), null,
                TestOwners.OWNER);
    }

    private static String milestoneId(Scenario scenario, String name) {
        return scenario.bean(MilestoneService.class).list(scenario.projectId(), true).stream()
                .filter(m -> name.equals(m.name())).findFirst().orElseThrow().id();
    }

    @Test
    @DisplayName("TCM-MCP-01: ledger_test_case_save, ledger_test_sync, and ledger_test_results are write tools, and ledger_tests is a read tool with the v17 views and filters")
    void theToolsHaveTheirContract(McpSession session) {
        assertThat(ToolContract.WRITE).contains("ledger_test_case_save", "ledger_test_sync", "ledger_test_results");
        assertThat(ToolContract.READ).contains("ledger_tests");

        SchemaView save = SchemaView.of(session.mapper(), session.tool("ledger_test_case_save").inputSchema());
        assertThat(save.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(save.properties()).containsKeys("id", "expected_version", "kind", "title", "purpose",
                "preconditions", "steps", "expected_result", "priority", "test_ref", "framework", "source_path",
                "tags", "state", "milestone_ids", "milestones", "_hostAttestation");
        assertThat(save.at("priority").orElseThrow().allowed()).containsExactly("", "P1", "P2", "P3");
        assertThat(save.at("state").orElseThrow().allowed()).containsExactly("ACTIVE", "RETIRED");

        SchemaView sync = SchemaView.of(session.mapper(), session.tool("ledger_test_sync").inputSchema());
        assertThat(sync.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(sync.properties()).containsKeys("milestone_id", "milestone", "milestone_ids", "milestones",
                "unlink_missing", "cases", "renames", "upload", "ingest_id", "source_ref", "_hostAttestation");
        assertThat(sync.at("cases[].priority").orElseThrow().allowed()).containsExactly("", "P1", "P2", "P3");
        // a manifest file is always a manifest, so its upload names no format
        assertThat(sync.at("upload").orElseThrow().properties()).containsOnlyKeys("size", "sha256");

        SchemaView results = SchemaView.of(session.mapper(), session.tool("ledger_test_results").inputSchema());
        assertThat(results.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(results.properties()).containsKeys("results", "upload", "ingest_id", "_hostAttestation");
        assertThat(results.at("results[].outcome").orElseThrow().allowed())
                .containsExactlyInAnyOrder("PASS", "FAIL", "ERROR", "SKIP");
        assertThat(results.at("upload.format").orElseThrow().allowed()).containsExactlyInAnyOrder("JUNIT_XML", "TEST_NDJSON");

        SchemaView tests = SchemaView.of(session.mapper(), session.tool("ledger_tests").inputSchema());
        assertThat(tests.required()).containsExactly("project");
        assertThat(tests.properties()).containsKeys("view", "milestone_id", "milestone", "id", "kind", "state",
                "priority", "contains", "unmet_only", "_hostAttestation");
        assertThat(tests.at("view").orElseThrow().allowed())
                .containsExactly("catalog", "case", "runs", "run", "gaps", "scope", "waivers");
        assertThat(tests.at("state").orElseThrow().allowed()).containsExactly("ACTIVE", "RETIRED");
        assertThat(tests.at("priority").orElseThrow().allowed()).containsExactly("P1", "P2", "P3");
    }

    @Test
    @DisplayName("TCM-MCP-02: a project without test cases refuses writes with TESTS_DISABLED; with them on, an agent syncs three cases, records a run with one failure, and reads catalog+tally, case detail, gaps, runs, unmet results, and paged/filtered catalog; removed views revision/diff are rejected")
    void aCatalogARunAndTheirReads(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        assertThat(session.failed("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project, "milestone",
                MILESTONE, "cases", cases("a.CaseTest#one"))).code()).isEqualTo("TESTS_DISABLED");
        assertThat(session.failed("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "kind",
                "UNIT", "title", "Blocked case", "purpose", "Should be refused while disabled")).code())
                .isEqualTo("TESTS_DISABLED");
        enableTests(scenario);

        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone", MILESTONE, "cases", cases("a.CaseTest#one", "a.CaseTest#two", "b.OtherTest#three")),
                WriteOutputs.TestSynced.class);
        assertThat(synced.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(synced.totalCases()).isEqualTo(3);
        assertThat(synced.newCases()).isEqualTo(3);
        assertThat(synced.linked()).isEqualTo(3);
        assertThat(synced.milestoneIds()).hasSize(1);

        WriteOutputs.TestResultsRecorded run = session.ok("ledger_test_results", call(Scenario.AUTHOR, "project_id",
                project, "milestone", MILESTONE, "run_key", "ci-1", "results", List.of(result("a.CaseTest#one", "PASS"),
                        result("a.CaseTest#two", "FAIL"), result("b.OtherTest#three", "PASS"))),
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
        assertThat(firstCase.title()).isEqualTo("Test a.CaseTest#one");
        assertThat(firstCase.purpose()).isEqualTo("Verify a.CaseTest#one");
        assertThat(firstCase.milestoneIds()).containsExactlyElementsOf(synced.milestoneIds());

        // Removed v16 views revision and diff are rejected with VALIDATION_FAILED
        for (String removedView : List.of("revision", "diff")) {
            ToolError badView = session.failed("ledger_tests", read(project, "view", removedView, "milestone", MILESTONE));
            assertThat(badView.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(badView.issues()).extracting(ToolError.Issue::path).containsExactly("view");
        }

        TestOutputs.Tests gaps = session.ok("ledger_tests", read(project, "view", "gaps", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(gaps.gaps()).extracting(TestOutputs.Gap::testRef, TestOutputs.Gap::standing)
                .containsExactly(Tuple.tuple("a.CaseTest#two", "FAIL"));

        TestOutputs.Tests runs = session.ok("ledger_tests", read(project, "view", "runs", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(runs.runs()).extracting(TestOutputs.Run::id).containsExactly(run.runId());

        TestOutputs.Tests unmet = session.ok("ledger_tests", read(project, "view", "run", "id", run.runId(),
                "unmet_only", true), TestOutputs.Tests.class);
        assertThat(unmet.results()).extracting(TestOutputs.Result::testRef, TestOutputs.Result::outcome)
                .containsExactly(Tuple.tuple("a.CaseTest#two", "FAIL"));

        TestOutputs.Tests first = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2),
                TestOutputs.Tests.class);
        assertThat(first.cases()).hasSize(2);
        assertThat(first.truncated()).isTrue();
        TestOutputs.Tests second = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2,
                "cursor", Objects.requireNonNull(first.nextCursor())), TestOutputs.Tests.class);
        assertThat(second.cases()).extracting(TestOutputs.Case::testRef).containsExactly("b.OtherTest#three");
        assertThat(second.truncated()).isFalse();

        TestOutputs.Tests filtered = session.ok("ledger_tests", read(project, "view", "catalog", "contains",
                "casetest"), TestOutputs.Tests.class);
        assertThat(filtered.cases()).extracting(TestOutputs.Case::testRef)
                .containsExactly("a.CaseTest#one", "a.CaseTest#two");
    }

    @Test
    @DisplayName("TCM-MCP-03: in one batch an agent gives a task of the milestone a test scope and asks for a waiver by test_ref; a reviewer approves the waiver with ledger_review, test_plan is rejected by ledger_review, and ledger_tests shows the waived case")
    void aScopeAndAWaiver(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        enableTests(scenario);
        scenario.grant(Scenario.REVIEWER, "test_review");
        session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project, "milestone", MILESTONE, "cases",
                cases("a.CaseTest#one", "a.CaseTest#two")), WriteOutputs.TestSynced.class);
        String task = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(project, "scoped task", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();

        Map<String, Object> ops = call(Scenario.AUTHOR, "ops", List.of(
                Map.of("op", "test_scope", "project_id", project, "entity", "task", "id", task, "action", "add",
                        "kind", "PREFIX", "pattern", "a.CaseTest#", "reason", Scenario.REASON),
                Map.of("op", "test_waiver", "project_id", project, "action", "request", "milestone", MILESTONE,
                        "test_ref", "a.CaseTest#two", "kind", "FAIL", "reason", "fails on the build machine")));
        ops.remove("reason");
        JsonNode batch = session.ok("ledger_batch", ops, JsonNode.class);
        JsonNode scoped = batch.path("results").get(0);
        assertThat(scoped.path("selector_no").asInt()).isEqualTo(1);
        assertThat(scoped.path("members").asInt()).isEqualTo(2);
        JsonNode asked = batch.path("results").get(1);
        assertThat(asked.path("state").asString()).isEqualTo("REQUESTED");

        // Removed test_plan entity is rejected by ledger_review
        ToolError badEntity = session.failed("ledger_review", call(Scenario.REVIEWER, "entity", "test_plan",
                "id", asked.path("waiver_id").asString(), "expected_version", 0L, "to", "APPROVED"));
        assertThat(badEntity.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badEntity.issues()).extracting(ToolError.Issue::path).containsExactly("entity");

        WriteOutputs.Transitioned approved = session.ok("ledger_review", call(Scenario.REVIEWER, "entity", "test_waiver",
                "id", asked.path("waiver_id").asString(), "expected_version", asked.path("version").asLong(), "to",
                "APPROVED"), WriteOutputs.Transitioned.class);
        assertThat(approved.to()).isEqualTo("APPROVED");

        TestOutputs.Tests scope = session.ok("ledger_tests", read(project, "view", "scope", "id", task),
                TestOutputs.Tests.class);
        assertThat(Objects.requireNonNull(scope.scope()).selectors()).extracting(TestOutputs.Selector::pattern)
                .containsExactly("a.CaseTest#");
        assertThat(scope.gaps()).extracting(TestOutputs.Gap::testRef, TestOutputs.Gap::standing).containsExactlyInAnyOrder(
                Tuple.tuple("a.CaseTest#one", "NOT_RUN"),
                Tuple.tuple("a.CaseTest#two", "WAIVED"));
        TestOutputs.Tests waivers = session.ok("ledger_tests", read(project, "view", "waivers", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(waivers.waivers()).extracting(TestOutputs.Waiver::testRef, TestOutputs.Waiver::state)
                .containsExactly(Tuple.tuple("a.CaseTest#two", "APPROVED"));
    }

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
                "tags", List.of("auth", "smoke"),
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
        assertThat(detailCase.testRef()).isNull();
        assertThat(detailCase.tags()).containsExactly("auth", "smoke");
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

        // 6. ledger_batch(op="test_case_save"): create a SEC case + edit the MANUAL case atomically
        Map<String, Object> batchCall = call(Scenario.AUTHOR, "ops", List.of(
                Map.of("op", "test_case_save", "project_id", project, "kind", "SEC",
                        "title", "Reject forged attestation",
                        "purpose", "Verify server rejects tampered attestation signatures",
                        "priority", "P2", "test_ref", "sec.AuthTest#forged", "framework", "junit",
                        "reason", Scenario.REASON),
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

    @Test
    @DisplayName("an empty priority clears the priority of a case in ledger_test_case_save and in ledger_batch, and leaves it as it "
            + "is in ledger_test_sync; another text is refused with the allowed values")
    void anEmptyPriorityClearsItOnEdit(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        String single = priorityCase(session, project, "prio.single");
        String batched = priorityCase(session, project, "prio.batch");
        String synced = priorityCase(session, project, "prio.sync");

        session.ok("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "id", single,
                "expected_version", 0L, "priority", ""), WriteOutputs.TestCaseSaved.class);
        Map<String, Object> batchCall = call(Scenario.AUTHOR, "ops", List.of(Map.of("op", "test_case_save",
                "project_id", project, "id", batched, "expected_version", 0L, "priority", "", "reason", Scenario.REASON)));
        batchCall.remove("reason");
        session.ok("ledger_batch", batchCall, JsonNode.class);
        session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project, "cases", List.of(Map.of(
                "kind", "UNIT", "test_ref", "prio.sync", "title", "Synced again", "purpose", "Keeps its priority",
                "priority", ""))), WriteOutputs.TestSynced.class);

        assertThat(priorityOf(session, project, single)).isNull();
        assertThat(priorityOf(session, project, batched)).isNull();
        assertThat(priorityOf(session, project, synced)).isEqualTo("P1");

        ToolError unknown = session.failed("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project,
                "id", single, "expected_version", 1L, "priority", "P9"));
        assertThat(unknown.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(unknown.issues()).extracting(ToolError.Issue::path).containsExactly("priority");
    }

    private static String priorityCase(McpSession session, String project, String ref) {
        return session.ok("ledger_test_case_save", call(Scenario.AUTHOR, "project_id", project, "kind", "UNIT",
                "title", "Case " + ref, "purpose", "Has a priority", "priority", "P1", "test_ref", ref),
                WriteOutputs.TestCaseSaved.class).id();
    }

    private static @Nullable String priorityOf(McpSession session, String project, String id) {
        return Objects.requireNonNull(session.ok("ledger_tests", read(project, "view", "case", "id", id),
                TestOutputs.Tests.class).testCase()).priority();
    }

    @Test
    @DisplayName("TCM-MCP-07: ledger_link(test_case_milestone) links/unlinks across milestones, unlinked cases fail TEST_MILESTONE_EMPTY / TEST_CASE_NOT_IN_MILESTONE, and Anti-Gaming refuses unlinking/retiring unmet protected cases")
    void milestoneLinkAndAntiGamingProtection(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        scenario.bean(MilestoneService.class).add(project, MILESTONE_TWO, null);
        String m1Id = milestoneId(scenario, MILESTONE);
        String m2Id = milestoneId(scenario, MILESTONE_TWO);
        enableTests(scenario);
        setTestGate(scenario, true);

        // Create two automated cases without linking them to any milestone yet
        WriteOutputs.TestCaseSaved caseA = session.ok("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "kind", "UNIT", "title", "Case A", "purpose", "Verify A",
                "test_ref", "ag.GuardTest#a", "framework", "junit"), WriteOutputs.TestCaseSaved.class);
        WriteOutputs.TestCaseSaved caseB = session.ok("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "kind", "UNIT", "title", "Case B", "purpose", "Verify B",
                "test_ref", "ag.GuardTest#b", "framework", "junit"), WriteOutputs.TestCaseSaved.class);

        // Recording results on a milestone with zero linked cases fails TEST_MILESTONE_EMPTY
        ToolError emptyMs = session.failed("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "empty-1",
                "results", List.of(result("ag.GuardTest#a", "PASS"))));
        assertThat(emptyMs.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(emptyMs.issues()).extracting(ToolError.Issue::path).containsExactly("milestone_id");

        // Link caseA to M1 and M2 via ledger_link(kind=test_case_milestone)
        WriteOutputs.Linked linkedM1 = session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA.id(), "b", m1Id), WriteOutputs.Linked.class);
        assertThat(linkedM1.removed()).isFalse();
        session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA.id(), "b", m2Id), WriteOutputs.Linked.class);

        TestOutputs.Case loadedA = Objects.requireNonNull(session.ok("ledger_tests",
                read(project, "view", "case", "id", caseA.id()), TestOutputs.Tests.class).testCase());
        assertThat(loadedA.milestoneIds()).containsExactlyInAnyOrder(m1Id, m2Id);

        // Submitting results for unlinked caseB on M1 fails TEST_CASE_NOT_IN_MILESTONE
        ToolError notInMs = session.failed("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "unlinked-1",
                "results", List.of(result("ag.GuardTest#b", "PASS"))));
        assertThat(notInMs.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(notInMs.issues()).extracting(ToolError.Issue::path).containsExactly("results[0]");

        // Anti-Gaming under test_gate=Y while caseA is NOT_RUN on M1:
        // 1) ledger_link(remove=true) refused
        ToolError unlinkRefused = session.failed("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA.id(), "b", m1Id, "remove", true));
        assertThat(unlinkRefused.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(unlinkRefused.issues().getFirst().reason()).contains("not met yet");

        // 2) retiring caseA via ledger_test_case_save refused
        ToolError retireRefused = session.failed("ledger_test_case_save", call(Scenario.AUTHOR,
                "project_id", project, "id", caseA.id(), "expected_version", 0L, "state", "RETIRED"));
        assertThat(retireRefused.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(retireRefused.issues()).extracting(ToolError.Issue::path).containsExactly("state");

        // 3) ledger_test_sync with unlink_missing=true omitting caseA refused, naming the option that would unlink it
        ToolError syncUnlinkRefused = session.failed("ledger_test_sync", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "unlink_missing", true,
                "cases", cases("ag.GuardTest#b")));
        assertThat(syncUnlinkRefused.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(syncUnlinkRefused.issues()).extracting(ToolError.Issue::path).containsExactly("unlink_missing");

        // Anti-Gaming under open task scope (even when test_gate=N):
        // Link caseB to M1 and scope the task to both cases via PREFIX so removing satisfied caseA leaves caseB (afterCount=1)
        setTestGate(scenario, false);
        session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseB.id(), "b", m1Id), WriteOutputs.Linked.class);
        String task = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(project, "protected task", Scenario.AUTHOR)).with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();
        Map<String, Object> scopeBatch = call(Scenario.AUTHOR, "ops", List.of(
                Map.of("op", "test_scope", "project_id", project, "entity", "task", "id", task, "action", "add",
                        "kind", "PREFIX", "pattern", "ag.GuardTest#", "reason", Scenario.REASON)));
        scopeBatch.remove("reason");
        session.ok("ledger_batch", scopeBatch, JsonNode.class);

        ToolError scopeReduced = session.failed("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA.id(), "b", m1Id, "remove", true));
        assertThat(scopeReduced.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(scopeReduced.issues().getFirst().reason()).contains("test scope of open work");

        // Once caseA passes on M1, unlinking from M1 succeeds (scope still keeps caseB) while M2 link stays intact
        session.ok("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "pass-a-1",
                "results", List.of(result("ag.GuardTest#a", "PASS"))), WriteOutputs.TestResultsRecorded.class);
        WriteOutputs.Linked unlinked = session.ok("ledger_link", call(Scenario.AUTHOR,
                "kind", "test_case_milestone", "a", caseA.id(), "b", m1Id, "remove", true),
                WriteOutputs.Linked.class);
        assertThat(unlinked.removed()).isTrue();
        TestOutputs.Case afterUnlink = Objects.requireNonNull(session.ok("ledger_tests",
                read(project, "view", "case", "id", caseA.id()), TestOutputs.Tests.class).testCase());
        assertThat(afterUnlink.milestoneIds()).containsExactly(m2Id);
    }

    @Test
    @DisplayName("TCM-MCP-08: full v2 field round-trip across save/batch/sync, 51-milestone cap, unambiguous receipt lists, rename guards, and TR-/TC- default view")
    void v17ContractRoundTripMilestonesReceiptsAndRenames(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        String m1Id = milestoneId(scenario, MILESTONE);
        enableTests(scenario);

        // 1) 51 milestones in ledger_test_sync fails VALIDATION_FAILED before DB lookup
        List<String> tooMany = java.util.stream.IntStream.range(0, 51).mapToObj(i -> "M" + i).toList();
        ToolError capExceeded = session.failed("ledger_test_sync", call(Scenario.AUTHOR,
                "project_id", project, "milestones", tooMany,
                "cases", cases("cap.a")));
        assertThat(capExceeded.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(capExceeded.issues()).extracting(ToolError.Issue::path).containsExactly("milestone_ids");

        // 2) Renames: from == to and from still present in cases are both refused
        ToolError selfRename = session.failed("ledger_test_sync", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id,
                "cases", cases("ren.same"),
                "renames", List.of(Map.of("from", "ren.same", "to", "ren.same"))));
        assertThat(selfRename.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(selfRename.issues()).extracting(ToolError.Issue::path).containsExactly("renames[0].from");

        ToolError activeFromRename = session.failed("ledger_test_sync", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id,
                "cases", cases("ren.old", "ren.new"),
                "renames", List.of(Map.of("from", "ren.old", "to", "ren.new"))));
        assertThat(activeFromRename.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(activeFromRename.issues()).extracting(ToolError.Issue::path).containsExactly("renames[0].from");

        // 3) Full v2 field-by-field round-trip via ledger_test_sync + multi-tag response
        Map<String, Object> fullCase = new LinkedHashMap<>();
        fullCase.put("kind", "SEC");
        fullCase.put("test_ref", "rt.full.sync");
        fullCase.put("title", "Full Sync Title");
        fullCase.put("purpose", "Full Sync Purpose");
        fullCase.put("preconditions", "Precond A");
        fullCase.put("steps", "1. Step One\n2. Step Two");
        fullCase.put("expected_result", "Expected Outcome A");
        fullCase.put("priority", "P1");
        fullCase.put("framework", "junit5");
        fullCase.put("path", "src/test/FullSyncTest.java");
        fullCase.put("tags", List.of("beta", "alpha"));
        fullCase.put("disabled", false);
        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "cases", List.of(fullCase)),
                WriteOutputs.TestSynced.class);
        assertThat(synced.newCases()).isEqualTo(1);
        assertThat(synced.linked()).isEqualTo(1);

        TestOutputs.Tests catalog = session.ok("ledger_tests", read(project, "view", "catalog"), TestOutputs.Tests.class);
        TestOutputs.Case syncedRow = Objects.requireNonNull(catalog.cases()).stream()
                .filter(c -> "rt.full.sync".equals(c.testRef())).findFirst()
                .orElseThrow();
        assertThat(syncedRow.kind()).isEqualTo("SEC");
        assertThat(syncedRow.title()).isEqualTo("Full Sync Title");
        assertThat(syncedRow.purpose()).isEqualTo("Full Sync Purpose");
        assertThat(syncedRow.preconditions()).isEqualTo("Precond A");
        assertThat(syncedRow.steps()).isEqualTo("1. Step One\n2. Step Two");
        assertThat(syncedRow.expectedResult()).isEqualTo("Expected Outcome A");
        assertThat(syncedRow.priority()).isEqualTo("P1");
        assertThat(syncedRow.framework()).isEqualTo("junit5");
        assertThat(syncedRow.sourcePath()).isEqualTo("src/test/FullSyncTest.java");
        assertThat(syncedRow.tags()).containsExactly("alpha", "beta");

        // 4) Default view resolves TC- -> case and TR- -> run automatically
        WriteOutputs.TestResultsRecorded run = session.ok("ledger_test_results", call(Scenario.AUTHOR,
                "project_id", project, "milestone_id", m1Id, "run_key", "rt-run-1",
                "results", List.of(result("rt.full.sync", "PASS"))), WriteOutputs.TestResultsRecorded.class);
        TestOutputs.Tests defaultCaseView = session.ok("ledger_tests", read(project, "id", syncedRow.id()),
                TestOutputs.Tests.class);
        assertThat(defaultCaseView.view()).isEqualTo("case");
        assertThat(Objects.requireNonNull(defaultCaseView.testCase()).id()).isEqualTo(syncedRow.id());
        TestOutputs.Tests defaultRunView = session.ok("ledger_tests", read(project, "id", run.runId()),
                TestOutputs.Tests.class);
        assertThat(defaultRunView.view()).isEqualTo("run");
        assertThat(Objects.requireNonNull(defaultRunView.run()).id()).isEqualTo(run.runId());

        // 5) Unambiguous receipt framing: reusing an operationKey with ["a,b"] vs ["a","b"] fails OPERATION_CONFLICT
        String sharedKey = java.util.UUID.randomUUID().toString();
        scenario.bean(MilestoneService.class).add(project, "a,b", null);
        scenario.bean(MilestoneService.class).add(project, "a", null);
        scenario.bean(MilestoneService.class).add(project, "b", null);
        Map<String, Object> firstSync = call(Scenario.AUTHOR, "project_id", project, "milestones", List.of("a,b"),
                "cases", cases("receipt.framing"));
        firstSync.put("operationKey", sharedKey);
        session.ok("ledger_test_sync", firstSync, WriteOutputs.TestSynced.class);

        Map<String, Object> collidingSync = call(Scenario.AUTHOR, "project_id", project, "milestones", List.of("a", "b"),
                "cases", cases("receipt.framing"));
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
        fields.put("steps", prefix + " steps");
        fields.put("expected_result", prefix + " expected result");
        fields.put("priority", "P2");
        fields.put("test_ref", prefix + ".ref");
        fields.put("framework", prefix + "-fw");
        fields.put("source_path", "src/" + prefix + "Test.java");
        fields.put("tags", List.of(prefix + "-b", prefix + "-a"));
        fields.put("milestones", List.of(MILESTONE));
        return fields;
    }

    private static void assertStored(TestOutputs.Case row, String prefix, String kind, String milestoneId) {
        assertThat(row.kind()).isEqualTo(kind);
        assertThat(row.title()).isEqualTo(prefix + " title");
        assertThat(row.purpose()).isEqualTo(prefix + " purpose");
        assertThat(row.preconditions()).isEqualTo(prefix + " preconditions");
        assertThat(row.steps()).isEqualTo(prefix + " steps");
        assertThat(row.expectedResult()).isEqualTo(prefix + " expected result");
        assertThat(row.priority()).isEqualTo("P2");
        assertThat(row.testRef()).isEqualTo(prefix + ".ref");
        assertThat(row.framework()).isEqualTo(prefix + "-fw");
        assertThat(row.sourcePath()).isEqualTo("src/" + prefix + "Test.java");
        assertThat(row.tags()).containsExactly(prefix + "-a", prefix + "-b");
        assertThat(row.state()).isEqualTo("ACTIVE");
        assertThat(row.milestoneIds()).containsExactly(milestoneId);
    }

    @Test
    @DisplayName("TCM-MCP-09: every v2 field keeps its own value through ledger_test_case_save and ledger_batch(op=test_case_save); "
            + "a batch with a failing operation leaves no case behind and uses up no number")
    void everyFieldKeepsItsValueThroughSaveAndBatch(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        String m1Id = milestoneId(scenario, MILESTONE);
        enableTests(scenario);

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
        untitled.put("test_ref", "batch.untitled.ref");
        Map<String, Object> failing = call(Scenario.AUTHOR, "ops", List.of(valid, untitled));
        failing.remove("reason");
        assertThat(session.failed("ledger_batch", failing).code()).isEqualTo("VALIDATION_FAILED");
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

    @Test
    @DisplayName("TCM-MCP-12: with the test gate on, ledger_record_deliverable and ledger_transition refuse to complete an issue and "
            + "a task without a test scope as TESTS_INCOMPLETE and write nothing; tests_waived_reason completes them")
    void workWithoutATestScopeCompletesOnlyWithAReason(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        enableTests(scenario);
        setTestGate(scenario, true);
        String attachment = Ledger.uploadEvidence(session, Scenario.AUTHOR);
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

    @Test
    @DisplayName("TCM-MCP-10: ledger_test_sync links the union of milestone_id, milestone, milestone_ids and milestones; 50 "
            + "milestones in all are taken, 51 or 2000 copies of one name are refused on milestone_ids before any lookup")
    void syncLinksTheUnionOfItsMilestonesUpToFifty(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        MilestoneService milestones = scenario.bean(MilestoneService.class);
        List<String> names = java.util.stream.IntStream.rangeClosed(1, 50).mapToObj(i -> "U" + i).toList();
        names.forEach(name -> milestones.add(project, name, null));
        enableTests(scenario);
        String a = milestoneId(scenario, "U1");
        String b = milestoneId(scenario, "U2");

        WriteOutputs.TestSynced pair = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone_id", a, "milestone", "U2", "cases", cases("union.pair")), WriteOutputs.TestSynced.class);
        assertThat(pair.milestoneIds()).containsExactlyInAnyOrder(a, b);
        assertThat(session.ok("ledger_tests", read(project, "view", "catalog", "contains", "union.pair"),
                TestOutputs.Tests.class).cases()).singleElement()
                .satisfies(row -> assertThat(row.milestoneIds()).containsExactlyInAnyOrder(a, b));

        // 50 in all across the four arguments are taken: one id, one name, 24 ids and 24 names
        List<String> ids = names.subList(2, 26).stream().map(name -> milestoneId(scenario, name)).toList();
        WriteOutputs.TestSynced fifty = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone_id", a, "milestone", "U2", "milestone_ids", ids, "milestones", names.subList(26, 50),
                "cases", cases("union.fifty")), WriteOutputs.TestSynced.class);
        assertThat(fifty.milestoneIds()).hasSize(50);

        ToolError fiftyOne = session.failed("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone_id", a, "milestone", "U2", "milestone_ids", ids, "milestones", names.subList(25, 50),
                "cases", cases("union.fiftyone")));
        assertThat(fiftyOne.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(fiftyOne.issues()).extracting(ToolError.Issue::path).containsExactly("milestone_ids");

        ToolError copies = session.failed("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestones", java.util.Collections.nCopies(2000, "U1"), "cases", cases("union.copies")));
        assertThat(copies.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(copies.issues()).extracting(ToolError.Issue::path).containsExactly("milestone_ids");
    }
}
