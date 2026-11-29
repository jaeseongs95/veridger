// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Proof that an author staged one file with {@code artifact_begin}. It is the only credential of
 * {@code POST /attachments/upload-chunk} and {@code GET /attachments/upload-chunk}, and it is bound to the author, the
 * attachment, the upload, and the declared size and SHA-256 of that one file. The upload session itself expires after
 * its last chunk; the ticket outlives the session by a fixed grace only, so that a transfer that keeps sending never
 * runs into the ticket first.
 */
@Component
@ConditionalOnAttachments
public class AttachmentUploadTickets {

    private static final String PURPOSE = "upload";
    private static final Duration GRACE = Duration.ofHours(1);

    private final SignedTickets signed;

    public AttachmentUploadTickets(Clock clock, JsonMapper json) {
        this.signed = new SignedTickets(clock, json);
    }

    /** @param sessionExpiresAt when the staged upload expires if no chunk arrives (the ticket outlives it by the grace) */
    public Ticket issue(String author, String attachmentId, String uploadId, long size, String sha256,
            Instant sessionExpiresAt) {
        long expiry = sessionExpiresAt.plus(GRACE).getEpochSecond();
        return new Ticket(signed.seal(new Claims(PURPOSE, author, attachmentId, uploadId, size, sha256, expiry)),
                Instant.ofEpochSecond(expiry));
    }

    public Optional<Claims> verify(String ticket) {
        return signed.open(ticket, Claims.class, Claims::expiry).filter(claims -> PURPOSE.equals(claims.purpose()));
    }

    public record Ticket(String value, Instant expiresAt) {

        @Override
        public String toString() {
            return "Ticket[expiresAt=" + expiresAt + "]";
        }
    }

    public record Claims(String purpose, String author, String attachmentId, String uploadId, long size, String sha256,
            long expiry) {
    }
}
