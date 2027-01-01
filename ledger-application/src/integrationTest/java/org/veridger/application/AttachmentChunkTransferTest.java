// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.testing.Refusals.refusal;

import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentChunkTransfer;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestBeans;
import org.veridger.application.support.Uploads;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;

/**
 * the chunk of the MCP tool {@code artifact_chunk} is taken only when the owner has allowed it. The bean of the application
 * has the default setting, which is off.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentChunkTransferTest {

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8016")
    @Test
    @DisplayName("with the setting off (the default) the chunk is refused with ARTIFACT_MCP_CHUNK_DISABLED before any argument is looked at, and the upload holds no byte")
    void offRefusesAndStoresNothing(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        AttachmentChunkTransfer transfer = s.bean(AttachmentChunkTransfer.class);
        byte[] body = Uploads.body(300, 34);
        String uploadId = flow.begin(actor, Uploads.begin(body)).files().getFirst().uploadId();

        assertThat(s.bean(AttachmentTransferProperties.class).mcpChunks()).as("the default of the switch of the owner").isFalse();
        LedgerException refused = Expect.failure(() -> transfer.chunk(actor, uploadId, 0L, base64(body), Uploads.sha(body)),
                ConflictCode.ARTIFACT_MCP_CHUNK_DISABLED);
        assertThat(Expect.message(refused)).contains("attachments-upload plan", "attachments-upload send", "artifact_finish",
                "ledger.attachments.transfer.mcp-chunks");
        // a call with nothing valid in it gets the same answer: the refusal comes first
        Expect.fails(() -> transfer.chunk(actor, "no-such-upload", null, null, "bad"), ConflictCode.ARTIFACT_MCP_CHUNK_DISABLED);
        Expect.fails(() -> transfer.chunk(null, uploadId, 0L, base64(body), Uploads.sha(body)),
                ConflictCode.ARTIFACT_MCP_CHUNK_DISABLED);

        Status status = flow.status(actor, uploadId, null);
        assertThat(status.received()).as("nothing was stored").isZero();
        assertThat(status.sequence()).isZero();
        // the flow itself (the path of the HTTP ticket and of the records) is not this entry: it still takes the chunk
        Received through = flow.chunk(actor, uploadId, 0L, base64(body), Uploads.sha(body));
        assertThat(through.received()).isEqualTo(300L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8017")
    @Test
    @DisplayName("with the setting on the chunk is received as the flow receives it, and its checks (a missing sequence) still answer")
    void onReceivesAsBefore(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        AttachmentChunkTransfer transfer = TestBeans.assemble(AttachmentChunkTransfer.class,
                List.of(flow, new AttachmentTransferProperties(null, true)));
        byte[] body = Uploads.body(300, 35);
        String uploadId = flow.begin(actor, Uploads.begin(body)).files().getFirst().uploadId();

        Uploads.assertReceivedOnce(() -> transfer.chunk(actor, uploadId, 0L, base64(body), Uploads.sha(body)), 300L);
        LedgerException missing = Expect.failure(() -> transfer.chunk(actor, uploadId, null, base64(body), Uploads.sha(body)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(missing).satisfies(refusal("sequence", ValidationReason.REQUIRED));
        assertThat(flow.status(actor, uploadId, null).received()).isEqualTo(300L);
    }
}
