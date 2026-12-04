// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.upload.AttachmentDownloadTickets;

/** MCP attachment tool {@code artifact_read}. */
@Component
@ConditionalOnAttachments
public class ArtifactReadTool implements ToolAdapter {

    private final AttachmentFlow flow;
    private final AttachmentTransferProperties transfer;
    private final AttachmentDownloadTickets downloads;

    public ArtifactReadTool(AttachmentFlow flow, AttachmentTransferProperties transfer,
            AttachmentDownloadTickets downloads) {
        this.flow = flow;
        this.transfer = transfer;
        this.downloads = downloads;
    }

    @Override
    public String toolName() {
        return "artifact_read";
    }

    @McpTool(name = "artifact_read", description = "tool.artifact_read", generateOutputSchema = true)
    public AttachmentOutputs.Download read(
            @McpToolParam(description = "param.artifact_attachment_id", required = true) String attachmentId,
            @McpToolParam(description = "param.artifact_seq", required = false) Integer seq,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.download(flow.requestDownload(_hostAttestation, attachmentId, seq), attachmentId,
                downloads, transfer.url());
    }
}
