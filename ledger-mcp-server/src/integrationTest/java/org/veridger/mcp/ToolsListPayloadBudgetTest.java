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

    /** The tools introduced since 15.0.0 (ADR, verification, test cases, work rules), excluded when comparing the 34-tool cohort. */
    private static final Set<String> ADDED_SINCE_15_0 = Set.of(
            "ledger_adr_save", "ledger_adr", "ledger_adrs",
            "ledger_record_verification", "ledger_verifications", "ledger_verification",
            "ledger_test_case_save", "ledger_test_sync", "ledger_test_results", "ledger_tests",
            "ledger_rules", "ledger_rule_propose", "ledger_rules_ack",
            "ledger_rule_drafts", "ledger_rule_decide", "ledger_rules_publish");

    @Test
    @DisplayName("serialized tools/list payload stays within the measured optimization budget for both the 34-tool cohort and the full 50-tool catalog")
    void toolsListPayloadStaysWithinMeasuredBudget(McpSession session, TestReporter reporter) {
        List<Tool> allTools = session.tools();
        List<Tool> cohort34 = allTools.stream().filter(tool -> !ADDED_SINCE_15_0.contains(tool.name())).toList();

        assertThat(allTools).hasSize(50);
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
                "tools50Chars", Integer.toString(allChars),
                "tools50Bytes", Integer.toString(allBytes)));

        // Guard the measured ceiling for the 34-tool cohort (17.0.0 adds test_case_save to ledger_batch and
        // test_case_milestone to ledger_link; still well below the 13.1.1 baseline 188,749) and the 50-tool full
        // catalog ceiling.
        assertThat(cohortChars).as("34-tool cohort chars (%s vs 13.1.1 %s)", cohortChars, PRE_OPTIMIZATION_34_TOOL_CHARS)
                .isLessThanOrEqualTo(162_000);
        // 50-tool full catalog must remain within the 240,000 ceiling, counted in characters and in the UTF-8 bytes that
        // cross the wire (a description with a character outside ASCII costs more bytes than characters)
        assertThat(allChars).as("50-tool full catalog chars").isLessThanOrEqualTo(240_000);
        assertThat(allBytes).as("50-tool full catalog UTF-8 bytes").isLessThanOrEqualTo(240_000);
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
