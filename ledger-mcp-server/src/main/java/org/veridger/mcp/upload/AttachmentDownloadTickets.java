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
 * Short-lived proof that an author requested one file. It is the only credential of {@code GET /attachments/download}:
 * the signing key stays in the server process, and the grants of the author are checked again on every transfer.
 */
@Component
@ConditionalOnAttachments
public class AttachmentDownloadTickets {

    private static final String PURPOSE = "download";
    private static final Duration VALIDITY = Duration.ofMinutes(5);

    private final Clock clock;
    private final SignedTickets signed;

    public AttachmentDownloadTickets(Clock clock, JsonMapper json,
            @Qualifier(LedgerIdConfiguration.RANDOM) SecureRandom random) {
        this.clock = clock;
        this.signed = new SignedTickets(clock, json, random);
    }

    public Ticket issue(String actor, String attachmentId, int seq) {
        long expiry = clock.instant().plus(VALIDITY).getEpochSecond();
        return new Ticket(signed.seal(new Claims(PURPOSE, actor, attachmentId, seq, expiry)),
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

    public record Claims(String purpose, String author, String attachmentId, int seq, long expiry) {
    }
}
