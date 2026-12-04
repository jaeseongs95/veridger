// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP attachment tool {@code artifact_finish}. */
@Component
@ConditionalOnAttachments
public class ArtifactFinishTool implements ToolAdapter {

    private final AttachmentFlow flow;

    public ArtifactFinishTool(AttachmentFlow flow) {
        this.flow = flow;
    }

    @Override
    public String toolName() {
        return "artifact_finish";
    }

    @McpTool(name = "artifact_finish", description = "tool.artifact_finish", generateOutputSchema = true)
    public AttachmentOutputs.Finished finish(
            @McpToolParam(description = "param.artifact_attachment_id", required = true) String attachmentId,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.of(flow.finish(_hostAttestation, attachmentId));
    }
}
