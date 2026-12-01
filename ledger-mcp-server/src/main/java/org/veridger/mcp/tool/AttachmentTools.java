// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;
import org.veridger.application.attachment.AttachmentChunkTransfer;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.mcp.upload.AttachmentUploadTickets;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Bundle attachment MCP tools, including capability-based upload and download chunks for local clients.
 */
@Component
@ConditionalOnAttachments
public class AttachmentTools implements ToolAdapter {

    /** One declared file entry in an {@code artifact_begin} request. */
    public record BeginFileInput(
            @JsonProperty("fileName") @JsonPropertyDescription("param.artifact_file_name") String fileName,
            @JsonProperty("mediaType") @JsonPropertyDescription("param.artifact_media_type") String mediaType,
            @JsonProperty("size") @JsonPropertyDescription("param.artifact_size") long size,
            @JsonProperty("sha256") @JsonPropertyDescription("param.artifact_sha256") String sha256) {

        /** The files of an {@code artifact_begin} call as the application takes them; a missing list or entry stays missing. */
        public static UploadCommands.Begin command(String operationKey, List<BeginFileInput> files, String purpose) {
            List<UploadCommands.BeginFile> commandFiles = files == null ? null : files.stream()
                    .map(f -> f == null ? null
                            : new UploadCommands.BeginFile(f.fileName(), f.mediaType(), f.size(), f.sha256()))
                    .toList();
            return new UploadCommands.Begin(operationKey, commandFiles, purpose);
        }
    }

    private final AttachmentFlow flow;

    private final AttachmentChunkTransfer chunks;

    private final AttachmentTransferProperties transfer;

    private final AttachmentDownloadTickets downloads;

    private final AttachmentUploadTickets uploads;

    public AttachmentTools(AttachmentFlow flow, AttachmentChunkTransfer chunks, AttachmentTransferProperties transfer,
            AttachmentDownloadTickets downloads, AttachmentUploadTickets uploads) {
        this.flow = flow;
        this.chunks = chunks;
        this.transfer = transfer;
        this.downloads = downloads;
        this.uploads = uploads;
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

    @McpTool(name = "artifact_chunk", description = "tool.artifact_chunk", generateOutputSchema = true)
    public AttachmentOutputs.Received chunk(
            @McpToolParam(description = "param.artifact_upload_id", required = true) String uploadId,
            @McpToolParam(description = "param.artifact_sequence", required = true) Long sequence,
            @McpToolParam(description = "param.artifact_data", required = true) String data,
            @McpToolParam(description = "param.artifact_chunk_sha256", required = true) String chunkSha256,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.of(chunks.chunk(_hostAttestation, uploadId, sequence, data, chunkSha256));
    }

    @McpTool(name = "artifact_finish", description = "tool.artifact_finish", generateOutputSchema = true)
    public AttachmentOutputs.Finished finish(
            @McpToolParam(description = "param.artifact_attachment_id", required = true) String attachmentId,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.of(flow.finish(_hostAttestation, attachmentId));
    }

    @McpTool(name = "artifact_status", description = "tool.artifact_status", generateOutputSchema = true)
    public AttachmentOutputs.Status status(
            @McpToolParam(description = "param.artifact_status_upload_id", required = false) String uploadId,
            @McpToolParam(description = "param.artifact_status_attachment_id", required = false) String attachmentId,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.of(flow.status(_hostAttestation, uploadId, attachmentId));
    }

    @McpTool(name = "artifact_read", description = "tool.artifact_read", generateOutputSchema = true)
    public AttachmentOutputs.Download read(
            @McpToolParam(description = "param.artifact_attachment_id", required = true) String attachmentId,
            @McpToolParam(description = "param.artifact_seq", required = false) Integer seq,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return AttachmentOutputs.download(flow.requestDownload(_hostAttestation, attachmentId, seq), attachmentId,
                downloads, transfer.url());
    }

    @McpTool(name = "artifact_download_chunk", description = "tool.artifact_download_chunk",
            generateOutputSchema = true)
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
