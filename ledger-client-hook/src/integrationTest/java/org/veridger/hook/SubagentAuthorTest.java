// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.AntigravityHost.Envelope;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Whom the hook signs a call of an Antigravity subagent for: the root conversation, and only by the fields that the host
 * writes.
 */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class SubagentAuthorTest {

    private static final AntigravityHost HOST = AntigravityHost.INSTANCE;
    private static final String ROOT = "root-0001";
    private static final String CHILD = "child-0002";
    private static final JsonNode INPUT = Json.tree(Map.of("note", "x"));

    /** The two ways in which the host carries an MCP call. */
    enum Form {
        DIRECT {
            @Override
            byte[] event(String op, JsonNode input, @Nullable JsonNode conversation, @Nullable JsonNode root) {
                return HOST.event(HOST.toolName(op), input, conversation, root);
            }

            @Override
            JsonNode carrier(Run run) {
                return HOST.stampedPart(run);
            }
        },
        WRAPPED {
            @Override
            byte[] event(String op, JsonNode input, @Nullable JsonNode conversation, @Nullable JsonNode root) {
                return HOST.event("call_mcp_tool", new Envelope(HOST.server(), Hosts.canonical(op), input, null),
                        conversation, root);
            }

            @Override
            JsonNode carrier(Run run) {
                return HOST.echoed(run);
            }
        };

        abstract byte[] event(String op, JsonNode input, @Nullable JsonNode conversation, @Nullable JsonNode root);

        abstract JsonNode carrier(Run run);
    }

    private static void assertSignedFor(HookFixture fixture, Form form, String op, JsonNode input,
            @Nullable JsonNode root, String expected) {
        Run run = fixture.runClean(HOST, form.event(op, input, Json.text(CHILD), root));
        Attestations.Stamp stamp = fixture.stampCarrier(HOST.server(), HOST.author(expected), op, input, form.carrier(run));
        assertThat(stamp.claims().author()).isEqualTo("gemini:" + expected);
    }

    /**
     * Every signed tool, written out here and not taken from the product, in the envelope of {@code call_mcp_tool}, and one tool
     * called by its own name: whom the hook signs for is decided before the tool is looked at.
     */
    static Stream<Arguments> calls() {
        return Stream.concat(Stream.of(Arguments.of(Form.DIRECT, "issue_save")),
                Stream.of(Hosts.READ_OPS, Hosts.WRITE_OPS, Hosts.ARTIFACT_OPS).flatMap(Collection::stream)
                        .map(op -> Arguments.of(Form.WRAPPED, op)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9793")
    @ParameterizedTest
    @MethodSource("calls")
    @DisplayName("every call of a subagent, a read, a write, a review or an upload, is signed for the root conversation")
    void aCallIsSignedForTheRoot(Form form, String op, HookFixture fixture) {
        assertSignedFor(fixture, form, op, INPUT, Json.text(ROOT), ROOT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9795")
    @ParameterizedTest
    @EnumSource(Form.class)
    @DisplayName("a call of a subagent of a subagent is signed for the root conversation and not for its direct parent")
    void nestedCallIsSignedForTheRoot(Form form, HookFixture fixture) {
        String op = "issue_save";
        // the host reports the direct parent too, which is not the one that counts
        ObjectNode event = (ObjectNode) Json.MAPPER.readTree(form.event(op, INPUT, Json.text("grandchild-0003"), Json.text(ROOT)));
        event.put("parentConversationId", CHILD);

        Run run = fixture.runClean(HOST, Json.bytes(event));
        fixture.stampCarrier(HOST.server(), HOST.author(ROOT), op, INPUT, form.carrier(run));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9796")
    @ParameterizedTest
    @EnumSource(Form.class)
    @DisplayName("without a valid root the call is signed for the conversation that makes the call")
    void unusableRootIsNotUsed(Form form, HookFixture fixture) {
        assertSignedFor(fixture, form, "get", INPUT, null, CHILD);
        for (String root : List.of("null", "7", "true", "{}", "[\"root-0001\"]", "\"\"", "\" \"", "\"root 0001\"", "\"a:b\"",
                "\"../root\"", "\"" + "r".repeat(129) + "\"")) {
            assertSignedFor(fixture, form, "get", INPUT, Json.of(root), CHILD);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9797")
    @ParameterizedTest
    @EnumSource(Form.class)
    @DisplayName("in the root conversation the root is the conversation itself")
    void rootConversationSignsForItself(Form form, HookFixture fixture) {
        assertSignedFor(fixture, form, "get", INPUT, Json.text(CHILD), CHILD);
        assertSignedFor(fixture, form, "issue_save", INPUT, Json.text(CHILD), CHILD);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9798")
    @ParameterizedTest
    @EnumSource(Form.class)
    @DisplayName("ids that the model puts into the arguments change nothing and are handed on as they are")
    void idsInTheArgumentsAreIgnored(Form form, HookFixture fixture) {
        JsonNode forged = Json.tree(Map.of("rootConversationId", "forged-9", "conversationId", "forged-8",
                "toolCall", Map.of("rootConversationId", "forged-7")));
        assertSignedFor(fixture, form, "get", forged, null, CHILD);
        assertSignedFor(fixture, form, "get", forged, Json.text(ROOT), ROOT);
        assertSignedFor(fixture, form, "issue_save", forged, Json.text(ROOT), ROOT);

        // beside the tool call or in the envelope of call_mcp_tool, still inside what the model writes
        Map<String, Object> envelope = Map.of("ServerName", HOST.server(), "ToolName", "ledger_get", "Arguments", INPUT,
                "rootConversationId", "forged-6");
        Run run = fixture.runClean(HOST, HOST.event("call_mcp_tool", envelope, Json.text(CHILD), null));
        fixture.stampCarrier(HOST.server(), HOST.author(CHILD), "get", INPUT, HOST.echoed(run));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9799")
    @ParameterizedTest
    @EnumSource(Form.class)
    @DisplayName("a call without a valid conversationId is refused, a valid root notwithstanding")
    void rootDoesNotReplaceTheConversation(Form form, HookFixture fixture) {
        List<@Nullable JsonNode> invalid = Arrays.asList(null, Json.of("null"), Json.of("7"), Json.text("not valid"));
        for (String op : List.of("get", "issue_save")) {
            for (JsonNode conversation : invalid) {
                Run run = fixture.runClean(HOST, form.event(op, INPUT, conversation, Json.text(ROOT)));
                assertThat(run.document()).isEqualTo(HOST.denied(Refusal.HOST_ID_INVALID));
            }
        }
        assertThat(fixture.keyDirectory()).as("nothing was signed").doesNotExist();
    }
}
