// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.Chunk;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;

/**
 * and on the server of the tests as it is configured by default: no address of the transfer is set, and the
 * test contexts have allowed {@code artifact_chunk} (see {@code AttachmentTestInitializer}).
 */
@VeridgerKind("INT")
@McpServerTest
class AttachmentTransferUnsetTest {

    private static final byte[] BODY = "evidence without a transfer address".getBytes(StandardCharsets.UTF_8);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0757")
    @Test
    @DisplayName("without the setting artifact_begin and artifact_read have no address (transferUrl is null), so the CLI uses --url or the local server")
    void noAddressWithoutTheSetting(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("i0134c", "issue");

        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.txt", "text/plain", BODY, author), AttachmentOutputs.Begun.class);
        session.ok("artifact_chunk", Chunk.of(begun.files().getFirst().uploadId(), 0, BODY, author),
                AttachmentOutputs.Received.class);
        String attachmentId = session.ok("artifact_finish", new Finish(begun.attachmentId(), author),
                AttachmentOutputs.Finished.class).attachmentId();
        AttachmentOutputs.Download plan = session.ok("artifact_read", AttachmentCalls.Read.of(attachmentId, author),
                AttachmentOutputs.Download.class);

        assertThat(begun.transferUrl()).isNull();
        assertThat(plan.transferUrl()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0756")
    @Test
    @DisplayName("with the owner's setting on (the test contexts) artifact_chunk takes the bytes as before and acknowledges the chunk")
    void chunkIsTakenWhenTheOwnerAllowedIt(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("i0134d", "issue");
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.txt", "text/plain", BODY, author), AttachmentOutputs.Begun.class);

        AttachmentOutputs.Received received = session.ok("artifact_chunk",
                Chunk.of(begun.files().getFirst().uploadId(), 0, BODY, author), AttachmentOutputs.Received.class);

        assertThat(received.sequence()).isZero();
        assertThat(received.received()).isEqualTo(BODY.length);
    }
}
