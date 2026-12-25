// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.CodeListing;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.support.ToolNames;
import org.veridger.mcp.tool.ReadOutputs.CodeRow;

/** MCW cases about what the write tools declare: names, schemas, enumerations, descriptions. */
@VeridgerKind("INT")
@McpServerTest
class WriteSchemaTest {

    private static final List<String> FIXED_LINK_KINDS = List.of("issue_task", "issue_spec", "spec_task",
            "criterion_task", "criterion_issue", "criterion_spec", "issue_rule", "test_case_milestone", "test_case_spec");

    private static SchemaView input(McpSession session, String tool) {
        return SchemaView.of(session.mapper(), session.tool(tool).inputSchema());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0578")
    @Test
    @DisplayName("E-01 / E-02 / MCW-001: tools/list holds all 23 write tools and no tool that executes SQL or searches objects")
    void listHoldsTheWriteToolsAndNoSqlTool(McpSession session) {
        List<String> names = session.tools().stream().map(Tool::name).toList();

        assertThat(names).containsAll(ToolNames.WRITE)
                .noneMatch(name -> name.startsWith("execute_sql") || name.startsWith("search_objects"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0571")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.ToolNames#write")
    @DisplayName("MCW-002: _hostAttestation is an optional string, author_id, request_id and batch_request_id are not "
            + "declared (removed, was: author_id a declared deprecated key), every object of the schema is closed")
    void attestationIsOptionalAndTheSchemaIsClosed(String tool, McpSession session) {
        SchemaView schema = input(session, tool);

        assertThat(schema.properties().get("_hostAttestation").type()).isEqualTo("string");
        assertThat(schema.required()).doesNotContain("_hostAttestation");
        assertThat(schema.properties()).doesNotContainKeys("author_id", "request_id", "batch_request_id");
        assertThat(schema.closed()).isTrue();
        assertThat(schema.objects()).allMatch(SchemaView::closed);
    }

    static Stream<String> keyedWriteTools() {
        return ToolNames.write().filter(tool -> !"ledger_whoami".equals(tool) && !"ledger_rule_drafts".equals(tool));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0570")
    @ParameterizedTest(name = "{0}")
    @MethodSource("keyedWriteTools")
    @DisplayName("MCW-002: the twenty-one keyed write tools declare operationKey as a required string, 1..128 characters (ledger_batch: "
            + "one key for the whole batch, the operations carry none; the others: the server never makes a key up)")
    void everyKeyedWriteToolRequiresAnOperationKey(String tool, McpSession session) {
        SchemaView schema = input(session, tool);
        SchemaView key = schema.properties().get("operationKey");

        assertThat(key).as("operationKey of %s", tool).isNotNull();
        assertThat(key.type()).isEqualTo("string");
        assertThat(schema.required()).contains("operationKey");
        assertThat(key.description()).startsWith("Required.").contains("1..128 characters");
        if ("ledger_batch".equals(tool)) {
            assertThat(key.description()).contains("whole batch").contains("carry no key of their own");
        } else {
            assertThat(key.description()).contains("never makes a key up");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0574")
    @Test
    @DisplayName("MCW-002: ledger_whoami can scope the reported grants and supports the shared response options")
    void whoamiDeclaresAttestationAndResponseOptions(McpSession session) {
        SchemaView schema = input(session, "ledger_whoami");

        assertThat(schema.propertyNames()).containsExactlyInAnyOrder("_hostAttestation", "project", "fields",
                "structured_only");
        assertThat(schema.required()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0580")
    @Test
    @DisplayName("MCW-002 / MCW-PRN-01: no object of a write schema is a map of free keys: since the batch binds the fields "
            + "of a save as the same record as ledger_save, the fields of a batch operation list their keys too")
    void noObjectIsAMapOfFreeKeys(McpSession session) {
        Map<String, SchemaView> inputs = session.inputs();
        List<String> withOpenObject = ToolNames.WRITE.stream()
                .filter(tool -> inputs.get(tool).nodes().anyMatch(node -> "object".equals(node.type())
                        && node.properties().isEmpty()))
                .toList();

        assertThat(withOpenObject).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0576")
    @Test
    void milestoneLinksDeclareTheThreeSupportedRecordKinds(McpSession session) {
        var batch = input(session, "ledger_batch");
        var milestones = batch.nodes()
                .filter(node -> node.properties().containsKey("link_items")).findFirst().orElseThrow();
        for (String field : List.of("link_items", "unlink_items")) {
            var items = milestones.properties().get(field);
            if (items.ref() != null) {
                items = batch.defs().get(items.ref().substring("#/$defs/".length()));
            }
            assertThat(items.closed()).isTrue();
            assertThat(items.propertyNames()).containsExactly("issue", "spec", "task");
            assertThat(items.properties().values()).allSatisfy(ids -> {
                assertThat(ids.type()).isEqualTo("array");
                assertThat(Objects.requireNonNull(ids.items()).type()).isEqualTo("string");
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0573")
    @Test
    @DisplayName("MCW-014: ledger_transition offers the author-channel states only, ledger_review all of them")
    void transitionOffersNoVerificationState(McpSession session) {
        List<String> author = input(session, "ledger_transition").properties().get("to").allowed();
        List<String> reviewer = input(session, "ledger_review").properties().get("to").allowed();

        assertThat(author).contains("OPEN", "RESOLVED", "PLANNED", "ACTIVE", "COMPLETED")
                .doesNotContain("VERIFIED", "MET", "NOT_MET");
        assertThat(reviewer).contains("VERIFIED", "MET", "NOT_MET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0579")
    @Test
    @DisplayName("E-16 / MCW-014: sending VERIFIED to ledger_transition is VALIDATION_FAILED naming the allowed states")
    void transitionRefusesVerified(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();
        List<String> allowed = input(session, "ledger_transition").properties().get("to").allowed();

        ToolError error = session.failed("ledger_transition",
                Calls.Transition.of("issue", seed.resolved(), 2, "VERIFIED", seed.actors().reviewer()));

        assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.issues()).containsExactly(new ToolError.Issue("to", "unknown value VERIFIED", allowed));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9937")
    @Test
    @DisplayName("MCW-016: the enumerations of entity, target_entity, deliverable kind, check_result and link kind")
    void enumerationsOfTheClosedSets(McpSession session, Scenario scenario) {
        String reader = scenario.actorWith("reader", "read");
        List<String> activeRelationKinds = CodeListing.codes(CodeListing.active(session, reader, "RELATION_KIND"));
        List<String> activeDeliverableKinds = CodeListing.codes(CodeListing.active(session, reader, "DELIVERABLE_KIND"));

        assertThat(input(session, "ledger_transition").properties().get("entity").allowed())
                .containsExactly("issue", "spec", "task", "criterion");
        assertThat(input(session, "ledger_review").properties().get("entity").allowed())
                .containsExactly("issue", "spec", "task", "criterion");
        assertThat(input(session, "ledger_record_deliverable").properties().get("target_entity").allowed())
                .containsExactly("issue", "spec", "task");
        assertThat(input(session, "ledger_record_deliverable").properties().get("kind").allowed())
                .isEqualTo(activeDeliverableKinds);
        assertThat(input(session, "ledger_record_deliverable").properties().get("check_result").allowed())
                .containsExactly("passed", "failed", "cancelled");
        assertThat(input(session, "ledger_link").properties().get("kind").allowed())
                .containsExactlyElementsOf(java.util.stream.Stream.concat(FIXED_LINK_KINDS.stream(),
                        activeRelationKinds.stream()).toList());
        List<String> activeTestCaseKinds = CodeListing.codes(CodeListing.active(session, reader, "TEST_CASE_KIND"));
        assertThat(activeTestCaseKinds).hasSize(8)
                .containsExactly("UNIT", "INT", "E2E", "SEC", "UI", "CLI", "MIG", "MANUAL");
        assertThat(input(session, "ledger_test_case_save").properties().get("kind").allowed())
                .isEqualTo(activeTestCaseKinds);
        assertThat(input(session, "ledger_test_case_save").properties().get("priority").allowed())
                .containsExactly("", "P1", "P2", "P3");
        assertThat(input(session, "ledger_test_case_save").properties().get("state").allowed())
                .containsExactly("ACTIVE", "RETIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9938")
    @Test
    @DisplayName("MCW-016: the kind of a batch operation is the kind of that operation: the active TEST_CASE_KIND codes "
            + "fill the kind of test_case_save only, link and record_deliverable have the kinds of their tools, and the kind of "
            + "test_scope has no enumeration")
    void theKindOfABatchOperationBelongsToThatOperation(McpSession session, Scenario scenario) {
        SchemaView batch = input(session, "ledger_batch");
        List<CodeRow> testCaseKinds = CodeListing.active(session, scenario.actorWith("reader", "read"), "TEST_CASE_KIND");

        SchemaView testCaseKind = opProperty(batch, "test_case_save", "kind");
        assertThat(testCaseKind.allowed()).isEqualTo(CodeListing.codes(testCaseKinds));
        assertThat(testCaseKind.description()).contains(testCaseKinds.stream().map(CodeListing::line)
                .toArray(String[]::new));
        Map<String, List<String>> kinds = Map.of(
                "link", input(session, "ledger_link").properties().get("kind").allowed(),
                "record_deliverable", input(session, "ledger_record_deliverable").properties().get("kind").allowed(),
                "test_scope", List.of());
        for (String op : kinds.keySet()) {
            SchemaView kind = opProperty(batch, op, "kind");
            assertThat(kind.allowed()).as("enumeration of the kind of %s", op).isEqualTo(kinds.get(op));
            assertThat(String.valueOf(kind.description())).as("description of the kind of %s", op)
                    .doesNotContain(testCaseKinds.stream().map(CodeListing::line).toArray(String[]::new));
        }
        // the closed sets of test_case_save stay its own as well
        assertThat(opProperty(batch, "test_case_save", "priority").allowed()).containsExactly("", "P1", "P2", "P3");
        assertThat(opProperty(batch, "test_case_save", "state").allowed()).containsExactly("ACTIVE", "RETIRED");
    }

    /** The property of the batch operation {@code op}, wherever the schema keeps the variant (inline, $ref or allOf). */
    static SchemaView opProperty(SchemaView batch, String op, String property) {
        SchemaView ops = deref(batch, Objects.requireNonNull(deref(batch, batch.properties().get("ops")).items()));
        List<SchemaView> parts = ops.anyOf().stream()
                .map(branch -> parts(batch, branch))
                .filter(branchParts -> branchParts.stream().anyMatch(part -> part.properties().containsKey("op")
                        && (op.equals(part.properties().get("op").constant())
                                || List.of(op).equals(part.properties().get("op").allowed()))))
                .findFirst().orElseThrow(() -> new AssertionError("no variant op=" + op));
        return parts.stream().map(part -> part.properties().get(property)).filter(java.util.Objects::nonNull)
                .map(found -> deref(batch, found))
                .findFirst().orElseThrow(() -> new AssertionError("op=" + op + " has no " + property));
    }

    private static List<SchemaView> parts(SchemaView root, SchemaView branch) {
        List<SchemaView> parts = new java.util.ArrayList<>(List.of(branch, deref(root, branch)));
        branch.allOf().forEach(part -> parts.add(deref(root, part)));
        return parts;
    }

    private static SchemaView deref(SchemaView root, SchemaView node) {
        return node.ref() == null ? node : root.defs().get(node.ref().substring("#/$defs/".length()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9939")
    @Test
    @DisplayName("MCW-DIR-01: ledger_link says which relation kinds are directed: its description, the descriptions of a and b, and the line of every relation kind in the list of kinds (GIVEN: a is the subject; otherwise no direction)")
    void linkStatesWhichKindsAreDirected(McpSession session, Scenario scenario) {
        String description = session.tool("ledger_link").description();
        SchemaView properties = input(session, "ledger_link");
        String kinds = properties.properties().get("kind").description();

        assertThat(description).contains("Directed").contains("caused_by: a caused by b")
                .contains("blocks: a blocks b").contains("order-sensitive")
                .contains("undirected").contains("ledger_batch(op=milestone)");
        assertThat(properties.properties().get("a").description()).contains("subject").contains("caused_by")
                .contains("blocks");
        assertThat(properties.properties().get("b").description()).contains("object");
        for (CodeRow row : CodeListing.active(session, scenario.actorWith("reader", "read"), "RELATION_KIND")) {
            boolean directed = "caused_by".equals(row.code()) || "blocks".equals(row.code());
            assertThat(kinds).as(row.code()).contains(row.code() + " ").contains(CodeListing.line(row));
            assertThat(CodeListing.line(row)).as(row.code())
                    .endsWith(directed ? "[directed: a->b]" : "[undirected]");
        }
        // the eight fixed kinds are no relation kind and carry no direction
        assertThat(kinds).doesNotContain("issue_task [").doesNotContain("criterion_task [");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0575")
    @Test
    void milestoneAssociationIsDiscoverableFromTheCreationTools(McpSession session) {
        assertThat(List.of("ledger_issue_save", "ledger_spec_save", "ledger_task_save", "ledger_criterion_save"))
                .allSatisfy(tool -> assertThat(session.tool(tool).description()).as(tool)
                        .contains("ledger_projects(include_milestones=true)", "milestone"));
        assertThat(session.tool("ledger_batch").description()).contains("op=milestone", "link/unlink existing records");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0582")
    @Test
    @DisplayName("MCW-017: the description of ledger_review states domain-neutral review rules: automated checks are "
            + "optional metadata, the reviewer inspects the actual deliverable, and rework goes to resolved_by / completed_by")
    void reviewDescriptionStatesTheReviewRules(McpSession session) {
        String description = session.tool("ledger_review").description();

        assertThat(description).contains("optional metadata").contains("actual deliverables")
                .contains("resolved_by of ledger_issue").contains("completed_by of ledger_spec or ledger_task")
                .contains("project verify", "a RESOLVED issue goes back to OPEN",
                        "a COMPLETED specification, task or criterion goes back to ACTIVE",
                        "ledger_transition");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9940")
    @Test
    @DisplayName("MCW-023: flat ledger_issue_save and batch SaveFields carry active ISSUE_CATEGORY and ISSUE_SEVERITY codes "
            + "as enumeration and description, and no write tool takes a raw query parameter")
    void saveParametersAndBatchFieldsCarryTheActiveCodes(McpSession session, Scenario scenario) {
        String reader = scenario.actorWith("reader", "read");
        Map<String, SchemaView> inputs = session.inputs();
        SchemaView issueSave = inputs.get("ledger_issue_save");
        List<CodeRow> categories = CodeListing.active(session, reader, "ISSUE_CATEGORY");
        List<CodeRow> severities = CodeListing.active(session, reader, "ISSUE_SEVERITY");

        assertThat(ToolNames.WRITE).allSatisfy(tool ->
                assertThat(inputs.get(tool).propertyNames()).doesNotContain("query", "sql"));
        assertThat(issueSave.at("category").orElseThrow().allowed()).isEqualTo(CodeListing.codes(categories))
                .containsExactly("ARC");
        assertThat(issueSave.at("severity").orElseThrow().allowed()).isEqualTo(CodeListing.codes(severities))
                .doesNotContain("UNRATED");
        assertThat(issueSave.at("category").orElseThrow().description())
                .contains(categories.stream().map(CodeListing::line).toArray(String[]::new));
        assertThat(issueSave.at("severity").orElseThrow().description())
                .contains(severities.stream().map(CodeListing::line).toArray(String[]::new));
    }
}
