// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.mcp.support.TestCaseCalls.create;
import static org.veridger.mcp.support.TestCaseCalls.read;
import static org.veridger.mcp.support.TestCaseCalls.sync;
import static org.veridger.mcp.support.TestCaseCalls.test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.TestCaseCalls;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import tools.jackson.databind.JsonNode;

/**
 * The number of a test case ties everything that is known of it: the test that checks it ({@code ledger_test_sync}), the
 * specifications it checks ({@code ledger_link}, {@code ledger_spec}) and its results with their parts
 * ({@code ledger_test_results}). What an agent reads when the server refuses is checked here as well, as the agent sees it.
 */
@VeridgerKind("INT")
@McpServerTest
class TestCaseNumberTest {

    private static final String MILESTONE = "M1";
    private static final String SUITE = "backend";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9668")
    @Test
    @DisplayName("a sync replaces the tests of its suite only: a renamed test keeps its case, a case whose test is gone is named with "
            + "the test it had, a test without a number is reported, and the cases stay in the milestone")
    void aSyncReplacesTheTestsOfItsSuite(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        String milestoneId = TestCaseCalls.milestone(scenario, MILESTONE);
        TestCaseCalls.enable(scenario);
        String kept = create(session, project, "UNIT", "kept case");
        String dropped = create(session, project, "UNIT", "dropped case");
        String other = create(session, project, "E2E", "case of the other suite");
        session.ok("ledger_test_sync", sync(project, "web", List.of(test("cart > pays", "E2E", other))),
                WriteOutputs.TestSynced.class);
        session.ok("ledger_test_sync", sync(project, SUITE, List.of(test("demo.A.one()", "UNIT", kept),
                test("demo.A.two()", "UNIT", dropped)), "milestone", MILESTONE), WriteOutputs.TestSynced.class);

        Map<String, Object> renamed = test("demo.A.renamed()", "UNIT", kept);
        renamed.put("framework", "junit5");
        renamed.put("path", "src/test/java/demo/A.java");
        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", sync(project, SUITE,
                List.of(renamed, test("demo.A.isListed()", "UNIT")), "source_ref", "abc123"), WriteOutputs.TestSynced.class);

        assertThat(synced.suite()).isEqualTo(SUITE);
        assertThat(synced.tests()).isEqualTo(2);
        assertThat(synced.linkedCases()).isEqualTo(1);
        assertThat(synced.unnumbered()).isEqualTo(1);
        assertThat(synced.unnumberedTests()).containsExactly(new WriteOutputs.UnnumberedTest("demo.A.isListed()", "UNIT"));
        assertThat(synced.unlinkedCases()).isEqualTo(1);
        assertThat(synced.casesWithoutTest()).containsExactly(new WriteOutputs.CaseWithoutTest(dropped, "demo.A.two()"));
        assertThat(read(session, project, kept).test()).isEqualTo(new TestOutputs.Test("demo.A.renamed()", SUITE, "junit5",
                "src/test/java/demo/A.java", false));
        TestOutputs.Case withoutTest = read(session, project, dropped);
        assertThat(withoutTest.test()).isNull();
        assertThat(withoutTest.state()).isEqualTo("ACTIVE");
        assertThat(withoutTest.milestoneIds()).containsExactly(milestoneId);
        assertThat(Objects.requireNonNull(read(session, project, other).test()).suite()).isEqualTo("web");
        assertThat(session.ok("ledger_tests", Map.of("project", project, "without_test", true), TestOutputs.Tests.class)
                .cases()).extracting(TestOutputs.Case::id).containsExactly(dropped);
        assertThat(session.ok("ledger_tests", Map.of("project", project, "view", "gaps", "milestone", MILESTONE),
                TestOutputs.Tests.class).gaps()).extracting(TestOutputs.Gap::caseId, TestOutputs.Gap::withoutTest)
                .containsExactly(Tuple.tuple(kept, false), Tuple.tuple(dropped, true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9669")
    @Test
    @DisplayName("a refused sync tells the agent the place and the reason with the number and the test it is about, and changes "
            + "nothing: an unknown number, one of another project, a retired case, another kind, one number on two tests of a "
            + "suite or of two, a name twice, a malformed number, no kind")
    void aRefusedSyncNamesTheNumberAndTheTest(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        TestCaseCalls.enable(scenario);
        String linked = create(session, project, "UNIT", "linked case");
        String free = create(session, project, "UNIT", "free case");
        String retired = create(session, project, "UNIT", "retired case");
        session.ok("ledger_test_case_save", Calls.write(Scenario.AUTHOR, "project_id", project, "id", retired,
                "expected_version", 0L, "state", "RETIRED"), WriteOutputs.TestCaseSaved.class);
        Scenario second = scenario.anotherProject();
        TestCaseCalls.enable(second);
        String foreign = create(session, second.projectId(), "UNIT", "case of another project");
        String unknown = scenario.code() + "-TC-UNIT-9999";
        session.ok("ledger_test_sync", sync(project, SUITE, List.of(test("demo.A.one()", "UNIT", linked))),
                WriteOutputs.TestSynced.class);

        refused(session, project, List.of(test("demo.A.new()", "UNIT", unknown)), "tests", unknown + " (demo.A.new())",
                "does not have");
        refused(session, project, List.of(test("demo.A.new()", "UNIT", foreign)), "tests", foreign + " (demo.A.new())",
                "does not have");
        refused(session, project, List.of(test("demo.A.new()", "UNIT", retired)), "tests", retired + " (demo.A.new())",
                "retired");
        refused(session, project, List.of(test("demo.A.one()", "UNIT", linked), test("demo.B.new()", "INT", free)),
                "tests[1].case_ids", free, "UNIT", "INT");
        refused(session, project, List.of(test("demo.A.one()", "UNIT", free), test("demo.A.new()", "UNIT", free)),
                "tests[1].case_ids", free, "demo.A.one()", "demo.A.new()");
        refused(session, project, List.of(test("demo.A.one()", "UNIT", linked), test("demo.A.one()", "UNIT", free)),
                "tests[1].name", "demo.A.one()");
        refused(session, project, List.of(test("demo.A.new()", "UNIT", scenario.code() + "-TC-UNIT-1")),
                "tests[0].case_ids", "must match");
        Map<String, Object> withoutKind = test("demo.A.new()", "UNIT", free);
        withoutKind.remove("case_kind");
        refused(session, project, List.of(withoutKind), "tests[0].case_kind", "required");
        ToolError otherSuite = session.failed("ledger_test_sync", sync(project, "web",
                List.of(test("cart > pays", "UNIT", linked))));
        assertRefusal(otherSuite, "tests", linked, "cart > pays", "demo.A.one()", SUITE);

        assertThat(Objects.requireNonNull(read(session, project, linked).test()).name()).isEqualTo("demo.A.one()");
        assertThat(read(session, project, free).test()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9670")
    @Test
    @DisplayName("a project whose attribute test_case_id_required is on refuses a sync with a test without a number, names that test, "
            + "and takes the sync once the test carries the number of a case")
    void aProjectCanRequireNumbers(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        TestCaseCalls.enable(scenario);
        TestCaseCalls.attribute(scenario, "test_case_id_required", true);

        refused(session, project, List.of(test("demo.A.isListed()", "UNIT")), "tests", "demo.A.isListed()",
                "without a case number");

        String created = create(session, project, "UNIT", "listed case");
        assertThat(session.ok("ledger_test_sync", sync(project, SUITE, List.of(test("demo.A.isListed()", "UNIT", created))),
                WriteOutputs.TestSynced.class).linkedCases()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9671")
    @Test
    @DisplayName("under test_gate a sync turns off the test of an unmet case in the milestone, as an author may take a case out")
    void turningOffAnUnmetTestIsAccepted(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        TestCaseCalls.milestone(scenario, MILESTONE);
        TestCaseCalls.enable(scenario);
        TestCaseCalls.attribute(scenario, "test_gate", true);
        String caseId = create(session, project, "UNIT", "guarded case");
        session.ok("ledger_test_sync", sync(project, SUITE, List.of(test("demo.A.one()", "UNIT", caseId)), "milestone",
                MILESTONE), WriteOutputs.TestSynced.class);
        Map<String, Object> off = test("demo.A.one()", "UNIT", caseId);
        off.put("disabled", true);

        WriteOutputs.TestSynced synced = session.ok("ledger_test_sync", sync(project, SUITE, List.of(off), "milestone",
                MILESTONE), WriteOutputs.TestSynced.class);
        assertThat(synced.milestoneDisabled()).isEqualTo(1);
        assertThat(Objects.requireNonNull(read(session, project, caseId).test()).disabled()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9672")
    @Test
    @DisplayName("a case is linked to a specification with ledger_batch(op=test_link): ledger_spec and ledger_get list the case with "
            + "where it stands in its milestone, ledger_tests finds it by spec_id and shows the link in view=links, and "
            + "action=remove with its link_no takes the link away")
    void aCaseChecksASpecification(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        String milestoneId = TestCaseCalls.milestone(scenario, MILESTONE);
        TestCaseCalls.enable(scenario);
        String spec = spec(session, project, "checked spec");
        String first = create(session, project, "INT", "first case", "milestones", List.of(MILESTONE));
        String later = create(session, project, "UNIT", "later case");
        session.ok("ledger_batch", testLink(Scenario.AUTHOR, project, spec, first), JsonNode.class);
        session.ok("ledger_batch", testLink(Scenario.AUTHOR, project, spec, later), JsonNode.class);
        session.ok("ledger_test_results", Calls.write(Scenario.AUTHOR, "project_id", project, "milestone", MILESTONE,
                "results", List.of(TestCaseCalls.result(first, "FAIL"))), WriteOutputs.TestResultsRecorded.class);

        List<ReadOutputs.SpecCase> expected = List.of(
                new ReadOutputs.SpecCase(1, first, "INT", "first case", "ACTIVE", true, null, null, false,
                        List.of(new ReadOutputs.CaseStanding(milestoneId, MILESTONE, "FAIL"))),
                new ReadOutputs.SpecCase(2, later, "UNIT", "later case", "ACTIVE", true, null, null, false, List.of()));
        assertThat(session.ok("ledger_spec", new Calls.IdOnly(spec), ReadOutputs.Spec.class).testCases())
                .containsExactlyElementsOf(expected);
        JsonNode got = session.ok("ledger_get", Map.of("ids", List.of(spec), "include_details", true), JsonNode.class);
        assertThat(got.path("spec_details").path(0).path("test_cases").valueStream()
                .map(c -> c.path("case_id").asString())).containsExactly(first, later);
        assertThat(read(session, project, first).checks()).containsExactly(new TestOutputs.CheckRef("spec", spec));
        assertThat(casesOfSpec(session, project, spec)).containsExactly(first, later);
        TestOutputs.Links links = Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "view", "links",
                "id", spec), TestOutputs.Tests.class).links());
        assertThat(links.links()).extracting(TestOutputs.Link::linkNo, TestOutputs.Link::pattern)
                .containsExactly(Tuple.tuple(1, first), Tuple.tuple(2, later));

        Map<String, Object> unlink = Calls.write(Scenario.AUTHOR, "ops", List.of(Map.of("op", "test_link", "project_id", project,
                "entity", "spec", "id", spec, "action", "remove", "link_no", 2, "reason", Scenario.REASON)));
        unlink.remove("reason");
        session.ok("ledger_batch", unlink, JsonNode.class);
        assertThat(casesOfSpec(session, project, spec)).containsExactly(first);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9673")
    @Test
    @DisplayName("a case is not linked to a specification of another project, an author without test_scope cannot link it, and the "
            + "old ways are refused: ledger_link(kind=test_case_spec), spec_ids of ledger_test_case_save, op=test_scope and view=scope")
    void aSpecificationLinkStaysInItsProjectAndTheOldWaysAreGone(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        TestCaseCalls.enable(scenario);
        String spec = spec(session, project, "own spec");
        String foreign = spec(session, scenario.anotherProject().projectId(), "foreign spec");
        String caseId = create(session, project, "UNIT", "own case");

        ToolError elsewhere = session.failed("ledger_batch", testLink(Scenario.AUTHOR, project, foreign, caseId));
        assertThat(elsewhere.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(elsewhere.issues()).singleElement().satisfies(issue -> assertThat(issue.path()).endsWith("id"));
        String casesOnly = scenario.actorWith("cases-only", "read", "test_sync");
        ToolError denied = session.failed("ledger_batch", testLink(casesOnly, project, spec, caseId));
        assertThat(denied.code()).isEqualTo("SESSION_NOT_GRANTED");
        assertThat(denied.message()).as("the scope that is missing").contains("test_scope");

        assertRefusal(session.failed("ledger_link", Calls.write(Scenario.AUTHOR, "kind", "test_case_spec", "a", caseId,
                "b", spec)), "kind", "test_case_spec");
        assertThat(session.failed("ledger_test_case_save", Calls.write(Scenario.AUTHOR, "project_id", project, "kind", "UNIT",
                "title", "stray case", "purpose", "Names a specification", "spec_ids", List.of(spec))).code())
                .isEqualTo("VALIDATION_FAILED");
        Map<String, Object> old = Calls.write(Scenario.AUTHOR, "ops", List.of(Map.of("op", "test_scope", "project_id", project,
                "entity", "spec", "id", spec, "action", "add", "kind", "CASE", "pattern", caseId, "reason", Scenario.REASON)));
        old.remove("reason");
        assertThat(session.failed("ledger_batch", old).code()).isEqualTo("VALIDATION_FAILED");
        assertThat(session.failed("ledger_tests", Map.of("project", project, "view", "scope", "id", spec)).code())
                .isEqualTo("VALIDATION_FAILED");
        assertThat(casesOfSpec(session, project, spec)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9674")
    @Test
    @DisplayName("a result with parts tells which value and environment failed: ledger_tests(view=run) counts the parts and lists those "
            + "that did not pass; a part that is worse than its case and a case named by nothing but a test are refused")
    void aResultKeepsItsParts(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        TestCaseCalls.enable(scenario);
        TestCaseCalls.milestone(scenario, MILESTONE);
        String caseId = create(session, project, "INT", "case of three values", "milestones", List.of(MILESTONE));
        List<Map<String, Object>> parts = List.of(
                Map.of("variant", "linux", "name", "[1] empty cart", "outcome", "PASS", "duration_ms", 4),
                Map.of("variant", "linux", "name", "[2] full cart", "outcome", "FAIL", "duration_ms", 6, "message",
                        "expected 2 but was 3"),
                Map.of("variant", "windows", "name", "[1] empty cart", "outcome", "PASS"));

        assertRefusal(session.failed("ledger_test_results", results(project, Map.of("case_id", caseId, "outcome", "PASS",
                "parts", parts))), "results[0].parts", "no part may be worse");
        assertRefusal(session.failed("ledger_test_results", results(project, Map.of("outcome", "PASS"))),
                "results[0].case_id", "required");

        WriteOutputs.TestResultsRecorded run = session.ok("ledger_test_results", results(project, Map.of("case_id", caseId,
                "outcome", "FAIL", "message", "1 of 3 failed", "parts", parts)), WriteOutputs.TestResultsRecorded.class);

        assertThat(run.fail()).as("three parts are one result of one case").isEqualTo(1);
        assertThat(session.ok("ledger_tests", Map.of("project", project, "id", run.runId()), TestOutputs.Tests.class)
                .results()).singleElement().satisfies(result -> {
                    assertThat(result.caseId()).isEqualTo(caseId);
                    assertThat(result.partCount()).isEqualTo(3);
                    assertThat(result.unmetParts()).containsExactly(new TestOutputs.Part("linux", "[2] full cart", "FAIL",
                            false, 6L, "expected 2 but was 3"));
                    assertThat(result.moreUnmetParts()).isZero();
                });
    }

    private static void refused(McpSession session, String project, List<Map<String, Object>> tests, String path,
            String... reason) {
        assertRefusal(session.failed("ledger_test_sync", sync(project, SUITE, tests)), path, reason);
    }

    private static void assertRefusal(ToolError refusal, String path, String... reason) {
        assertThat(refusal.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(refusal.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.path()).isEqualTo(path);
            assertThat(issue.reason()).contains(reason);
        });
    }

    private static Map<String, Object> results(String project, Map<String, Object> result) {
        return Calls.write(Scenario.AUTHOR, "project_id", project, "milestone", MILESTONE, "results", List.of(result));
    }

    /** The batch that links the case to the specification, as {@code actor}. */
    private static Map<String, Object> testLink(String actor, String project, String spec, String caseId) {
        Map<String, Object> call = Calls.write(actor, "ops", List.of(Map.of("op", "test_link", "project_id", project,
                "entity", "spec", "id", spec, "action", "add", "kind", "CASE", "pattern", caseId, "reason", Scenario.REASON)));
        call.remove("reason");
        return call;
    }

    private static String spec(McpSession session, String project, String title) {
        return session.ok("ledger_spec_save", Calls.SpecSave.create(project, title, Scenario.AUTHOR),
                WriteOutputs.Saved.class).id();
    }

    private static List<String> casesOfSpec(McpSession session, String project, String spec) {
        return Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "spec_id", spec),
                TestOutputs.Tests.class).cases()).stream().map(TestOutputs.Case::id).toList();
    }
}
