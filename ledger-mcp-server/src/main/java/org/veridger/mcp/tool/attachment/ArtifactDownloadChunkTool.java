// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.upload.AttachmentDownloadTickets;

/** MCP attachment tool {@code artifact_download_chunk}. */
@Component
@ConditionalOnAttachments
public class ArtifactDownloadChunkTool implements ToolAdapter {

    private final AttachmentFlow flow;
    private final AttachmentDownloadTickets downloads;

    public ArtifactDownloadChunkTool(AttachmentFlow flow, AttachmentDownloadTickets downloads) {
        this.flow = flow;
        this.downloads = downloads;
    }

    @Override
    public String toolName() {
        return "artifact_download_chunk";
    }

    @McpTool(name = "artifact_download_chunk", description = "tool.artifact_download_chunk", generateOutputSchema = true)
    public AttachmentOutputs.DownloadChunk downloadChunk(
            @McpToolParam(description = "param.artifact_download_ticket", required = true) String downloadTicket,
            @McpToolParam(description = "param.artifact_offset_bytes", required = true) Long offsetBytes,
            @McpToolParam(description = "param.artifact_max_bytes", required = false) Integer maxBytes,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.downloadChunk(
                flow.readWithTicket(offsetBytes, maxBytes, () -> ticketedRead(downloadTicket)));
    }

    /** What the download ticket says, or the failure of a ticket that is not live (the ticket is signed by this server). */
    private AttachmentFlow.TicketedRead ticketedRead(String downloadTicket) {
        var claims = downloads.verify(downloadTicket)
                .orElseThrow(() -> ValidationException.invalid("downloadTicket", ValidationReason.MUST_MATCH,
                        "a live download ticket"));
        return new AttachmentFlow.TicketedRead(claims.author(), claims.attachmentId(), claims.seq());
    }
}
