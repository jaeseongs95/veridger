// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP attachment tool {@code artifact_status}. */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class ArtifactStatusTool implements ToolAdapter {

    private final AttachmentFlow flow;

    @Override
    public String toolName() {
        return "artifact_status";
    }

    @McpTool(name = "artifact_status", description = "tool.artifact_status", generateOutputSchema = true)
    public AttachmentOutputs.Status status(
            @McpToolParam(description = "param.artifact_status_upload_id", required = false) @Nullable String uploadId,
            @McpToolParam(description = "param.artifact_status_attachment_id", required = false)
            @Nullable String attachmentId,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return AttachmentOutputs.of(flow.status(_hostAttestation, uploadId, attachmentId));
    }
}
