// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Base64;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Sha256;

/**
 * Arguments for the five bundle attachment tools sent in server tests. Null fields are omitted from JSON; a non-null
 * {@code hostAttestation} holds the session author id that {@link Attester} signs for the tool call.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AttachmentCalls {

    public static String sha256(byte[] bytes) {
        return Sha256.ofBytes(bytes).hex();
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BeginFile(String fileName, String mediaType, @Nullable Long size, @Nullable String sha256,
            @Nullable String text) {

        public static BeginFile of(String fileName, String mediaType, byte[] body) {
            return new BeginFile(fileName, mediaType, (long) body.length, AttachmentCalls.sha256(body), null);
        }

        /** A file that comes with the call as its text. */
        public static BeginFile ofText(String fileName, String text) {
            return new BeginFile(fileName, "text/markdown", null, null, text);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Begin(@Nullable String operationKey, List<BeginFile> files, @Nullable String purpose,
            @JsonProperty("_hostAttestation") @Nullable String hostAttestation) {

        public static Begin of(@Nullable String operationKey, String fileName, String mediaType, byte[] body,
                @Nullable String author) {
            return new Begin(operationKey, List.of(BeginFile.of(fileName, mediaType, body)), null, author);
        }

        public static Begin ofBundle(@Nullable String operationKey, List<BeginFile> files, @Nullable String author) {
            return new Begin(operationKey, files, null, author);
        }

        public Begin withOperationKey(String key) {
            return new Begin(key, files, purpose, hostAttestation);
        }

        public Begin withPurpose(String newPurpose) {
            return new Begin(operationKey, files, newPurpose, hostAttestation);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Chunk(String uploadId, Long sequence, String data, String chunkSha256,
            @JsonProperty("_hostAttestation") @Nullable String hostAttestation) {

        public static Chunk of(String uploadId, long sequence, byte[] bytes, @Nullable String author) {
            return new Chunk(uploadId, sequence, Base64.getEncoder().encodeToString(bytes),
                    AttachmentCalls.sha256(bytes), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Finish(@Nullable String attachmentId,
            @JsonProperty("_hostAttestation") @Nullable String hostAttestation) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Status(@Nullable String uploadId, @Nullable String attachmentId,
            @JsonProperty("_hostAttestation") @Nullable String hostAttestation) {

        public static Status ofUpload(String uploadId, @Nullable String author) {
            return new Status(uploadId, null, author);
        }

        public static Status ofAttachment(String attachmentId, @Nullable String author) {
            return new Status(null, attachmentId, author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Read(String attachmentId, @Nullable Integer seq,
            @JsonProperty("_hostAttestation") @Nullable String hostAttestation) {

        public static Read of(String attachmentId, @Nullable String author) {
            return new Read(attachmentId, null, author);
        }
    }
}
