// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.KeyRing;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.ReadCase;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.support.WriteCase;

/**
 * What every tool of the server has in common is there for every tool: the arguments that all share, a closed input, the
 * attestation of the host. How each of these works is tested where it is made ({@link AttestationWireTest}, the unit tests of
 * the binding, the response options and the result); here the tools that the server lists are asked one by one whether it is
 * applied to them. A tool that is added without a call of its own in {@link #signed()} fails {@link #everyListedToolIsAsked}.
 */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class EveryToolTest {

    private static final String ATTESTATION = "_hostAttestation";
    private static final String OPERATION_KEY = "operationKey";
    /** The tools whose capability is what the call carries (an upload id, a download ticket), so they work without an attestation. */
    private static final List<String> BY_CAPABILITY = List.of("artifact_chunk", "artifact_download_chunk");
    /** The arguments of the 1.x contract; {@code author_id} is a filter of the history now and nowhere else an argument. */
    private static final List<String> REMOVED = List.of("author_id", "request_id", "batch_request_id");

    /** A tool that takes the attestation of the host, with the arguments of a call that is right but for the attestation. */
    private record SignedTool(String tool, BiFunction<McpSession, Seed, Object> arguments) {

        @Override
        public String toString() {
            return tool;
        }

        Args unsigned(McpSession session, Seed seed) {
            return Args.from(session.mapper(), arguments.apply(session, seed)).without(ATTESTATION);
        }
    }

    static Stream<SignedTool> signed() {
        return Stream.of(
                ReadCase.all().stream().map(read -> new SignedTool(read.tool(), (_, seed) -> read.call(seed))),
                WriteCase.all().stream().map(write -> new SignedTool(write.tool(), write::call)),
                Stream.of(
                        new SignedTool("artifact_begin", (_, _) -> AttachmentCalls.Begin.of(Calls.freshKey(), "evidence.txt",
                                "text/plain", new byte[] {1}, null)),
                        new SignedTool("artifact_finish",
                                (_, seed) -> new AttachmentCalls.Finish(seed.authorAttachment(), null)),
                        new SignedTool("artifact_status",
                                (_, seed) -> AttachmentCalls.Status.ofAttachment(seed.authorAttachment(), null)),
                        new SignedTool("artifact_read",
                                (_, seed) -> AttachmentCalls.Read.of(seed.authorAttachment(), null))))
                .flatMap(tools -> tools);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0533")
    @Test
    @DisplayName("every tool that the server lists takes the attestation of the host and is asked for it here, but the two whose capability is an upload id or a download ticket")
    void everyListedToolIsAsked(McpSession session) {
        assertThat(session.tools()).extracting(Tool::name).containsExactlyInAnyOrderElementsOf(
                Stream.concat(signed().map(SignedTool::tool), BY_CAPABILITY.stream()).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0571")
    @Test
    @DisplayName("every tool declares the optional fields and structured_only, _hostAttestation as an optional text, operationKey as a required text exactly when the contract vectors say so, none of the removed arguments, and closes every object of its input")
    void everyToolDeclaresTheSharedArguments(McpSession session) {
        List<String> keyed = OperationKeyTest.vector("operationKeyArgument");
        assertThat(session.inputs()).allSatisfy((tool, input) -> {
            assertThat(input.properties().get("fields").type()).isEqualTo("array");
            assertThat(input.properties().get("structured_only").type()).isEqualTo("boolean");
            assertThat(input.required()).doesNotContain("fields", "structured_only", ATTESTATION);
            assertThat(input.properties().get(ATTESTATION).type()).isEqualTo("string");
            assertThat(input.properties().containsKey(OPERATION_KEY)).as("takes an operation key").isEqualTo(keyed.contains(tool));
            assertThat(input.required().contains(OPERATION_KEY)).as("requires the operation key").isEqualTo(keyed.contains(tool));
            assertThat(REMOVED).filteredOn(input.properties()::containsKey)
                    .isEqualTo("ledger_history".equals(tool) ? List.of("author_id") : List.of());
            assertThat(input.objects()).isNotEmpty().allMatch(SchemaView::closed);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1133")
    @Test
    @DisplayName("every tool refuses an argument that it does not declare: VALIDATION_FAILED names it, and the answer fits the output schema of the tool")
    void everyToolRefusesAnUnknownArgument(McpSession session) {
        assertThat(session.tools()).allSatisfy(tool -> {
            CallToolResult refused = session.callUnsigned(tool.name(), Args.of().with("unknown_argument", 1));
            assertThat(refused.isError()).isTrue();
            ToolError error = session.error(refused);
            assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(error.issues())
                    .contains(new ToolError.Issue("unknown_argument", "is not a known argument", List.of()));
            assertThat(McpJsonDefaults.getSchemaValidator().validate(tool.outputSchema(), refused.structuredContent())
                    .errorMessage()).isNull();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0766")
    @ParameterizedTest(name = "{0}")
    @MethodSource("signed")
    @DisplayName("every tool but those of a capability refuses a call without an attestation, with a blank one, with a plain author and with one signed for another tool")
    void everyToolAsksForTheAttestationOfTheHost(SignedTool signed, McpSession session, SharedSeed shared,
            @Autowired KeyRing keys) {
        keys.enroll();
        Args call = signed.unsigned(session, shared.data());
        session.refusedUnsigned(signed.tool(), call, "HOST_ATTESTATION_REQUIRED");
        session.refusedUnsigned(signed.tool(), call.with(ATTESTATION, "   "), "HOST_ATTESTATION_REQUIRED");
        String author = shared.data().actors().author();
        session.refusedUnsigned(signed.tool(), call.with(ATTESTATION, author), "ATTESTATION_UNSIGNED", author);
        Args elsewhere = KeyRing.signed(call.with(ATTESTATION, author), keys.host(), keys.keyId(), "ledger_another_tool",
                String.valueOf(call.values().getOrDefault(OPERATION_KEY, "")), keys.clock().instant());
        assertThat(session.refusedUnsigned(signed.tool(), elsewhere, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("tool"));
    }
}
