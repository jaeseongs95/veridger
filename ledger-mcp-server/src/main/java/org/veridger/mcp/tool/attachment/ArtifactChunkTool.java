// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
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
@RequiredArgsConstructor
public class ArtifactChunkTool implements ToolAdapter {

    private final AttachmentChunkTransfer chunks;

    @Override
    public String toolName() {
        return "artifact_chunk";
    }

    @McpTool(name = "artifact_chunk", description = "tool.artifact_chunk", generateOutputSchema = true)
    public AttachmentOutputs.Received chunk(
            @McpToolParam(description = "param.artifact_upload_id") String uploadId,
            @McpToolParam(description = "param.artifact_sequence") Long sequence,
            @McpToolParam(description = "param.artifact_data") String data,
            @McpToolParam(description = "param.artifact_chunk_sha256") String chunkSha256,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return AttachmentOutputs.of(chunks.chunk(_hostAttestation, uploadId, sequence, data, chunkSha256));
    }
}
