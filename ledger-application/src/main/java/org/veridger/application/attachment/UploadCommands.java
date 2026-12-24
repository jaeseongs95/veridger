// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Value records exchanged by {@link AttachmentFlow}, {@link UploadService}, MCP tools, and admin panels. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class UploadCommands {

    /**
     * What a signed upload ticket binds a transfer to besides the author and the upload: the attachment and the declared size and
     * SHA-256 of the file. The ticket is signed, so a mismatch with the upload row is not expected; it is checked anyway.
     */
    public record TicketBinding(String attachmentId, long size, String sha256) {
    }

    /** One file declared in an {@code artifact-begin} request. */
    public record BeginFile(@Nullable String fileName, @Nullable String mediaType, long size, @Nullable String sha256) {
    }

    /** Start a multi-file bundle upload. */
    public record Begin(@Nullable String operationKey, @Nullable List<@Nullable BeginFile> files,
            @Nullable String purpose) {
    }

    /** One staged file upload created by {@code artifact-begin}, with the size and SHA-256 the upload is bound to. */
    public record BegunFile(int seq, String uploadId, long size, String sha256) {
    }

    /**
     * Result of {@code artifact-begin}: shared {@code attachmentId} plus ordered per-file {@code uploadId}s;
     * {@code owner} is the author that owns the upload.
     */
    public record Begun(String attachmentId, List<BegunFile> files, int maxChunkBytes, Instant expiresAt,
            String owner) {
    }

    /** Upload one chunk of a staged file. */
    public record Chunk(@Nullable String uploadId, long sequence, @Nullable String data, @Nullable String chunkSha256) {
    }

    /** Acknowledgement of one chunk. */
    public record Received(long sequence, long received) {
    }

    /** Immutable facts of one file inside a finished bundle. */
    public record KeptFile(int seq, String fileName, String mediaType, long size, String sha256) {
    }

    /** Result of {@code artifact-finish}: kept bundle id and ordered file list. */
    public record Finished(String attachmentId, List<KeptFile> files) {
    }

    /**
     * Status answer for either an open upload ({@code kind = "upload"}) or a kept attachment bundle ({@code kind = "attachment"}).
     * Never contains a path or storage key.
     */
    public record Status(
            String kind,
            @Nullable String uploadId,
            String attachmentId,
            @Nullable Integer seq,
            String state,
            @Nullable String fileName,
            @Nullable String mediaType,
            @Nullable Long size,
            @Nullable String sha256,
            @Nullable Instant expiresAt,
            @Nullable Long received,
            @Nullable Long sequence,
            @Nullable List<KeptFile> files) {
    }

    /** One verified plain page of file {@code seq} inside a kept attachment bundle. */
    public record Page(
            String attachmentId,
            int seq,
            long offsetBytes,
            long totalBytes,
            int size,
            byte[] data,
            String mediaType,
            String fileName) {

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Page(String otherAttachmentId, int otherSeq, long otherOffsetBytes,
                    long otherTotalBytes, int otherSize, byte[] otherData, String otherMediaType, String otherFileName)
                    && seq == otherSeq
                    && offsetBytes == otherOffsetBytes
                    && totalBytes == otherTotalBytes
                    && size == otherSize
                    && Objects.equals(attachmentId, otherAttachmentId)
                    && Arrays.equals(data, otherData)
                    && Objects.equals(mediaType, otherMediaType)
                    && Objects.equals(fileName, otherFileName));
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(attachmentId, seq, offsetBytes, totalBytes, size, mediaType, fileName);
            return 31 * result + Arrays.hashCode(data);
        }

        /** The bytes are the content of an attachment: the text of a page names how many there are, never what they are. */
        @Override
        public String toString() {
            return "Page[attachmentId=" + attachmentId + ", seq=" + seq + ", offsetBytes=" + offsetBytes
                    + ", totalBytes=" + totalBytes + ", size=" + size + ", data=" + data.length + " bytes"
                    + ", mediaType=" + mediaType + ", fileName=" + fileName + "]";
        }
    }
}
