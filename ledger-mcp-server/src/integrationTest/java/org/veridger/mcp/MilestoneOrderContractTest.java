// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.tool.ReadOutputs;
import tools.jackson.databind.JsonNode;

/**
 * The order of the milestones of a project as an agent sees it over MCP: {@code ledger_batch} creates a milestone last and moves
 * one by its id, {@code ledger_projects} lists them in their order with their ids, {@code ledger_history} names the milestone
 * rows by {@code entity=milestone}, and a list narrowed to a milestone the project does not have is {@code NOT_FOUND}.
 */
@VeridgerKind("INT")
@McpServerTest
class MilestoneOrderContractTest {

    private static Args batch(Args op) {
        return Args.of().with("operationKey", Calls.freshKey()).with("default_reason", Scenario.REASON)
                .with("ops", List.of(op)).with("_hostAttestation", Scenario.AUTHOR);
    }

    private static JsonNode result(McpSession session, Args op) {
        return session.mapper().valueToTree(session.call("ledger_batch", batch(op)).structuredContent()).path("data")
                .path("results").get(0);
    }

    private static List<ReadOutputs.MilestoneSummary> milestones(McpSession session, String project) {
        return Objects.requireNonNull(session.readItems(session.call("ledger_projects", Args.of().with("project", project)
                .with("include_milestones", true).with("include_inactive", true)), ReadOutputs.ProjectRow.class)
                .items().getFirst().milestones());
    }

    private static long versionOf(McpSession session, String project, String name) {
        return milestones(session, project).stream().filter(m -> name.equals(m.name())).findFirst().orElseThrow().version();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0891")
    @Test
    @DisplayName("MSO-19: ledger_batch creates milestones last (sort_order in the answer) and moves one by milestone_id; ledger_projects lists them by sort_order with milestone_id; ledger_history lists the milestone rows with entity=milestone, oldest first; a list filter by an unknown name or id is NOT_FOUND and one by the id finds the item; move_to with create and two move arguments are VALIDATION_FAILED")
    void anAgentOrdersTheMilestonesOfAProject(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        // the project has a milestone already, after which the batch creates its own, and an issue that is linked to none
        seed.milestone();
        seed.resolved();
        String project = seed.project();
        JsonNode first = result(session, Args.of().with("op", "milestone").with("project_id", project)
                .with("name", "order-a").with("create", true)
                .with("link_items", Map.of("issue", List.of(seed.issue()))));
        JsonNode second = result(session, Args.of().with("op", "milestone").with("project_id", project)
                .with("name", "order-b").with("create", true));
        assertThat(second.path("sort_order").asLong()).isEqualTo(first.path("sort_order").asLong() + 1);

        JsonNode moved = result(session, Args.of().with("op", "milestone").with("project_id", project)
                .with("milestone_id", second.path("milestone_id").asString())
                .with("move_before_id", first.path("milestone_id").asString())
                .with("expected_version", versionOf(session, project, "order-b")));
        assertThat(moved.path("sort_order").asLong()).isEqualTo(first.path("sort_order").asLong());
        assertThat(moved.path("version").asLong()).as("the answer gives the version that the list shows then")
                .isEqualTo(versionOf(session, project, "order-b")).isEqualTo(second.path("version").asLong() + 1);
        assertThat(milestones(session, project)).filteredOn(m -> m.name().startsWith("order-"))
                .extracting(ReadOutputs.MilestoneSummary::name).containsExactly("order-b", "order-a");
        assertThat(milestones(session, project)).extracting(ReadOutputs.MilestoneSummary::sortOrder).isSorted();
        assertThat(milestones(session, project)).filteredOn(m -> "order-b".equals(m.name())).singleElement()
                .extracting(ReadOutputs.MilestoneSummary::milestoneId).isEqualTo(second.path("milestone_id").asString());

        var rows = session.readItems(session.call("ledger_history", Args.of().with("project", project)
                .with("entity", "milestone").with("entity_id", second.path("milestone_id").asString())),
                ReadOutputs.History.class).items();
        assertThat(rows).extracting(ReadOutputs.History::op).containsExactly("CREATE", "EDIT");

        var byId = Args.of().with("project", project).with("milestone_id", first.path("milestone_id").asString());
        assertThat(session.readItems(session.call("ledger_issues", byId), ReadOutputs.IssueRow.class).items())
                .extracting(ReadOutputs.IssueRow::id).containsExactly(seed.issue());
        assertThat(session.failed("ledger_issues", Args.of().with("project", project).with("milestone", "no-such"))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_search", Args.of().with("project", project).with("milestone_id", "no-such"))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_tasks", byId.with("milestone", "order-b")).code())
                .isEqualTo("VALIDATION_FAILED");

        assertThat(session.failed("ledger_batch", batch(Args.of().with("op", "milestone").with("project_id", project)
                .with("name", "order-c").with("create", true).with("move_to", "first"))).code())
                .isEqualTo("VALIDATION_FAILED");
        assertThat(session.failed("ledger_batch", batch(Args.of().with("op", "milestone").with("project_id", project)
                .with("milestone_id", second.path("milestone_id").asString()).with("move_to", "first")
                .with("move_after_id", first.path("milestone_id").asString())
                .with("expected_version", versionOf(session, project, "order-b")))).code())
                .isEqualTo("VALIDATION_FAILED");
    }
}
