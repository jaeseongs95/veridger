// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The cursor of a page of the grants list as the links carry it: an opaque text that holds the order it was made for, the
 * value of the order and the author of the last session of the page before. A cursor that is not one of these (the author
 * that earlier editions used, a damaged text, or the cursor of another order) starts the list at its first page: a link
 * that was kept is never refused.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SessionCursor {

    private static final String PREFIX = "s2.";
    private static final char SEPARATOR = '\n';
    private static final char TEXT = 't';
    private static final char TIME = 'i';
    private static final char NONE = 'n';

    /** The cursor of the page that follows the session at {@code key} in {@code sort}. */
    public static String encode(SessionListSort sort, SessionListKey key) {
        String value;
        if (sort == SessionListSort.ALIAS) {
            value = TEXT + key.text();
        } else {
            value = key.time() == null ? String.valueOf(NONE) : TIME + key.time().toString();
        }
        String plain = sort.name() + SEPARATOR + value + SEPARATOR + key.author();
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /** The place the cursor names in {@code sort}; empty for the first page (no cursor, or one that is not of this order). */
    public static Optional<SessionListKey> decode(@Nullable String cursor, SessionListSort sort) {
        if (cursor == null || !cursor.startsWith(PREFIX)) {
            return Optional.empty();
        }
        String plain;
        try {
            // a new decoder reports bytes that are not UTF-8 instead of replacing them
            plain = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor.substring(PREFIX.length())))).toString();
        } catch (IllegalArgumentException | CharacterCodingException damaged) {
            return Optional.empty();
        }
        int first = plain.indexOf(SEPARATOR);
        int last = plain.lastIndexOf(SEPARATOR);
        if (first < 0 || last <= first || !Objects.equals(sort.name(), plain.substring(0, first))) {
            return Optional.empty();
        }
        String value = plain.substring(first + 1, last);
        String author = plain.substring(last + 1);
        if (value.isEmpty() || author.isEmpty()) {
            return Optional.empty();
        }
        return key(sort, value, author);
    }

    private static Optional<SessionListKey> key(SessionListSort sort, String value, String author) {
        char kind = value.charAt(0);
        if (sort == SessionListSort.ALIAS) {
            return kind == TEXT ? Optional.of(new SessionListKey(value.substring(1), null, author)) : Optional.empty();
        }
        if (kind == NONE && value.length() == 1) {
            return Optional.of(new SessionListKey(null, null, author));
        }
        if (kind != TIME) {
            return Optional.empty();
        }
        try {
            return Optional.of(new SessionListKey(null, Instant.parse(value.substring(1)), author));
        } catch (DateTimeParseException damaged) {
            return Optional.empty();
        }
    }
}
