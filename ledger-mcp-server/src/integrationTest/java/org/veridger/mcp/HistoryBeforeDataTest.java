// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.WriteOutputs.Saved;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** The {@code before_data} of {@code ledger_history} through the MCP tools: its keys are snake_case. */
@VeridgerKind("INT")
@McpServerTest
class HistoryBeforeDataTest {

    /** The part of a history row this case looks at, with the keys of before_data as they are on the wire. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Row(long id, String op, @Nullable Map<String, @Nullable Object> beforeData) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0518")
    @Test
    @DisplayName("MCR-H13: the before_data of an EDIT row has snake_case keys and holds the row before the edit; "
            + "the CREATE row has none")
    void beforeDataIsWrittenWithTheKeysOfTheContract(McpSession session, Scenario scenario) {
        Saved created = session.ok("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "first title", Scenario.AUTHOR), Saved.class);
        session.ok("ledger_issue_save",
                Calls.IssueSave.editTitle(created.id(), created.version(), "second title", Scenario.AUTHOR),
                Saved.class);

        CallToolResult result = session.call("ledger_history", new Calls.History(scenario.projectId(), true, null));
        List<Row> rows = session.readItems(result, Row.class).items();

        assertThat(rows).extracting(Row::op).containsExactly("CREATE", "EDIT");
        assertThat(rows.getFirst().beforeData()).isNull();
        Map<String, @Nullable Object> before = Objects.requireNonNull(rows.getLast().beforeData());
        assertThat(before).containsEntry("id", created.id()).containsEntry("project_id", scenario.projectId())
                .containsEntry("title", "first title").containsEntry("category", "ARC").containsEntry("severity", "P2")
                .containsEntry("status", "OPEN").containsEntry("symptom", "symptom of first title")
                .containsEntry("root_cause", "cause of first title").containsEntry("case_seq", 0)
                .containsEntry("version", 1).containsEntry("created_by", Scenario.AUTHOR);
        assertThat(before.get("merged_into")).isNull();
        assertThat(before.get("owner_actor_id")).isNull();
        assertThat(session.mapper().convertValue(before.get("created_at"), Instant.class)).isNotNull();
        assertThat(session.mapper().convertValue(before.get("updated_at"), Instant.class)).isNotNull();
        // the camelCase names of the same fields are not on the wire
        assertThat(before).doesNotContainKeys("projectId", "rootCause", "caseSeq", "createdBy");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9657")
    @Test
    @DisplayName("a history call without at_from is answered with the start of the last seven days, also with a selection of fields; one for a single record has no period")
    void theAppliedPeriodIsInTheAnswer(McpSession session, Scenario scenario) {
        Saved created = session.ok("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "a title", Scenario.AUTHOR), Saved.class);

        Instant asked = Instant.now().truncatedTo(ChronoUnit.MICROS);
        JsonNode listed = session.ok("ledger_history", Map.of("project", scenario.projectId(), "fields", List.of("items.id")),
                JsonNode.class);
        Instant from = Instant.parse(listed.at("/at_from").asString());
        assertThat(from.plus(Duration.ofDays(7))).isBetween(asked, Instant.now());
        JsonNode later = session.ok("ledger_history", Map.of("project", scenario.projectId(), "at_to",
                from.plus(Duration.ofDays(5)).toString()), JsonNode.class);
        assertThat(Instant.parse(later.at("/at_from").asString())).isEqualTo(from.minus(Duration.ofDays(2)));
        assertThat(Instant.parse(later.at("/at_to").asString())).isEqualTo(from.plus(Duration.ofDays(5)));

        JsonNode ofRecord = session.ok("ledger_history", Map.of("entity_id", created.id()), JsonNode.class);
        assertThat(ofRecord.at("/items")).hasSize(1);
        assertThat(ofRecord.has("at_from")).isFalse();
    }

    /** The part of a history row this case looks at: the changes as the wire shows them, field to [before, after]. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ChangeRow(String op, Map<String, List<String>> changes) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0517")
    @Test
    @DisplayName("MCR-H14: the changes of a history row are written with the snake_case field names and as "
            + "[before, after] pairs")
    void changesAreWrittenWithTheKeysOfTheContract(McpSession session, Scenario scenario) {
        Saved created = session.ok("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "first title", Scenario.AUTHOR), Saved.class);
        Calls.IssueSave edit = new Calls.IssueSave(null, "second title", null, null, null, "second cause", null,
                created.id(), created.version(), Scenario.REASON, Calls.freshKey(), Scenario.AUTHOR);
        session.ok("ledger_issue_save", edit, Saved.class);

        CallToolResult result = session.call("ledger_history", new Calls.History(scenario.projectId(), false, null));
        List<ChangeRow> rows = session.readItems(result, ChangeRow.class).items();

        assertThat(rows).extracting(ChangeRow::op).containsExactly("CREATE", "EDIT");
        assertThat(rows.getFirst().changes()).containsKeys("title", "root_cause", "project_id")
                .doesNotContainKeys("rootCause", "projectId");
        assertThat(rows.getLast().changes()).containsOnlyKeys("title", "root_cause");
        assertThat(rows.getLast().changes().get("title")).containsExactly("first title", "second title");
        assertThat(rows.getLast().changes().get("root_cause")).containsExactly("cause of first title",
                "second cause");
    }
}
