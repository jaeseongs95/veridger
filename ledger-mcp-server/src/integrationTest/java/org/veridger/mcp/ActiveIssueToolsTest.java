// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.BatchResults;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import tools.jackson.databind.JsonNode;

/** An issue that work has started on ({@code ACTIVE}), as the tools move, list and count it. */
@VeridgerKind("INT")
@McpServerTest
class ActiveIssueToolsTest {

    private static final String MILESTONE = "Started Work";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWW01")
    @Test
    @DisplayName("ledger_batch starts an OPEN issue: ledger_issues gives it for ACTIVE and not for OPEN, the statistics and the "
            + "milestone count it as open, and its deliverable resolves it")
    void anIssueStartedInABatchIsListedAndCountedAsOpen(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        scenario.bean(MilestoneService.class).add(project, MILESTONE, null);
        String started = createIssue(session, scenario, "started");
        String waiting = createIssue(session, scenario, "waiting");

        BatchResults batch = session.ok("ledger_batch",
                Calls.Batch.of(Scenario.AUTHOR, Calls.Op.transition("issue", started, 1, "ACTIVE")), BatchResults.class);

        assertThat(batch.results()).singleElement().satisfies(entry -> {
            assertThat(entry.id()).isEqualTo(started);
            assertThat(entry.from()).isEqualTo("OPEN");
            assertThat(entry.to()).isEqualTo("ACTIVE");
        });
        assertThat(idsIn(session, project, "ACTIVE")).containsExactly(started);
        assertThat(idsIn(session, project, "OPEN")).containsExactly(waiting);

        ReadOutputs.Stats stats = session.ok("ledger_stats",
                Args.of().with("project", project).with("milestone", MILESTONE), ReadOutputs.Stats.class);
        assertThat(stats.issuesByStatus()).containsEntry("ACTIVE", 1L).containsEntry("OPEN", 1L);
        assertThat(stats.readiness()).isNotNull().satisfies(readiness -> {
            assertThat(readiness.openIssues()).isEqualTo(2);
            assertThat(readiness.totalIssues()).isEqualTo(2);
            assertThat(readiness.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
        });
        CallToolResult projects = session.call("ledger_projects",
                Args.of().with("project", project).with("include_milestones", true));
        assertThat(projects.isError()).isFalse();
        Map<String, JsonNode> milestones = new HashMap<>();
        session.mapper().valueToTree(projects.structuredContent()).path("data").path("items").get(0).path("milestones")
                .forEach(milestone -> milestones.put(milestone.path("name").asString(), milestone));
        assertThat(milestones).containsOnlyKeys(MILESTONE);
        assertThat(milestones.get(MILESTONE).path("open_issues").asLong()).isEqualTo(2);
        assertThat(milestones.get(MILESTONE).path("readiness_state").asString()).isEqualTo("BLOCKED");

        session.ok("ledger_record_deliverable",
                Ledger.withAttachment(session,
                        Calls.RecordDeliverable.ofIssue(started, "rev-started-01", Scenario.AUTHOR),
                        Ledger.uploadEvidence(session, Scenario.AUTHOR)).with("expected_version", 2),
                WriteOutputs.DeliverableRecorded.class);

        assertThat(idsIn(session, project, "RESOLVED")).containsExactly(started);
        assertThat(idsIn(session, project, "ACTIVE")).isEmpty();
    }

    private static String createIssue(McpSession session, Scenario scenario, String title) {
        return session.ok("ledger_issue_save",
                Args.from(session.mapper(), Calls.IssueSave.create(scenario.projectId(), title, Scenario.AUTHOR))
                        .with("milestone", MILESTONE),
                WriteOutputs.Saved.class).id();
    }

    private static List<String> idsIn(McpSession session, String project, String status) {
        return session.readItems(session.call("ledger_issues", Args.of().with("project", project).with("status", status)),
                ReadOutputs.IssueRow.class).items().stream().map(ReadOutputs.IssueRow::id).toList();
    }
}
