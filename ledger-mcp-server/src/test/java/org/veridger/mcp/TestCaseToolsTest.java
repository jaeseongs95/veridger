// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * The tools of the test cases over MCP: the contract of {@code ledger_test_sync} and {@code ledger_test_results} (write
 * tools with the attestation and the operation key) and of {@code ledger_tests} (a read tool), and a round trip of a plan,
 * one run and every view of the read, with a page of the catalog.
 */
@McpServerTest
class TestCaseToolsTest {

    private static final String MILESTONE = "M1";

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

    private static List<Map<String, Object>> cases(String... keys) {
        return List.of(keys).stream().map(key -> Map.<String, Object>of("key", key, "framework", "junit")).toList();
    }

    private static Map<String, Object> result(String key, String outcome) {
        return Map.of("key", key, "outcome", outcome);
    }

    private static void enableTests(Scenario scenario) {
        scenario.bean(ProjectAttributeService.class).set(scenario.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
    }

    @Test
    @DisplayName("TCM-MCP-01: ledger_test_sync and ledger_test_results are write tools (required operationKey and reason, the attestation parameter, the outcome choices; cases, upload or ingest_id for the plan and results, upload or ingest_id with the file formats for a run), ledger_tests is a read tool with the required project and the view choices; all three are in the tool contract")
    void theToolsHaveTheirContract(McpSession session) {
        assertThat(ToolContract.WRITE).contains("ledger_test_sync", "ledger_test_results");
        assertThat(ToolContract.READ).contains("ledger_tests");
        SchemaView sync = SchemaView.of(session.mapper(), session.tool("ledger_test_sync").inputSchema());
        assertThat(sync.required()).containsExactlyInAnyOrder("project_id", "reason", "operationKey");
        assertThat(sync.properties()).containsKeys("milestone_id", "milestone", "cases", "renames", "upload", "ingest_id",
                "source_ref", "_hostAttestation");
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
        assertThat(tests.properties()).doesNotContainKey("_hostAttestation");
        assertThat(tests.at("view").orElseThrow().allowed())
                .containsExactly("catalog", "revision", "diff", "runs", "run", "gaps", "scope", "waivers");
    }

    @Test
    @DisplayName("TCM-MCP-02: a project without test cases refuses a plan with TESTS_DISABLED; with them on, an agent syncs three cases, records a run with one failure, and reads the revision with its tally, the diff, the gaps, the runs, the unmet results of the run and the catalog in pages of two")
    void aPlanARunAndTheirReads(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        assertThat(session.failed("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project, "milestone",
                MILESTONE, "cases", cases("a.CaseTest#one"))).code()).isEqualTo("TESTS_DISABLED");
        enableTests(scenario);

        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", call(Scenario.AUTHOR, "project_id", project,
                "milestone", MILESTONE, "cases", cases("a.CaseTest#one", "a.CaseTest#two", "b.OtherTest#three")),
                WriteOutputs.TestSynced.class);
        assertThat(synced.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(synced.members()).isEqualTo(3);
        assertThat(synced.added()).isEqualTo(3);
        assertThat(synced.headRevisionId()).isEqualTo(synced.revisionId());

        WriteOutputs.TestResultsRecorded run = session.ok("ledger_test_results", call(Scenario.AUTHOR, "project_id",
                project, "milestone", MILESTONE, "run_key", "ci-1", "results", List.of(result("a.CaseTest#one", "PASS"),
                        result("a.CaseTest#two", "FAIL"), result("b.OtherTest#three", "PASS"))),
                WriteOutputs.TestResultsRecorded.class);
        assertThat(run.pass()).isEqualTo(2);
        assertThat(run.fail()).isEqualTo(1);
        assertThat(run.met()).isEqualTo(2);
        assertThat(run.unmet()).isEqualTo(1);

        TestOutputs.Tests revision = session.ok("ledger_tests", read(project, "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(revision.view()).isEqualTo("revision");
        assertThat(revision.revision().id()).isEqualTo(synced.revisionId());
        assertThat(revision.tally().members()).isEqualTo(3);
        assertThat(revision.tally().met()).isEqualTo(2);
        assertThat(revision.tally().failed()).isEqualTo(1);
        assertThat(revision.tally().satisfied()).isFalse();

        TestOutputs.Tests diff = session.ok("ledger_tests", read(project, "view", "diff", "id", synced.revisionId()),
                TestOutputs.Tests.class);
        assertThat(diff.diffs()).extracting(TestOutputs.Diff::change).containsOnly("ADDED").hasSize(3);

        TestOutputs.Tests gaps = session.ok("ledger_tests", read(project, "view", "gaps", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(gaps.gaps()).extracting(TestOutputs.Gap::key, TestOutputs.Gap::standing)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("a.CaseTest#two", "FAIL"));

        TestOutputs.Tests runs = session.ok("ledger_tests", read(project, "view", "runs", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(runs.runs()).extracting(TestOutputs.Run::id).containsExactly(run.runId());

        TestOutputs.Tests unmet = session.ok("ledger_tests", read(project, "view", "run", "id", run.runId(),
                "unmet_only", true), TestOutputs.Tests.class);
        assertThat(unmet.results()).extracting(TestOutputs.Result::key, TestOutputs.Result::outcome)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("a.CaseTest#two", "FAIL"));

        TestOutputs.Tests first = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2),
                TestOutputs.Tests.class);
        assertThat(first.cases()).hasSize(2);
        assertThat(first.truncated()).isTrue();
        TestOutputs.Tests second = session.ok("ledger_tests", read(project, "view", "catalog", "max_rows", 2,
                "cursor", first.nextCursor()), TestOutputs.Tests.class);
        assertThat(second.cases()).extracting(TestOutputs.Case::key).containsExactly("b.OtherTest#three");
        assertThat(second.truncated()).isFalse();

        TestOutputs.Tests filtered = session.ok("ledger_tests", read(project, "view", "catalog", "contains",
                "casetest"), TestOutputs.Tests.class);
        assertThat(filtered.cases()).extracting(TestOutputs.Case::key)
                .containsExactly("a.CaseTest#one", "a.CaseTest#two");
    }

    @Test
    @DisplayName("TCM-MCP-03: in one batch an agent gives a task of the milestone a test scope and asks for a waiver of a failing case; a reviewer approves the waiver with ledger_review, and ledger_tests shows the scope with the case waived and the waiver in the waivers view")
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
                        "key", "a.CaseTest#two", "kind", "FAIL", "reason", "fails on the build machine")));
        ops.remove("reason");
        JsonNode batch = session.ok("ledger_batch", ops, JsonNode.class);
        JsonNode scoped = batch.path("results").get(0);
        assertThat(scoped.path("selector_no").asInt()).isEqualTo(1);
        assertThat(scoped.path("members").asInt()).isEqualTo(2);
        JsonNode asked = batch.path("results").get(1);
        assertThat(asked.path("state").asString()).isEqualTo("REQUESTED");

        WriteOutputs.Transitioned approved = session.ok("ledger_review", call(Scenario.REVIEWER, "entity", "test_waiver",
                "id", asked.path("waiver_id").asString(), "expected_version", asked.path("version").asLong(), "to",
                "APPROVED"), WriteOutputs.Transitioned.class);
        assertThat(approved.to()).isEqualTo("APPROVED");

        TestOutputs.Tests scope = session.ok("ledger_tests", read(project, "view", "scope", "id", task),
                TestOutputs.Tests.class);
        assertThat(scope.scope().selectors()).extracting(TestOutputs.Selector::pattern).containsExactly("a.CaseTest#");
        assertThat(scope.gaps()).extracting(TestOutputs.Gap::key, TestOutputs.Gap::standing).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("a.CaseTest#one", "NOT_RUN"),
                org.assertj.core.groups.Tuple.tuple("a.CaseTest#two", "WAIVED"));
        TestOutputs.Tests waivers = session.ok("ledger_tests", read(project, "view", "waivers", "milestone", MILESTONE),
                TestOutputs.Tests.class);
        assertThat(waivers.waivers()).extracting(TestOutputs.Waiver::key, TestOutputs.Waiver::state)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("a.CaseTest#two", "APPROVED"));
    }
}
