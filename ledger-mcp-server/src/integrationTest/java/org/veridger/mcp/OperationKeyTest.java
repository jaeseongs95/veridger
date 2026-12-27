// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.BatchResults;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Calls.Fields;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.WriteCase;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.ContractVectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OPK cases of the MCP tools (section 44 of the test cases) that a tool can get wrong on its own: it hands the
 * {@code operationKey} of the call to its write, so a call sent again is the stored answer; the operations of a batch carry no
 * key; the history shows the key; the contract vectors that the hook and the server share name the tools with a key. What the
 * key means (its length, other content under it, the author it belongs to) is tested where it is made, in the write services,
 * and that every tool declares it as the vectors say in {@link EveryToolTest}.
 */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class OperationKeyTest {

    private static final String KEY = "operationKey";
    private static final String UNKNOWN_ARGUMENT = "is not a known argument";

    /** A text of 128 characters, the most that a key may have, that no other test uses as a key. */
    private static String longestKey() {
        return (UUID.randomUUID() + "x".repeat(128)).substring(0, 128);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0831")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#all")
    @DisplayName("OPK-002 / MCW-012: the answer of each write tool is an ApiResult.v1 that fits its output schema, with the same "
            + "content as text, and the same call sent again under its operationKey of 128 characters answers as the first did and "
            + "writes nothing more: no history row, no receipt")
    void aCallSentAgainUnderItsKeyIsWrittenOnce(WriteCase write, McpSession session, ApplicationContext context) {
        Scenario scenario = Scenario.withOwnActors(context);
        Seed seed = Seed.onDemand(session, scenario);
        String key = longestKey();
        Args call = write.hasOperationKey() ? write.call(session, seed).with(KEY, key) : write.call(session, seed);

        CallToolResult first = session.call(write.tool(), call);
        Object answer = session.read(first, write.output());
        int rows = Ledger.history(session, seed.project()).size();
        long receipts = Ledger.receiptsOf(scenario, write.actor(seed));
        CallToolResult again = session.call(write.tool(), call);

        assertThat(McpJsonDefaults.getSchemaValidator().validate(session.tool(write.tool()).outputSchema(),
                first.structuredContent()).errorMessage()).isNull();
        JsonNode text = session.mapper().readTree(McpSession.text(first)).path("data");
        assertThat(session.mapper().treeToValue(text, write.output())).as("the text of the answer").isEqualTo(answer);
        assertThat(again.structuredContent()).as("the answer to the call sent again").isEqualTo(first.structuredContent());
        assertThat(Ledger.history(session, seed.project())).as("history rows").hasSize(rows);
        assertThat(Ledger.receiptsOf(scenario, write.actor(seed))).as("receipts").isEqualTo(receipts);
        assertThat(Ledger.writes(scenario, key)).isEqualTo(write.hasOperationKey() ? 1 : 0);
    }

    /** An operation of a batch and a key that the operation must not carry. */
    private record OpWithKey(String op, Object operation, @Nullable String key) {

        @Override
        public String toString() {
            return op + " with " + key;
        }
    }

    static Stream<OpWithKey> operationsWithAKey() {
        return Stream.of(
                new OpWithKey("save", Calls.Op.save("issue", Fields.issue("p", "t")), null),
                new OpWithKey("transition", Calls.Op.transition("issue", "I-1", 1, "DISPUTED"), null),
                new OpWithKey("record_deliverable", Calls.Op.recordDeliverable("I-1", "rev-1"), null),
                new OpWithKey("record_case", Calls.Op.recordCase("I-1", "seen"), null),
                new OpWithKey("link", Calls.Op.link("issue_task", "I-1", "T-1"), null),
                new OpWithKey("correct", Calls.Op.correct(1), null),
                new OpWithKey("milestone", Args.of().with("op", "milestone").with("project_id", "p")
                        .with("name", "M1").with("reason", Scenario.REASON), null),
                new OpWithKey("record_verification", Args.of().with("op", "record_verification")
                        .with("project_id", "p")
                        .with("targets", List.of(java.util.Map.of("entity", "issue", "id", "I-1")))
                        .with("method_summary", "checked")
                        .with("items", List.of(java.util.Map.of("what", "c", "how", "h", "expected", "e",
                                "actual", "e", "outcome", "PASS")))
                        .with("result", "PASS").with("reason", Scenario.REASON), null),
                new OpWithKey("test_case_save", Args.of().with("op", "test_case_save").with("project_id", "p")
                        .with("kind", "UNIT").with("title", "t").with("purpose", "p").with("reason", Scenario.REASON), null),
                new OpWithKey("purpose", Args.of().with("op", "purpose").with("project_id", "p").with("action", "propose")
                        .with("purpose_text", "what it is for").with("reason", Scenario.REASON), null),
                new OpWithKey("test_link", Args.of().with("op", "test_link").with("project_id", "p")
                        .with("action", "ADD").with("entity", "task").with("id", "T-1")
                        .with("kind", "CASE").with("pattern", "P-TC-UNIT-0001")
                        .with("reason", Scenario.REASON), null),
                new OpWithKey("test_tag", Args.of().with("op", "test_tag").with("project_id", "p")
                        .with("action", "create").with("code", "SMOKE").with("name", "smoke")
                        .with("reason", Scenario.REASON), null))
                .flatMap(op -> Stream.of(KEY, "request_id").map(key -> new OpWithKey(op.op(), op.operation(), key)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1135")
    @ParameterizedTest(name = "{0}")
    @MethodSource("operationsWithAKey")
    @DisplayName("OPK-005: an operation of a batch carries no key: an operationKey or a request_id inside operation i is "
            + "refused as unknown at ops[i].<key> and nothing is written")
    void anOperationCarriesNoKey(OpWithKey given, McpSession session, ApplicationContext context) {
        String batchKey = Calls.freshKey();
        Args opArgs = given.operation() instanceof Args prepared ? prepared
                : Args.from(session.mapper(), given.operation());
        List<Object> ops = List.of(Args.from(session.mapper(), Calls.Op.recordCase("I-1", "first")),
                opArgs.with(Objects.requireNonNull(given.key()), UUID.randomUUID().toString()));
        Args call = Args.from(session.mapper(), new Calls.Batch(List.of(), batchKey, Scenario.AUTHOR)).with("ops", ops);

        ToolError error = session.failed("ledger_batch", call);

        assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.issues()).containsExactly(
                new ToolError.Issue("ops[1]." + given.key(), UNKNOWN_ARGUMENT, List.of()));
        assertThat(Ledger.receipts(context, batchKey)).isZero();
    }

    private static final JsonMapper VECTORS = JsonMapper.builder().build();

    /** One list of the contract vectors that the hook and the server share (the tool names of {@code write-tool-vectors.json}). */
    static List<String> vector(String list) {
        List<String> names = new ArrayList<>();
        VECTORS.readTree(ContractVectors.read(ContractVectors.WRITE_TOOLS)).get(list)
                .forEach(name -> names.add(name.asString()));
        return names;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0828")
    @Test
    @DisplayName("OPK-022 (server): the vectors name the twenty-one keyed ledger write tools and artifact_begin as the tools "
            + "with an operationKey argument, and ledger_whoami, ledger_rule_drafts, artifact_chunk, artifact_finish, "
            + "artifact_status, artifact_read and artifact_download_chunk as the ones without; the claim list is the "
            + "twenty-one without artifact_begin")
    void theVectorListsNameTheTools() {
        List<String> argument = vector("operationKeyArgument");
        List<String> without = Stream.of("write", "attachment", "download").flatMap(list -> vector(list).stream())
                .filter(tool -> !argument.contains(tool)).toList();

        assertThat(argument).containsExactlyInAnyOrder("ledger_issue_save", "ledger_spec_save", "ledger_task_save",
                "ledger_transition", "ledger_record_deliverable", "ledger_record_case",
                "ledger_record_verification", "ledger_link", "ledger_correct", "ledger_batch", "ledger_review",
                "ledger_review_correct", "ledger_adr_save", "ledger_test_case_save", "ledger_test_sync",
                "ledger_test_results", "ledger_rule_propose", "ledger_rules_ack", "ledger_rule_decide",
                "ledger_rules_publish", "artifact_begin");
        assertThat(without).containsExactlyInAnyOrder("ledger_whoami", "ledger_rule_drafts", "artifact_chunk",
                "artifact_finish", "artifact_status", "artifact_read", "artifact_download_chunk");
        assertThat(vector("operationKeyClaim")).containsExactlyInAnyOrderElementsOf(
                argument.stream().filter(tool -> !"artifact_begin".equals(tool)).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0815")
    @Test
    @DisplayName("OPK-012: the history read output has operation_key and no request_id; its value is the key of the write, "
            + "and for the operations of a batch a key derived from the batch key (one per operation, none of them the batch key)")
    void theHistoryShowsTheOperationKey(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        String single = Calls.freshKey();
        String batchKey = Calls.freshKey();
        session.ok("ledger_issue_save", Calls.IssueSave.create(project, "single", Scenario.AUTHOR)
                .withOperationKey(single), WriteOutputs.Saved.class);
        session.ok("ledger_batch", new Calls.Batch(List.of(Calls.Op.save("issue", Fields.issue(project, "batched 1")),
                Calls.Op.save("issue", Fields.issue(project, "batched 2"))), batchKey, Scenario.AUTHOR),
                BatchResults.class);

        JsonNode items = session.mapper().valueToTree(session.call("ledger_history", Calls.History.of(project))
                .structuredContent()).path("data").get("items");
        List<String> keys = Ledger.history(session, project).stream().map(ReadOutputs.History::operationKey).toList();

        assertThat(items.size()).isEqualTo(3);
        for (JsonNode row : items) {
            assertThat(row.has("operation_key")).as("every row has operation_key: %s", row).isTrue();
            assertThat(row.has("request_id")).as("no row has request_id: %s", row).isFalse();
        }
        assertThat(keys.getFirst()).isEqualTo(single);
        List<String> derived = keys.subList(1, 3);
        assertThat(derived).doesNotHaveDuplicates().doesNotContain(batchKey, single);
        // the derived key is the text of a name-based UUID (it is no part of the batch key)
        assertThat(derived).allSatisfy(key -> assertThat(UUID.fromString(key)).isNotNull());
    }
}
