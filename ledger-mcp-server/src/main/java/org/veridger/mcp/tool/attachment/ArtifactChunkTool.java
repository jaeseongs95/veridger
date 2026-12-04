// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentChunkTransfer;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP attachment tool {@code artifact_chunk}. */
@Component
@ConditionalOnAttachments
public class ArtifactChunkTool implements ToolAdapter {

    private final AttachmentChunkTransfer chunks;

    public ArtifactChunkTool(AttachmentChunkTransfer chunks) {
        this.chunks = chunks;
    }

    @Override
    public String toolName() {
        return "artifact_chunk";
    }

    @McpTool(name = "artifact_chunk", description = "tool.artifact_chunk", generateOutputSchema = true)
    public AttachmentOutputs.Received chunk(
            @McpToolParam(description = "param.artifact_upload_id", required = true) String uploadId,
            @McpToolParam(description = "param.artifact_sequence", required = true) Long sequence,
            @McpToolParam(description = "param.artifact_data", required = true) String data,
            @McpToolParam(description = "param.artifact_chunk_sha256", required = true) String chunkSha256,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.of(chunks.chunk(_hostAttestation, uploadId, sequence, data, chunkSha256));
    }
}
