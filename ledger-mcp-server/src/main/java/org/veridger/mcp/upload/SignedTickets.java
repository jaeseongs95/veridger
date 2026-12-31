// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.function.ToLongFunction;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.attachment.ConditionalOnAttachments;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signs and opens {@code base64url(json).base64url(hmac)} tickets with a key that is made at random for this instance and
 * never leaves the server process. The bean is a prototype: each kind of ticket gets its own instance and so its own key, and a
 * ticket of one kind never verifies as another.
 * A ticket is opened only in the one text that {@link #seal} writes: both parts must be canonical base64url (no padding, no
 * stray bits in the last character), so no second text of the same bytes passes for it.
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@ConditionalOnAttachments
public final class SignedTickets {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int MAX_TOKEN_LENGTH = 2048;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final Clock clock;
    private final JsonMapper json;
    private final SecretKeySpec key;

    public SignedTickets(Clock clock, JsonMapper json, @Qualifier(LedgerIdConfiguration.RANDOM) SecureRandom random) {
        this.clock = clock;
        this.json = json;
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        this.key = new SecretKeySpec(secret, ALGORITHM);
    }

    String seal(Object claims) {
        byte[] payload = json.writeValueAsBytes(claims);
        return ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(signature(payload));
    }

    /** The claims of a ticket this instance signed that has not expired; empty for anything else. */
    <T> Optional<T> open(@Nullable String ticket, Class<T> type, ToLongFunction<T> expiry) {
        if (ticket == null || ticket.length() > MAX_TOKEN_LENGTH) {
            return Optional.empty();
        }
        int split = ticket.indexOf('.');
        if (split < 1) {
            return Optional.empty();
        }
        try {
            Optional<byte[]> payload = canonical(ticket.substring(0, split));
            Optional<byte[]> presented = canonical(ticket.substring(split + 1));
            if (payload.isEmpty() || presented.isEmpty()
                    || !MessageDigest.isEqual(signature(payload.orElseThrow()), presented.orElseThrow())) {
                return Optional.empty();
            }
            T claims = json.readValue(payload.orElseThrow(), type);
            return clock.instant().getEpochSecond() < expiry.applyAsLong(claims)
                    ? Optional.of(claims) : Optional.empty();
        } catch (IllegalArgumentException | JacksonException invalid) {
            return Optional.empty();
        }
    }

    /** The bytes of {@code part} when it is their canonical base64url text, the one {@link #seal} writes; empty otherwise. */
    private static Optional<byte[]> canonical(String part) {
        byte[] bytes = DECODER.decode(part);
        return Objects.equals(part, ENCODER.encodeToString(bytes)) ? Optional.of(bytes) : Optional.empty();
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
