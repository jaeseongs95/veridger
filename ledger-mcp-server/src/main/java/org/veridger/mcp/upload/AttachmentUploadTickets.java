// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.attachment.ConditionalOnAttachments;
import tools.jackson.databind.json.JsonMapper;

/**
 * Proof that an author staged one file with {@code artifact_begin}. It is the only credential of
 * {@code POST /attachments/upload-chunk} and {@code GET /attachments/upload-chunk}, and it is bound to the author, the
 * attachment, the upload, and the declared size and SHA-256 of that one file.
 *
 * <p>Two expiries apply. The upload session slides: it expires when no chunk arrives for the upload TTL, and every chunk
 * extends it, which the server checks on every chunk (409 {@code ARTIFACT_EXPIRED}). The ticket does not slide: its expiry is
 * fixed when it is issued, at the session expiry of that moment plus one hour. A transfer that runs longer than that (about 70
 * minutes after the {@code artifact_begin} that issued the ticket, even though the session is alive) stops with 403. Calling
 * {@code artifact_begin} again with the same {@code operationKey} and files is the way on: it answers the same upload ids
 * with new tickets that run from the current session expiry, and the transfer resumes from the position the server holds.
 */
@Component
@ConditionalOnAttachments
public class AttachmentUploadTickets {

    private static final String PURPOSE = "upload";
    private static final Duration GRACE = Duration.ofHours(1);

    private final SignedTickets signed;

    public AttachmentUploadTickets(Clock clock, JsonMapper json,
            @Qualifier(LedgerIdConfiguration.RANDOM) SecureRandom random) {
        this.signed = new SignedTickets(clock, json, random);
    }

    /** @param sessionExpiresAt when the staged upload expires if no chunk arrives (the ticket outlives it by the grace) */
    public Ticket issue(String author, String attachmentId, String uploadId, long size, String sha256,
            Instant sessionExpiresAt) {
        long expiry = sessionExpiresAt.plus(GRACE).getEpochSecond();
        return new Ticket(signed.seal(new Claims(PURPOSE, author, attachmentId, uploadId, size, sha256, expiry)),
                Instant.ofEpochSecond(expiry));
    }

    public Optional<Claims> verify(@Nullable String ticket) {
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
