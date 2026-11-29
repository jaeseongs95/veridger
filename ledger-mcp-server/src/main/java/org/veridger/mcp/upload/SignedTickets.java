// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Optional;
import java.util.function.ToLongFunction;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signs and opens {@code base64url(json).base64url(hmac)} tickets with a key that is made at random for this instance and
 * never leaves the server process. Each kind of ticket owns one instance, so a ticket of one kind never verifies as another.
 */
final class SignedTickets {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int MAX_TOKEN_LENGTH = 2048;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final Clock clock;
    private final JsonMapper json;
    private final SecretKeySpec key;

    SignedTickets(Clock clock, JsonMapper json) {
        this.clock = clock;
        this.json = json;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        this.key = new SecretKeySpec(secret, ALGORITHM);
    }

    String seal(Object claims) {
        byte[] payload = json.writeValueAsBytes(claims);
        return ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(signature(payload));
    }

    /** The claims of a ticket this instance signed that has not expired; empty for anything else. */
    <T> Optional<T> open(String ticket, Class<T> type, ToLongFunction<T> expiry) {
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
            T claims = json.readValue(payload, type);
            return claims != null && clock.instant().getEpochSecond() < expiry.applyAsLong(claims)
                    ? Optional.of(claims) : Optional.empty();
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
}
