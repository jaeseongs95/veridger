// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Short-lived proof that an attested session requested one file. The signing key stays in the server process. */
@Component
@ConditionalOnAttachments
public class AttachmentDownloadTickets {

    private static final String ALGORITHM = "HmacSHA256";
    private static final Duration VALIDITY = Duration.ofMinutes(5);
    private static final int MAX_TOKEN_LENGTH = 2048;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final Clock clock;
    private final JsonMapper json;
    private final SecretKeySpec key;

    public AttachmentDownloadTickets(Clock clock, JsonMapper json) {
        this.clock = clock;
        this.json = json;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        this.key = new SecretKeySpec(secret, ALGORITHM);
    }

    public Ticket issue(String actor, String attachmentId, int seq) {
        long expiry = clock.instant().plus(VALIDITY).getEpochSecond();
        byte[] payload = json.writeValueAsBytes(new Claims(actor, attachmentId, seq, expiry));
        String value = ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(signature(payload));
        return new Ticket(value, Instant.ofEpochSecond(expiry));
    }

    public Optional<Claims> verify(String ticket) {
        if (ticket == null || ticket.length() > MAX_TOKEN_LENGTH) {
            return Optional.empty();
        }
        int split = ticket.indexOf('.');
        if (split < 1) {
            return Optional.empty();
        }
        try {
            byte[] payload = DECODER.decode(ticket.substring(0, split));
            byte[] presented = DECODER.decode(ticket.substring(split + 1));
            if (!MessageDigest.isEqual(signature(payload), presented)) {
                return Optional.empty();
            }
            Claims claims = json.readValue(payload, Claims.class);
            return clock.instant().getEpochSecond() < claims.expiry() ? Optional.of(claims) : Optional.empty();
        } catch (IllegalArgumentException | JacksonException invalid) {
            return Optional.empty();
        }
    }

    private byte[] signature(byte[] bytes) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(bytes);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-256 unavailable", unavailable);
        }
    }

    public record Ticket(String value, Instant expiresAt) {

        @Override
        public String toString() {
            return "Ticket[expiresAt=" + expiresAt + "]";
        }
    }

    public record Claims(String author, String attachmentId, int seq, long expiry) {
    }
}
