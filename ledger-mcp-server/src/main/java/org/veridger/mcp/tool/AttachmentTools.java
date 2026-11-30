// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.Base64;
import java.util.List;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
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
    }

    private final AttachmentFlow flow;

    private final AttachmentDownloadTickets downloads;

    private final AttachmentUploadTickets uploads;

    public AttachmentTools(AttachmentFlow flow, AttachmentDownloadTickets downloads,
            AttachmentUploadTickets uploads) {
        this.flow = flow;
        this.downloads = downloads;
        this.uploads = uploads;
    }

    @McpTool(name = "artifact_begin", description = "tool.artifact_begin", generateOutputSchema = true)
    public AttachmentOutputs.Begun begin(
            @McpToolParam(description = "param.artifact_operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.artifact_files", required = true) List<BeginFileInput> files,
            @McpToolParam(description = "param.artifact_purpose", required = false) String purpose,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        List<UploadCommands.BeginFile> commandFiles = files == null ? null : files.stream()
                .map(f -> f == null ? null : new UploadCommands.BeginFile(f.fileName(), f.mediaType(), f.size(), f.sha256()))
                .toList();
        UploadCommands.Begun begun = flow.begin(_hostAttestation,
                new UploadCommands.Begin(operationKey, commandFiles, purpose));
        return AttachmentOutputs.of(begun, file -> uploads.issue(begun.owner(), begun.attachmentId(), file.uploadId(),
                file.size(), file.sha256(), begun.expiresAt()).value());
    }

    @McpTool(name = "artifact_chunk", description = "tool.artifact_chunk", generateOutputSchema = true)
    public AttachmentOutputs.Received chunk(
            @McpToolParam(description = "param.artifact_upload_id", required = true) String uploadId,
            @McpToolParam(description = "param.artifact_sequence", required = true) Long sequence,
            @McpToolParam(description = "param.artifact_data", required = true) String data,
            @McpToolParam(description = "param.artifact_chunk_sha256", required = true) String chunkSha256,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        if (sequence == null) {
            throw ValidationException.invalid("sequence", ValidationReason.REQUIRED);
        }
        return AttachmentOutputs.of(flow.chunk(_hostAttestation,
                new UploadCommands.Chunk(uploadId, sequence, data, chunkSha256)));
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
        if ((uploadId == null) == (attachmentId == null)) {
            throw ValidationException.invalid("uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "uploadId",
                    "attachmentId");
        }
        return AttachmentOutputs.of(flow.status(_hostAttestation, uploadId, attachmentId));
    }

    @McpTool(name = "artifact_read", description = "tool.artifact_read", generateOutputSchema = true)
    public AttachmentOutputs.Download read(
            @McpToolParam(description = "param.artifact_attachment_id", required = true) String attachmentId,
            @McpToolParam(description = "param.artifact_seq", required = false) Integer seq,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        int fileSeq = seq == null ? 0 : seq;
        var metadata = flow.downloadMetadata(_hostAttestation, attachmentId, fileSeq);
        var file = metadata.file();
        var ticket = downloads.issue(metadata.reader().value(), attachmentId, fileSeq);
        return new AttachmentOutputs.Download(attachmentId, file.seq(), file.fileName(), file.mediaType(),
                file.size(), file.sha256(), ticket.value(), ticket.expiresAt());
    }

    @McpTool(name = "artifact_download_chunk", description = "tool.artifact_download_chunk",
            generateOutputSchema = true)
    public AttachmentOutputs.DownloadChunk downloadChunk(
            @McpToolParam(description = "param.artifact_download_ticket", required = true) String downloadTicket,
            @McpToolParam(description = "param.artifact_offset_bytes", required = true) Long offsetBytes,
            @McpToolParam(description = "param.artifact_max_bytes", required = false) Integer maxBytes,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        if (offsetBytes == null) {
            throw ValidationException.invalid("offsetBytes", ValidationReason.REQUIRED);
        }
        var claims = downloads.verify(downloadTicket)
                .orElseThrow(() -> ValidationException.invalid("downloadTicket", ValidationReason.MUST_MATCH,
                        "a live download ticket"));
        int pageBytes = maxBytes == null ? 262_144 : maxBytes;
        var page = flow.read(AuthorId.of(claims.author()), claims.attachmentId(), claims.seq(), offsetBytes, pageBytes);
        return new AttachmentOutputs.DownloadChunk(page.attachmentId(), page.seq(), page.offsetBytes(), page.totalBytes(),
                page.size(), Base64.getEncoder().encodeToString(page.data()), page.mediaType(), page.fileName());
    }
}
