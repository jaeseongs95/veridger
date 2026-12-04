// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.BeginFileInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.upload.AttachmentUploadTickets;

/** MCP attachment tool {@code artifact_begin}. */
@Component
@ConditionalOnAttachments
public class ArtifactBeginTool implements ToolAdapter {

    private final AttachmentFlow flow;
    private final AttachmentTransferProperties transfer;
    private final AttachmentUploadTickets uploads;

    public ArtifactBeginTool(AttachmentFlow flow, AttachmentTransferProperties transfer,
            AttachmentUploadTickets uploads) {
        this.flow = flow;
        this.transfer = transfer;
        this.uploads = uploads;
    }

    @Override
    public String toolName() {
        return "artifact_begin";
    }

    @McpTool(name = "artifact_begin", description = "tool.artifact_begin", generateOutputSchema = true)
    public AttachmentOutputs.Begun begin(
            @McpToolParam(description = "param.artifact_operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.artifact_files", required = true) List<BeginFileInput> files,
            @McpToolParam(description = "param.artifact_purpose", required = false) String purpose,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.begun(
                flow.begin(_hostAttestation, BeginFileInput.command(operationKey, files, purpose)), uploads,
                transfer.url());
    }
}
