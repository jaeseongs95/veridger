// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.veridger.application.read.CatalogService;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.mcp.error.ApiResult;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests verifying MCP response and tool-description token optimizations:
 * {@code ApiResult}/{@code ToolError} null/empty omission, project-grouped {@code ledger_whoami} grants,
 * batch top-level author/login hoisting, {@code ProjectRow} duplicate title omission, and message bundle budgets.
 */
class McpTokenOptimizationTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    @DisplayName("ApiResult and ToolError omit null and empty auxiliary fields while round-tripping cleanly")
    void apiResultAndToolErrorOmitNullAndEmptyAuxiliaryFields() {
        JsonNode okNode = MAPPER.valueToTree(ApiResult.ok(Map.of("id", "P-I-0001")));
        assertThat(okNode.has("schemaVersion")).isTrue();
        assertThat(okNode.has("ok")).isTrue();
        assertThat(okNode.has("data")).isTrue();
        assertThat(okNode.has("error")).isFalse();

        ToolError minimalError = new ToolError("NOT_FOUND", "missing", Map.of(), List.of());
        JsonNode errNode = MAPPER.valueToTree(ApiResult.failed(minimalError));
        assertThat(errNode.has("data")).isFalse();
        assertThat(errNode.path("error").has("details")).isFalse();
        assertThat(errNode.path("error").has("issues")).isFalse();

        ToolError detailedError = new ToolError("VALIDATION_FAILED", "bad input",
                Map.of("op", List.of("save")),
                List.of(new ToolError.Issue("title", "required", List.of()),
                        new ToolError.Issue("status", "unknown", List.of("OPEN", "RESOLVED"))));
        JsonNode detailedNode = MAPPER.valueToTree(ApiResult.failed(detailedError));
        assertThat(detailedNode.path("error").path("details").has("op")).isTrue();
        assertThat(detailedNode.path("error").path("issues").get(0).has("allowed")).isFalse();
        assertThat(detailedNode.path("error").path("issues").get(1).path("allowed").size()).isEqualTo(2);

        // Deserializing omitted collections does not throw NPE
        ToolError roundTripped = MAPPER.readValue("{\"code\":\"NOT_FOUND\",\"message\":\"missing\"}", ToolError.class);
        assertThat(roundTripped.details()).isEmpty();
        assertThat(roundTripped.issues()).isEmpty();
        ToolError.Issue issueRoundTrip = MAPPER.readValue("{\"path\":\"p\",\"reason\":\"r\"}", ToolError.Issue.class);
        assertThat(issueRoundTrip.allowed()).isEmpty();
    }

    @Test
    @DisplayName("Whoami groups grants by project and emits expiring map only for scopes with a finite expiry")
    void whoamiGroupsGrantsByProjectAndOmitsNullExpiries() {
        Instant exp = Instant.parse("2026-12-31T00:00:00Z");
        WhoamiService.Whoami service = new WhoamiService.Whoami("gemini:session-1", true, false, "ledger_author",
                List.of(
                        new WhoamiService.GrantView("PROJ_A", "issue_create", null),
                        new WhoamiService.GrantView("PROJ_A", "issue_update", null),
                        new WhoamiService.GrantView("PROJ_A", "spec_create", null),
                        new WhoamiService.GrantView("PROJ_A", "spec_update", null),
                        new WhoamiService.GrantView("PROJ_A", "task_create", null),
                        new WhoamiService.GrantView("PROJ_A", "task_update", null),
                        new WhoamiService.GrantView("PROJ_B", "verify", exp),
                        new WhoamiService.GrantView("PROJ_B", "deliverable_create", null)));

        WriteOutputs.Whoami out = WriteOutputs.of(service);
        String json = MAPPER.writeValueAsString(ApiResult.ok(out));
        JsonNode data = MAPPER.readTree(json).path("data");

        assertThat(out.grants()).hasSize(2);
        assertThat(out.grants().get(0)).isEqualTo(new WriteOutputs.ProjectGrant("PROJ_A",
                List.of("issue_create", "issue_update", "spec_create", "spec_update", "task_create", "task_update"),
                Map.of()));
        assertThat(out.grants().get(1)).isEqualTo(new WriteOutputs.ProjectGrant("PROJ_B",
                List.of("verify", "deliverable_create"), Map.of("verify", exp)));
        assertThat(data.path("grants").get(0).has("expiring")).isFalse();
        assertThat(data.path("grants").get(1).path("expiring").path("verify").asString())
                .isEqualTo("2026-12-31T00:00:00Z");
        assertThat(json).doesNotContain("expires_at").doesNotContain("\"error\"");
        assertThat(json.length()).isLessThan(420);

        WriteOutputs.ProjectGrant roundTripped = MAPPER.readValue("{\"project\":\"P\",\"scopes\":[\"issue\"]}",
                WriteOutputs.ProjectGrant.class);
        assertThat(roundTripped.expiring()).isEmpty();

        // Defensive deduplication: permanent (null expiry) overrides finite expiry, and finite merges keep latest
        Instant earlier = Instant.parse("2026-12-01T00:00:00Z");
        Instant later = Instant.parse("2026-12-31T00:00:00Z");
        WriteOutputs.Whoami merged = WriteOutputs.of(new WhoamiService.Whoami("gemini:s2", true, false, "ledger_author",
                List.of(
                        new WhoamiService.GrantView("P", "issue_create", earlier),
                        new WhoamiService.GrantView("P", "issue_create", null),
                        new WhoamiService.GrantView("P", "issue_create", later),
                        new WhoamiService.GrantView("P", "task_create", earlier),
                        new WhoamiService.GrantView("P", "task_create", later),
                        new WhoamiService.GrantView("P", "task_create", earlier))));
        assertThat(merged.grants()).containsExactly(
                new WriteOutputs.ProjectGrant("P", List.of("issue_create", "task_create"), Map.of("task_create", later)));
    }

    @Test
    @DisplayName("Batched hoists shared author and login to top level and omits repeated status/author/login on items")
    void batchedHoistsSharedMetadataAndCompactsItems() {
        BatchResult mixed = new BatchResult(WriteStatus.COMMITTED, 7, List.of(
                new WriteResult.SaveResult(WriteStatus.COMMITTED, "issue", "P-I-0001", 1L, 10L, "gemini:s1", "ledger_author"),
                new WriteResult.TransitionResult(WriteStatus.COMMITTED, "issue", "P-I-0001", "OPEN", "RESOLVED", 2L, 11L, "gemini:s1", "ledger_author", null),
                new WriteResult.RecordDeliverableResult(WriteStatus.COMMITTED, "issue", "P-I-0001", 99L, "OPEN", "gemini:s1", 2L, 12L, null, "gemini:s1", "ledger_author"),
                new WriteResult.RecordCaseResult(WriteStatus.COMMITTED, "issue_case", "P-I-0001|1", 1L, "P-I-0001", 13L, "gemini:s1", "ledger_author"),
                new WriteResult.LinkResult(WriteStatus.COMMITTED, "issue_task", "P-I-0001|P-T-0001", false, 14L, "gemini:s1", "ledger_author"),
                new WriteResult.CorrectResult(WriteStatus.COMMITTED, 10L, 15L, "gemini:s1", "ledger_author"),
                new WriteResult.MilestoneResult("P", "m-uuid", "14.0.0", true, 3L, 1, 0, "gemini:s1", "reason")));

        JsonNode data = MAPPER.valueToTree(WriteOutputs.of(mixed));
        assertThat(data.path("status").asString()).isEqualTo("COMMITTED");
        assertThat(data.path("count").asInt()).isEqualTo(7);
        assertThat(data.path("author").asString()).isEqualTo("gemini:s1");
        assertThat(data.path("login").asString()).isEqualTo("ledger_author");
        for (int i = 0; i < 6; i++) {
            JsonNode item = data.path("results").get(i);
            assertThat(item.has("status")).as("item %d omits status", i).isFalse();
            assertThat(item.has("author")).as("item %d omits author", i).isFalse();
            assertThat(item.has("login")).as("item %d omits login", i).isFalse();
        }
        assertThat(data.path("results").get(2).has("transition_history_id")).isFalse();
        assertThat(data.path("results").get(6).path("sort_order").asLong()).isEqualTo(3L);

        // Milestone-only batch hoists author and omits null login
        BatchResult milestoneOnly = new BatchResult(WriteStatus.COMMITTED, 1, List.of(
                new WriteResult.MilestoneResult("P", "m-uuid", "14.0.0", false, null, 1, 0, "gemini:s1", "reason")));
        JsonNode msData = MAPPER.valueToTree(WriteOutputs.of(milestoneOnly));
        assertThat(msData.path("author").asString()).isEqualTo("gemini:s1");
        assertThat(msData.has("login")).isFalse();
        // an answer stored before the sort order was answered (replayed after the upgrade) has none
        assertThat(msData.path("results").get(0).has("sort_order")).isFalse();

        // Mixed batch starting with MilestoneResult (null login) followed by LinkResult hoists author from first and login from second
        BatchResult milestoneThenLink = new BatchResult(WriteStatus.COMMITTED, 2, List.of(
                new WriteResult.MilestoneResult("P", "m-uuid", "14.0.0", false, null, 1, 0, "gemini:s1", "reason"),
                new WriteResult.LinkResult(WriteStatus.COMMITTED, "task", "P-T-0001", false, 21L, "gemini:s1",
                        "ledger_author")));
        JsonNode mixedData = MAPPER.valueToTree(WriteOutputs.of(milestoneThenLink));
        assertThat(mixedData.path("author").asString()).isEqualTo("gemini:s1");
        assertThat(mixedData.path("login").asString()).isEqualTo("ledger_author");

        // Link-first batch hoists both author and login from LinkResult
        BatchResult linkFirst = new BatchResult(WriteStatus.COMMITTED, 1, List.of(
                new WriteResult.LinkResult(WriteStatus.COMMITTED, "task", "P-T-0001", true, 22L, "gemini:s2",
                        "ledger_author")));
        JsonNode linkFirstData = MAPPER.valueToTree(WriteOutputs.of(linkFirst));
        assertThat(linkFirstData.path("author").asString()).isEqualTo("gemini:s2");
        assertThat(linkFirstData.path("login").asString()).isEqualTo("ledger_author");
        assertThat(linkFirstData.path("results").get(0).has("author")).isFalse();
        assertThat(linkFirstData.path("results").get(0).has("login")).isFalse();

        // Standalone write keeps status/author/login while omitting null optional fields
        JsonNode standalone = MAPPER.valueToTree(WriteOutputs.deliverableRecorded(
                new WriteResult.RecordDeliverableResult(WriteStatus.COMMITTED, "task", "P-T-0001", 1L, "ACTIVE",
                        "gemini:s1", 2L, 20L, null, "gemini:s1", "ledger_author")));
        assertThat(standalone.path("status").asString()).isEqualTo("COMMITTED");
        assertThat(standalone.path("author").asString()).isEqualTo("gemini:s1");
        assertThat(standalone.path("login").asString()).isEqualTo("ledger_author");
        assertThat(standalone.has("transition_history_id")).isFalse();
    }

    @Test
    @DisplayName("ReadOutputs and AttachmentOutputs omit nulls, empty not_found, and duplicate ProjectRow title while preserving empty detail arrays and zero counts")
    void readAndAttachmentOutputsCompactNullsWhilePreservingSemantics() {
        JsonNode page = MAPPER.valueToTree(new ReadOutputs.Items<>(List.of("a"), false, null));
        assertThat(page.has("next_cursor")).isFalse();
        assertThat(page.path("truncated").asBoolean()).isFalse();

        JsonNode gotEmptyNotFound = MAPPER.valueToTree(new ReadOutputs.Got(
                List.of(new ReadOutputs.GotItem("issue", "P-I-0001", "OPEN", 1L, "P", null)),
                List.of(), null, null, null, null, null));
        assertThat(gotEmptyNotFound.has("not_found")).isFalse();
        assertThat(gotEmptyNotFound.path("items").get(0).has("merged_into")).isFalse();
        ReadOutputs.Got deserializedGot = MAPPER.readValue("{}", ReadOutputs.Got.class);
        assertThat(deserializedGot.items()).isEmpty();
        assertThat(deserializedGot.notFound()).isEmpty();

        ReadOutputs.Items<?> deserializedItems = MAPPER.readValue("{\"truncated\":false}", ReadOutputs.Items.class);
        assertThat(deserializedItems.items()).isEmpty();

        WriteOutputs.Batched deserializedBatched = MAPPER.readValue("{\"status\":\"COMMITTED\",\"count\":0}",
                WriteOutputs.Batched.class);
        assertThat(deserializedBatched.results()).isEmpty();

        WriteOutputs.ProjectGrant deserializedGrant = MAPPER.readValue("{\"project\":\"P\"}",
                WriteOutputs.ProjectGrant.class);
        assertThat(deserializedGrant.scopes()).isEmpty();
        assertThat(deserializedGrant.expiring()).isEmpty();

        WriteOutputs.Whoami deserializedWhoami = MAPPER.readValue(
                "{\"session_user\":\"u\",\"author\":\"a:1\",\"author_format_ok\":true,\"can_verify_login\":false}",
                WriteOutputs.Whoami.class);
        assertThat(deserializedWhoami.grants()).isEmpty();

        JsonNode sameTitle = MAPPER.valueToTree(ReadOutputs.projectRow(
                new CatalogService.ProjectView("P", "P", "Veridger", "Veridger", 1L), null));
        assertThat(sameTitle.path("display_name").asString()).isEqualTo("Veridger");
        assertThat(sameTitle.has("title")).isFalse();
        assertThat(sameTitle.has("milestones")).isFalse();

        JsonNode distinctTitle = MAPPER.valueToTree(ReadOutputs.projectRow(
                new CatalogService.ProjectView("P", "P", "Project description", "Sennard", 1L),
                List.of(new CatalogService.MilestoneView("m-1", "14.0.0", 1L, "desc", "ACTIVE", 0, 0, 0, 0, 0, 0, 0, 0, 0,
                        0, 0))));
        assertThat(distinctTitle.path("display_name").asString()).isEqualTo("Sennard");
        assertThat(distinctTitle.path("title").asString()).isEqualTo("Project description");
        assertThat(distinctTitle.path("milestones").get(0).path("open_issues").asLong()).isZero();
        assertThat(distinctTitle.path("milestones").get(0).path("total_issues").asLong()).isZero();
        assertThat(distinctTitle.path("milestones").get(0).path("milestone_id").asString()).isEqualTo("m-1");
        assertThat(distinctTitle.path("milestones").get(0).path("sort_order").asLong()).isEqualTo(1L);

        JsonNode begun = MAPPER.valueToTree(new AttachmentOutputs.Begun(
                "att-1", List.of(), 262144L, Instant.parse("2026-12-04T00:00:00Z"), null));
        assertThat(begun.has("transferUrl")).isFalse();
    }

    @Test
    @DisplayName("Shared parameter descriptions stay concise and server instructions map tool relationships")
    void sharedParameterBudgetsAndToolRelationshipMap() throws IOException {
        ResourceBundle en;
        try (InputStream stream = McpTokenOptimizationTest.class.getResourceAsStream("/messages/mcp.properties")) {
            en = new PropertyResourceBundle(Objects.requireNonNull(stream));
        }
        assertThat(en.getString("param.result_fields").length()).isLessThanOrEqualTo(160);
        assertThat(en.getString("param.host_attestation").length()).isLessThanOrEqualTo(120);
        assertThat(en.getString("param.structured_only").length()).isLessThanOrEqualTo(80);
        assertThat(en.getString("param.operation_key").length()).isLessThanOrEqualTo(240);
        assertThat(en.getString("param.milestone").length()).isLessThanOrEqualTo(210);
        assertThat(en.getString("param.project").length()).isLessThanOrEqualTo(185);

        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        String instructions = Objects.requireNonNull(yaml.getObject())
                .getProperty("spring.ai.mcp.server.instructions");
        assertThat(instructions).contains("Tool map:", "ledger_whoami", "ledger_projects(include_milestones=true)",
                "ledger_codes", "ledger_search", "ledger_get", "ledger_batch", "ledger_review",
                "artifact_begin", "artifact_finish", "artifact_status", "artifact_read");
    }
}
