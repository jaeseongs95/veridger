// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;

/** Test cases, their tests and their results over MCP, as an agent writes them: the case first, then its number on the test. */
public final class TestCaseCalls {

    private TestCaseCalls() {
    }

    /** Turns the test cases of the project on. */
    public static void enable(Scenario scenario) {
        attribute(scenario, "test_cases", true);
    }

    /** Sets a yes or no attribute of the project. */
    public static void attribute(Scenario scenario, String name, boolean on) {
        scenario.bean(ProjectAttributeService.class).set(scenario.projectId(),
                List.of(new ProjectAttrInput(name, List.of(on ? "Y" : "N"), null)), null, TestOwners.OWNER);
    }

    /** Adds a milestone to the project; its id. */
    public static String milestone(Scenario scenario, String name) {
        MilestoneService milestones = scenario.bean(MilestoneService.class);
        milestones.add(scenario.projectId(), name, null);
        return milestones.list(scenario.projectId(), true).stream().filter(m -> name.equals(m.name())).findFirst()
                .orElseThrow().id();
    }

    /** Creates a test case with the further arguments given as names and values; the number the server gave it. */
    public static String create(McpSession session, String project, String kind, String title, Object... more) {
        Map<String, Object> arguments = Calls.write(Scenario.AUTHOR, "project_id", project, "kind", kind, "title", title,
                "purpose", "Verify " + title);
        arguments.putAll(Calls.pairs(more));
        return session.ok("ledger_test_case_save", arguments, WriteOutputs.TestCaseSaved.class).id();
    }

    /** A test of a suite as its source declares it. */
    public static Map<String, Object> test(String name, String kind, String... caseIds) {
        Map<String, Object> test = new LinkedHashMap<>();
        test.put("name", name);
        test.put("case_kind", kind);
        test.put("case_ids", List.of(caseIds));
        return test;
    }

    /** The arguments of a sync of the suite with the further arguments given as names and values. */
    public static Map<String, Object> sync(String project, String suite, List<Map<String, Object>> tests, Object... more) {
        Map<String, Object> arguments = Calls.write(Scenario.AUTHOR, "project_id", project, "suite", suite, "tests", tests);
        arguments.putAll(Calls.pairs(more));
        return arguments;
    }

    /** A result of a case without parts. */
    public static Map<String, Object> result(String caseId, String outcome) {
        return Map.of("case_id", caseId, "outcome", outcome);
    }

    /** The case as {@code ledger_tests} reads it. */
    public static TestOutputs.Case read(McpSession session, String project, String caseId) {
        return Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project, "view", "case", "id", caseId),
                TestOutputs.Tests.class).testCase());
    }
}
