// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import tools.jackson.databind.JsonNode;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;

/**
 * ADR-25 to ADR-28: the tools of the architecture decision records over MCP: the contract of {@code ledger_adr_save} (a write
 * tool with the attestation and the operation key), {@code ledger_adr} and {@code ledger_adrs} (reads), a round trip that
 * creates, decides and supersedes a record and meets the refusals of a decided one, and the records in {@code ledger_get},
 * {@code ledger_search} and {@code ledger_history}.
 */
@VeridgerKind("INT")
@McpServerTest
class AdrToolsTest {

    private static Map<String, Object> call(String author, Object... pairs) {
        return Calls.write(author, pairs);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0892")
    @Test
    @DisplayName("ADR-25: ledger_adr_save is a write tool (required operationKey and reason, the attestation parameter, the status choices) and ledger_adr and ledger_adrs are read tools with the required id and project; all three are in the tool contract")
    void theToolsHaveTheirContract(McpSession session) {
        assertThat(ToolContract.WRITE).contains("ledger_adr_save");
        assertThat(ToolContract.READ).contains("ledger_adr", "ledger_adrs");
        SchemaView save = SchemaView.of(session.mapper(), session.tool("ledger_adr_save").inputSchema());
        assertThat(save.required()).containsExactlyInAnyOrder("reason", "operationKey");
        assertThat(save.properties()).containsKeys("project_id", "id", "expected_version", "title",
                "context", "decision", "alternatives", "consequences", "status", "supersedes", "superseded_by",
                "links", "_hostAttestation");
        assertThat(String.valueOf(save.properties().get("status")))
                .contains("PROPOSED", "ACCEPTED", "REJECTED", "SUPERSEDED", "DEPRECATED");
        assertThat(SchemaView.of(session.mapper(), session.tool("ledger_adr").inputSchema()).required())
                .containsExactly("id");
        SchemaView listAdrs = SchemaView.of(session.mapper(), session.tool("ledger_adrs").inputSchema());
        assertThat(listAdrs.required()).containsExactly("project");
        assertThat(listAdrs.at("status").orElseThrow().allowed())
                .containsExactly("valid", "all", "PROPOSED", "ACCEPTED", "REJECTED", "SUPERSEDED", "DEPRECATED");
        assertThat(save.at("links[].kind").orElseThrow().allowed())
                .containsExactly("issue", "spec", "task", "milestone");
        assertThat(session.tool("ledger_adr_save").description()).contains("adr_update", "ADR_DECIDED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0893")
    @Test
    @DisplayName("ADR-26: an agent creates a record, accepts it, supersedes it with a new accepted record in one call, and reads both with the chain; a change of the text of a decided record is refused with ADR_DECIDED, and a null link entry with VALIDATION_FAILED")
    void createDecideAndSupersede(McpSession session, Scenario scenario) {
        AdrOutputs.AdrSaved created = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "project_id",
                scenario.projectId(), "title", "Use one database", "context", "line one\nline two"),
                AdrOutputs.AdrSaved.class);
        assertThat(created.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(created.id()).isEqualTo(scenario.code() + "-ADR-0001");
        assertThat(created.adrStatus()).isEqualTo("PROPOSED");
        assertThat(created.author()).isEqualTo(Scenario.AUTHOR);

        AdrOutputs.AdrSaved accepted = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "id", created.id(),
                "expected_version", 1, "status", "ACCEPTED"), AdrOutputs.AdrSaved.class);
        assertThat(accepted.adrStatus()).isEqualTo("ACCEPTED");
        assertThat(accepted.version()).isEqualTo(2);

        ToolError decided = session.failed("ledger_adr_save", call(Scenario.AUTHOR, "id", created.id(),
                "expected_version", 2, "decision", "changed afterwards"));
        assertThat(decided.code()).isEqualTo("ADR_DECIDED");

        AdrOutputs.AdrSaved successor = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "project_id",
                scenario.projectId(), "title", "Use two databases", "status", "ACCEPTED", "supersedes",
                List.of(created.id())), AdrOutputs.AdrSaved.class);
        assertThat(successor.superseded()).containsExactly(created.id());

        AdrOutputs.Adr old = session.ok("ledger_adr", Map.of("id", created.id()), AdrOutputs.Adr.class);
        assertThat(old.status()).isEqualTo("SUPERSEDED");
        assertThat(old.supersededBy()).isEqualTo(successor.id());
        assertThat(old.current()).isEqualTo(successor.id());
        assertThat(old.context()).isEqualTo("line one\nline two");
        assertThat(old.decidedAt()).isNotNull();
        assertThat(old.chain()).extracting(AdrOutputs.ChainEntry::id, AdrOutputs.ChainEntry::depth)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(created.id(), 0),
                        org.assertj.core.groups.Tuple.tuple(successor.id(), 1));
        assertThat(old.recentChanges()).isNotEmpty();
        AdrOutputs.Adr current = session.ok("ledger_adr", Map.of("id", successor.id()), AdrOutputs.Adr.class);
        assertThat(current.supersedes()).containsExactly(created.id());

        ToolError again = session.failed("ledger_adr_save", call(Scenario.AUTHOR, "project_id", scenario.projectId(),
                "title", "Third", "status", "ACCEPTED", "supersedes", List.of(created.id())));
        assertThat(again.code()).isEqualTo("ADR_NOT_ACCEPTED");
        ToolError missing = session.failed("ledger_adr", Map.of("id", scenario.code() + "-ADR-0404"));
        assertThat(missing.code()).isEqualTo("NOT_FOUND");
        ToolError malformed = session.failed("ledger_adr", Map.of("id", "not-an-adr"));
        assertThat(malformed.code()).isEqualTo("VALIDATION_FAILED");
        // an entry of links that is null is named, it is no internal error
        ToolError nullLink = session.failed("ledger_adr_save", call(Scenario.AUTHOR, "id", successor.id(),
                "expected_version", 1, "links", Collections.singletonList(null)));
        assertThat(nullLink.code()).isEqualTo("VALIDATION_FAILED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0894")
    @Test
    @DisplayName("ADR-27: ledger_adrs lists the records in force or proposed by default, newest number first, and every status with status=all; a session with adr_create alone cannot accept")
    void listAndGrants(McpSession session, Scenario scenario) {
        String creator = scenario.actorWith("adrcreate", "adr_create");
        AdrOutputs.AdrSaved proposed = session.ok("ledger_adr_save", call(creator, "project_id", scenario.projectId(),
                "title", "Proposal"), AdrOutputs.AdrSaved.class);
        ToolError notGranted = session.failed("ledger_adr_save", call(creator, "id", proposed.id(),
                "expected_version", 1, "status", "REJECTED"));
        assertThat(notGranted.code()).isEqualTo("SESSION_NOT_GRANTED");
        AdrOutputs.AdrSaved rejected = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "project_id",
                scenario.projectId(), "title", "Rejected one", "status", "REJECTED"), AdrOutputs.AdrSaved.class);

        ReadOutputs.Items<AdrOutputs.AdrRow> valid = session.readItems(session.call("ledger_adrs",
                Map.of("project", scenario.projectId())), AdrOutputs.AdrRow.class);
        assertThat(valid.items()).extracting(AdrOutputs.AdrRow::id).containsExactly(proposed.id());
        ReadOutputs.Items<AdrOutputs.AdrRow> all = session.readItems(session.call("ledger_adrs",
                Map.of("project", scenario.projectId(), "status", "all")), AdrOutputs.AdrRow.class);
        assertThat(all.items()).extracting(AdrOutputs.AdrRow::id).containsExactly(rejected.id(), proposed.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0895")
    @Test
    @DisplayName("ADR-28 / FUP-29: ledger_get returns a record with entity adr, its state and version, and its detail in adr_details; ledger_adr and adr_details give the milestones as {milestone_id, name}, the same objects as ledger_issue; ledger_search finds it with kinds=[adr]; ledger_history filters entity=adr")
    void theGeneralReadsSeeRecords(McpSession session, Scenario scenario) {
        scenario.bean(MilestoneService.class).add(scenario.projectId(), "M-ADR", null);
        AdrOutputs.AdrSaved adr = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "project_id",
                scenario.projectId(), "title", "Findable quokka decision", "links",
                List.of(Map.of("kind", "milestone", "id", "M-ADR"))), AdrOutputs.AdrSaved.class);

        JsonNode got = session.ok("ledger_get", Map.of("ids", List.of(adr.id()), "include_details", true),
                JsonNode.class);
        assertThat(got.at("/items/0/entity").asString()).isEqualTo("adr");
        assertThat(got.at("/items/0/state").asString()).isEqualTo("PROPOSED");
        assertThat(got.at("/items/0/version").asLong()).isEqualTo(1);
        assertThat(got.at("/adr_details/0/id").asString()).isEqualTo(adr.id());
        // the milestones of a record are {milestone_id, name} as on issues, specifications and tasks
        String issue = session.ok("ledger_issue_save", Calls.IssueSave.create(scenario.projectId(), "milestone shape",
                Scenario.AUTHOR), WriteOutputs.Saved.class).id();
        session.ok("ledger_batch", Map.of("operationKey", Calls.freshKey(), "default_reason", Scenario.REASON,
                "_hostAttestation", Scenario.AUTHOR, "ops", List.of(Map.of("op", "milestone", "project_id",
                        scenario.projectId(), "name", "M-ADR", "link_items", Map.of("issue", List.of(issue))))),
                JsonNode.class);
        JsonNode issueMilestone = session.ok("ledger_issue", Map.of("id", issue), JsonNode.class).at("/milestones/0");
        assertThat(issueMilestone.path("name").asString()).isEqualTo("M-ADR");
        assertThat(issueMilestone.path("milestone_id").asString()).isNotBlank();
        assertThat(got.at("/adr_details/0/milestones")).hasSize(1);
        assertThat(got.at("/adr_details/0/milestones/0")).isEqualTo(issueMilestone);
        JsonNode read = session.ok("ledger_adr", Map.of("id", adr.id()), JsonNode.class);
        assertThat(read.at("/milestones")).hasSize(1);
        assertThat(read.at("/milestones/0")).isEqualTo(issueMilestone);

        JsonNode found = session.ok("ledger_search", Map.of("project", scenario.projectId(), "kinds", List.of("adr"),
                "keywords", List.of("quokka")), JsonNode.class);
        assertThat(found.at("/items/0/id").asString()).isEqualTo(adr.id());
        assertThat(found.at("/items/0/kind").asString()).isEqualTo("adr");

        JsonNode history = session.ok("ledger_history", Map.of("project", scenario.projectId(), "entity", "adr"),
                JsonNode.class);
        assertThat(history.at("/items/0/entity_id").asString()).isEqualTo(adr.id());

        // ADR-50 / ADR-51 over MCP: link and unlink by milestone_id after rename, with positive history_id on link-only calls
        String milestoneId = issueMilestone.path("milestone_id").asString();
        scenario.bean(MilestoneService.class).update(scenario.projectId(), new ReadMilestone(milestoneId, 0L), "M-ADR-RENAMED", null);
        AdrOutputs.AdrSaved unlinked = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "id", adr.id(),
                "expected_version", 1, "links", List.of(Map.of("kind", "milestone", "id", milestoneId, "remove", true))),
                AdrOutputs.AdrSaved.class);
        assertThat(unlinked.historyId()).isPositive();
        assertThat(session.ok("ledger_adr", Map.of("id", adr.id()), JsonNode.class).at("/milestones")).isEmpty();

        AdrOutputs.AdrSaved relinked = session.ok("ledger_adr_save", call(Scenario.AUTHOR, "id", adr.id(),
                "expected_version", 1, "links", List.of(Map.of("kind", "milestone", "id", milestoneId))),
                AdrOutputs.AdrSaved.class);
        assertThat(relinked.historyId()).isPositive();
        assertThat(session.ok("ledger_adr", Map.of("id", adr.id()), JsonNode.class).at("/milestones/0/name").asString())
                .isEqualTo("M-ADR-RENAMED");

        // Invalid nested link kind and invalid status filter are rejected via @Choice validation
        ToolError badLinkKind = session.failed("ledger_adr_save", call(Scenario.AUTHOR, "id", adr.id(),
                "expected_version", 1, "links", List.of(Map.of("kind", "unknown_kind", "id", milestoneId))));
        assertThat(badLinkKind.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badLinkKind.issues()).extracting(ToolError.Issue::path).containsExactly("links[0].kind");

        ToolError badStatusFilter = session.failed("ledger_adrs", Map.of("project", scenario.projectId(),
                "status", "NOT_A_STATUS"));
        assertThat(badStatusFilter.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badStatusFilter.issues()).extracting(ToolError.Issue::path).containsExactly("status");
    }
}
