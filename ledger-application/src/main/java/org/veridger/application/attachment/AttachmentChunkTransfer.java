// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.springframework.stereotype.Component;

/**
 * The entry of the MCP tool {@code artifact_chunk}. File bytes go to the server with {@code ledger-cli attachments-upload} over HTTP
 * (a signed ticket, no bytes in the context of a model); this entry takes them only when the owner of the server has allowed it
 * ({@link AttachmentTransferProperties#mcpChunks()}, for a client that has no HTTP path to the server). Off, it refuses before it
 * looks at any argument, and nothing is stored.
 */
@Component
@ConditionalOnAttachments
public class AttachmentChunkTransfer {

    private final AttachmentFlow flow;
    private final AttachmentTransferProperties settings;

    public AttachmentChunkTransfer(AttachmentFlow flow, AttachmentTransferProperties settings) {
        this.flow = flow;
        this.settings = settings;
    }

    /**
     * One chunk of a tool call, as {@link AttachmentFlow#chunk(String, String, Long, String, String)} takes it.
     *
     * @throws ConflictException {@code ARTIFACT_MCP_CHUNK_DISABLED} when the owner has not allowed the tool
     */
    public Received chunk(@Nullable String actor, @Nullable String uploadId, @Nullable Long sequence,
            @Nullable String data, @Nullable String chunkSha256) {
        if (!settings.mcpChunks()) {
            throw new ConflictException(ConflictCode.ARTIFACT_MCP_CHUNK_DISABLED, List.of());
        }
        return flow.chunk(actor, uploadId, sequence, data, chunkSha256);
    }
}
