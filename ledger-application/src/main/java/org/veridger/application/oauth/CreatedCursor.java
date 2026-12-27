// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The cursor of a page of the OAuth console lists as the links carry it: an opaque text that holds the creation time and the
 * id of the last row of the page before. A text that is not such a cursor starts the list at its first page.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CreatedCursor {

    private static final String PREFIX = "c1.";
    private static final char SEPARATOR = '\n';

    /** The cursor of the page that follows the row at {@code key}; null when there is no such page. */
    public static @Nullable String encode(@Nullable CreatedPosition key) {
        if (key == null) {
            return null;
        }
        String plain = key.createdAt().toString() + SEPARATOR + key.id();
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /** The place the cursor names; empty for the first page (no cursor, or a text that is not a cursor). */
    public static Optional<CreatedPosition> decode(@Nullable String cursor) {
        if (cursor == null || !cursor.startsWith(PREFIX)) {
            return Optional.empty();
        }
        try {
            // a new decoder reports bytes that are not UTF-8 instead of replacing them
            String plain = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor.substring(PREFIX.length())))).toString();
            int separator = plain.indexOf(SEPARATOR);
            if (separator < 0 || separator == plain.length() - 1) {
                return Optional.empty();
            }
            return Optional.of(new CreatedPosition(Instant.parse(plain.substring(0, separator)), plain.substring(separator + 1)));
        } catch (IllegalArgumentException | CharacterCodingException | DateTimeParseException damaged) {
            return Optional.empty();
        }
    }
}
