// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;

/**
 * Measured payload budgets for {@code tools/list} and primary read tool responses over the real MCP transport,
 * guarding the token optimization baseline against silent regressions.
 */
@McpServerTest
class ToolsListPayloadBudgetTest {

    /** Pre-optimization baseline (34 tools serialized in 13.1.1) for the same 34-tool cohort. */
    private static final int PRE_OPTIMIZATION_34_TOOL_CHARS = 188_749;

    /** The tools introduced since 15.0.0 (ADR and verification records in 15.0.0, test cases in 15.1.0), excluded when comparing the 34-tool cohort. */
    private static final Set<String> ADDED_SINCE_15_0 = Set.of(
            "ledger_adr_save", "ledger_adr", "ledger_adrs",
            "ledger_record_verification", "ledger_verifications", "ledger_verification",
            "ledger_test_sync", "ledger_test_results", "ledger_tests");

    @Test
    @DisplayName("serialized tools/list payload stays within the measured optimization budget for both the 34-tool cohort and the full 43-tool catalog")
    void toolsListPayloadStaysWithinMeasuredBudget(McpSession session, TestReporter reporter) {
        List<Tool> allTools = session.tools();
        List<Tool> cohort34 = allTools.stream().filter(tool -> !ADDED_SINCE_15_0.contains(tool.name())).toList();

        assertThat(allTools).hasSize(43);
        assertThat(cohort34).hasSize(34);

        String allJson = session.mapper().writeValueAsString(allTools);
        String cohortJson = session.mapper().writeValueAsString(cohort34);
        int allChars = allJson.length();
        int allBytes = allJson.getBytes(StandardCharsets.UTF_8).length;
        int cohortChars = cohortJson.length();
        int cohortBytes = cohortJson.getBytes(StandardCharsets.UTF_8).length;
        double reductionPct = (1.0 - (double) cohortChars / PRE_OPTIMIZATION_34_TOOL_CHARS) * 100.0;

        reporter.publishEntry(Map.of(
                "tools34Chars", Integer.toString(cohortChars),
                "tools34Bytes", Integer.toString(cohortBytes),
                "tools34ReductionPct", String.format("%.1f", reductionPct),
                "tools43Chars", Integer.toString(allChars),
                "tools43Bytes", Integer.toString(allBytes)));

        // Guard the measured reduction for the 34-tool cohort (>= 20% below 13.1.1's 188,749 chars) and the 43-tool ceiling.
        assertThat(cohortChars).as("34-tool cohort chars (%s vs 13.1.1 %s)", cohortChars, PRE_OPTIMIZATION_34_TOOL_CHARS)
                .isLessThanOrEqualTo(151_000);
        // 15.1.0 raised the ceiling from 185,000 for the three test case tools (188,648 measured with them), then from
        // 192,000 for the test scope and waiver ops of ledger_batch and the test decisions of ledger_review (192,004), then
        // from 194,000 for the manifest file upload of ledger_test_sync (195,558).
        assertThat(allChars).as("43-tool full catalog chars").isLessThanOrEqualTo(197_000);
    }

    @Test
    @DisplayName("primary read responses omit null/empty auxiliary envelope fields and stay compact on seeded data")
    void primaryReadResponsesStayCompactAndOmitNullAuxiliaryFields(McpSession session, Scenario scenario,
            TestReporter reporter) {
        Seed seed = Seed.create(session, scenario);

        CallToolResult projects = session.call("ledger_projects", Map.of("project", seed.project(), "include_milestones", true));
        CallToolResult got = session.call("ledger_get", Map.of(
                "ids", List.of(seed.issue(), seed.spec(), seed.task(), seed.criterion(), seed.resolved()),
                "include_details", true));
        CallToolResult issue = session.call("ledger_issue", Map.of("id", seed.issue()));
        CallToolResult issues = session.call("ledger_issues", Map.of("project", seed.project()));
        CallToolResult history = session.call("ledger_history", Map.of("project", seed.project()));

        String projectsText = McpSession.text(projects);
        String gotText = McpSession.text(got);
        String issueText = McpSession.text(issue);
        String issuesText = McpSession.text(issues);
        String historyText = McpSession.text(history);

        reporter.publishEntry(Map.of(
                "ledgerProjectsChars", Integer.toString(projectsText.length()),
                "ledgerGet5Chars", Integer.toString(gotText.length()),
                "ledgerIssueChars", Integer.toString(issueText.length()),
                "ledgerIssuesChars", Integer.toString(issuesText.length()),
                "ledgerHistoryChars", Integer.toString(historyText.length())));

        for (String text : List.of(projectsText, gotText, issueText, issuesText, historyText)) {
            assertThat(text).doesNotContain("\"error\":null").doesNotContain("\"next_cursor\":null");
        }
        assertThat(gotText).doesNotContain("\"not_found\":[]");
        assertThat(projectsText.length()).as("ledger_projects response length").isLessThan(1_000);
        assertThat(gotText.length()).as("ledger_get(5 details) response length").isLessThan(8_000);
        assertThat(issueText.length()).as("ledger_issue response length").isLessThan(2_000);
        assertThat(issuesText.length()).as("ledger_issues response length").isLessThan(2_000);
        assertThat(historyText.length()).as("ledger_history response length").isLessThan(12_000);
    }
}
