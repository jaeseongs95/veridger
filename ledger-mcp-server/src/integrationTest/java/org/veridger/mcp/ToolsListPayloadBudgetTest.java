// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;

/** The size of {@code tools/list} and of the primary read tool responses, measured over the real MCP transport. */
@VeridgerKind("INT")
@McpServerTest
class ToolsListPayloadBudgetTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9684")
    @Test
    @DisplayName("tools/list serves the 50 tools, and its size is reported for the reader: no limit is set on it")
    void theSizeOfTheToolsListIsReported(McpSession session, TestReporter reporter) {
        List<Tool> tools = session.tools();

        assertThat(tools).hasSize(50);

        String json = session.mapper().writeValueAsString(tools);
        reporter.publishEntry(Map.of(
                "toolsListChars", Integer.toString(json.length()),
                "toolsListBytes", Integer.toString(json.getBytes(StandardCharsets.UTF_8).length)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9933")
    @Test
    @DisplayName("primary read responses omit null/empty auxiliary envelope fields and stay compact on seeded data")
    void primaryReadResponsesStayCompactAndOmitNullAuxiliaryFields(McpSession session, SharedSeed shared,
            TestReporter reporter) {
        Seed seed = shared.data();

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
