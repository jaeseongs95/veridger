// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.Chunk;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Status;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * and on a server whose owner has set the address of the transfer ({@code ledger.attachments.transfer.url}) and has
 * not allowed {@code artifact_chunk} (the default): {@code artifact_begin} and {@code artifact_read} give the address to the client
 * as {@code transferUrl}, and {@code artifact_chunk} refuses with {@code ARTIFACT_MCP_CHUNK_DISABLED} and stores nothing.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = {McpTestSettings.ATTACHMENTS_TRANSFER_URL + "=https://ledger.example.org",
    McpTestSettings.ATTACHMENTS_MCP_CHUNKS + "=false"})
@ResourceLock(SharedResources.SERVER_START)
class AttachmentTransferAddressTest {

    private static final String ADDRESS = "https://ledger.example.org";
    private static final byte[] BODY = "evidence of the transfer address".getBytes(StandardCharsets.UTF_8);

    /**
     * A sealed attachment of one file. The tool that sends bytes is off on this server, so the bytes go to the application the way
     * the transfer endpoint of the server does it (the upload id is the capability); {@code artifact_begin} and
     * {@code artifact_finish} are the signed calls of the session.
     */
    private static String sealed(McpSession session, Scenario scenario, String author) {
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.txt", "text/plain", BODY, author), AttachmentOutputs.Begun.class);
        scenario.bean(AttachmentFlow.class).chunk(null, new UploadCommands.Chunk(begun.files().getFirst().uploadId(), 0,
                Base64.getEncoder().encodeToString(BODY), AttachmentCalls.sha256(BODY)));
        return session.ok("artifact_finish", new Finish(begun.attachmentId(), author), AttachmentOutputs.Finished.class)
                .attachmentId();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0782")
    @Test
    @DisplayName("artifact_begin and artifact_read give the address of the server for the transfer as transferUrl")
    void beginAndReadGiveTheAddress(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("i0134a", "issue");

        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.txt", "text/plain", BODY, author), AttachmentOutputs.Begun.class);
        AttachmentOutputs.Download plan = session.ok("artifact_read",
                AttachmentCalls.Read.of(sealed(session, scenario, author), author), AttachmentOutputs.Download.class);

        assertThat(begun.transferUrl()).isEqualTo(ADDRESS);
        assertThat(plan.transferUrl()).isEqualTo(ADDRESS);
        // what the client reads: the field is in the data object next to the tickets, and the address holds no secret
        assertThat(begun.transferUrl()).doesNotContain(begun.files().getFirst().uploadTicket());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0781")
    @Test
    @DisplayName("artifact_chunk is refused with ARTIFACT_MCP_CHUNK_DISABLED (not retryable, the three steps of the CLI in the message), the upload holds no byte, and the tool is still listed")
    void chunkIsRefusedAndStoresNothing(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("i0134b", "issue");
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.txt", "text/plain", BODY, author), AttachmentOutputs.Begun.class);
        String uploadId = begun.files().getFirst().uploadId();

        ToolError refused = session.failed("artifact_chunk", Chunk.of(uploadId, 0, BODY, author));

        assertThat(refused.code()).isEqualTo("ARTIFACT_MCP_CHUNK_DISABLED");
        assertThat(refused.message()).contains("attachments-upload plan", "attachments-upload send", "artifact_finish",
                "ledger.attachments.transfer.mcp-chunks");
        assertThat(refused.details().get("retryable")).containsExactly("false");
        AttachmentOutputs.Status status = session.read(session.callUnsigned("artifact_status", Status.ofUpload(uploadId, null)),
                AttachmentOutputs.Status.class);
        assertThat(status.received()).as("nothing was stored").isZero();
        assertThat(status.sequence()).isZero();
        assertThat(session.tools()).extracting(Tool::name).contains("artifact_chunk");
        assertThat(session.tool("artifact_chunk").description()).contains("ARTIFACT_MCP_CHUNK_DISABLED",
                "ledger.attachments.transfer.mcp-chunks");
    }
}
