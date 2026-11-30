// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.mcp.upload.AttachmentUploadTickets;

/** Wire output records returned by {@link AttachmentTools}. */
public final class AttachmentOutputs {

    private AttachmentOutputs() {
    }

    /** One staged file upload created by {@code artifact_begin}. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BegunFile(@JsonProperty("seq") int seq, @JsonProperty("uploadId") String uploadId,
            @JsonProperty("uploadTicket") String uploadTicket) {
        @Override
        public String toString() {
            return "BegunFile[seq=" + seq + ", uploadId=" + uploadId + "]";
        }
    }

    /** What {@code artifact_begin} answers for a bundle upload. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Begun(
            @JsonProperty("attachmentId") String attachmentId,
            @JsonProperty("files") List<BegunFile> files,
            @JsonProperty("maxChunkBytes") long maxChunkBytes,
            @JsonProperty("expiresAt") Instant expiresAt) {
    }

    /** What {@code artifact_chunk} answers: the number of the chunk and the plain bytes the upload holds now. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Received(@JsonProperty("sequence") long sequence, @JsonProperty("received") long received) {
    }

    /** One verified file entry inside a kept attachment bundle. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record KeptFile(
            @JsonProperty("seq") int seq,
            @JsonProperty("fileName") String fileName,
            @JsonProperty("mediaType") String mediaType,
            @JsonProperty("size") long size,
            @JsonProperty("sha256") String sha256) {
    }

    /** What {@code artifact_finish} answers. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Finished(
            @JsonProperty("attachmentId") String attachmentId,
            @JsonProperty("files") List<KeptFile> files) {
    }

    /**
     * What {@code artifact_status} answers for an upload in progress ({@code kind = "upload"}) or a kept attachment
     * bundle ({@code kind = "attachment"}). Never contains a path or storage key.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Status(
            @JsonProperty("kind") String kind,
            @JsonProperty("uploadId") String uploadId,
            @JsonProperty("attachmentId") String attachmentId,
            @JsonProperty("seq") Integer seq,
            @JsonProperty("state") String state,
            @JsonProperty("fileName") String fileName,
            @JsonProperty("mediaType") String mediaType,
            @JsonProperty("size") Long size,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("expiresAt") Instant expiresAt,
            @JsonProperty("received") Long received,
            @JsonProperty("sequence") Long sequence,
            @JsonProperty("files") List<KeptFile> files) {
    }

    /** A single-file plan for the local client. It carries no content or server path. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Download(
            @JsonProperty("attachmentId") String attachmentId,
            @JsonProperty("seq") int seq,
            @JsonProperty("fileName") String fileName,
            @JsonProperty("mediaType") String mediaType,
            @JsonProperty("size") long size,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("downloadTicket") String downloadTicket,
            @JsonProperty("expiresAt") Instant expiresAt) {
        @Override
        public String toString() {
            return "Download[attachmentId=" + attachmentId + ", seq=" + seq + ", expiresAt=" + expiresAt + "]";
        }
    }

    /** One verified page returned to the standalone local download client. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DownloadChunk(
            @JsonProperty("attachmentId") String attachmentId,
            @JsonProperty("seq") int seq,
            @JsonProperty("offsetBytes") long offsetBytes,
            @JsonProperty("totalBytes") long totalBytes,
            @JsonProperty("size") int size,
            @JsonProperty("data") String data,
            @JsonProperty("mediaType") String mediaType,
            @JsonProperty("fileName") String fileName) {
    }

    public static Begun of(UploadCommands.Begun begun, Function<UploadCommands.BegunFile, String> uploadTickets) {
        return new Begun(
                begun.attachmentId(),
                begun.files().stream().map(f -> new BegunFile(f.seq(), f.uploadId(), uploadTickets.apply(f))).toList(),
                begun.maxChunkBytes(),
                begun.expiresAt());
    }

    /** The answer of {@code artifact_begin}: one upload ticket per file, signed for the author that owns the upload. */
    public static Begun begun(UploadCommands.Begun begun, AttachmentUploadTickets uploads) {
        return of(begun, file -> uploads.issue(begun.owner(), begun.attachmentId(), file.uploadId(), file.size(),
                file.sha256(), begun.expiresAt()).value());
    }

    /** The answer of {@code artifact_read}: the facts of the file and a download ticket for the reader. */
    public static Download download(AttachmentFlow.DownloadMetadata metadata, String attachmentId,
            AttachmentDownloadTickets downloads) {
        var file = metadata.file();
        var ticket = downloads.issue(metadata.reader().value(), attachmentId, file.seq());
        return new Download(attachmentId, file.seq(), file.fileName(), file.mediaType(), file.size(), file.sha256(),
                ticket.value(), ticket.expiresAt());
    }

    /** The answer of {@code artifact_download_chunk}: the page, its bytes in base64. */
    public static DownloadChunk downloadChunk(UploadCommands.Page page) {
        return new DownloadChunk(page.attachmentId(), page.seq(), page.offsetBytes(), page.totalBytes(), page.size(),
                Base64.getEncoder().encodeToString(page.data()), page.mediaType(), page.fileName());
    }

    public static Received of(UploadCommands.Received received) {
        return new Received(received.sequence(), received.received());
    }

    public static Finished of(UploadCommands.Finished finished) {
        return new Finished(finished.attachmentId(), keptFiles(finished.files()));
    }

    public static Status of(UploadCommands.Status status) {
        return new Status(
                status.kind(),
                status.uploadId(),
                status.attachmentId(),
                status.seq(),
                status.state(),
                status.fileName(),
                status.mediaType(),
                status.size(),
                status.sha256(),
                status.expiresAt(),
                status.received(),
                status.sequence(),
                status.files() == null ? null : keptFiles(status.files()));
    }

    private static List<KeptFile> keptFiles(List<UploadCommands.KeptFile> files) {
        return files.stream()
                .map(f -> new KeptFile(f.seq(), f.fileName(), f.mediaType(), f.size(), f.sha256()))
                .toList();
    }

}
