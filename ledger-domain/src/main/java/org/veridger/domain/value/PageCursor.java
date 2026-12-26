// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Position after the last row of a page: the sort key, if the row has one, and the id, for one kind of list. The
 * encoded form is opaque and carries a short checksum, so any damage is detected; it holds no more than a
 * position, so a hand-made cursor can only move the position of the reader who made it. A sort key and an id are texts of a stored
 * row, which may be older than the rules on the characters of a text, so only the line feed that parts the fields is refused.
 */
public record PageCursor(Kind kind, @Nullable String sortKey, String id) {

    /** The list a cursor belongs to; a cursor of another list is rejected. */
    public enum Kind {
        ISSUES, SPECS, TASKS, CRITERIA, HISTORY, SEARCH, ATTENTION, PROJECTS, CODES, DELIVERABLES, ADRS, VERIFICATIONS, TESTS,
        MILESTONE_ITEMS
    }

    private static final String PATH = "cursor";

    public PageCursor(@Nullable Kind kind, @Nullable String sortKey, @Nullable String id) {
        if (kind == null || id == null || id.isEmpty() || id.indexOf('\n') >= 0
                || (sortKey != null && sortKey.indexOf('\n') >= 0)) {
            throw ValidationException.invalid(PATH, ValidationReason.NOT_A_VALID_POSITION);
        }
        this.kind = kind;
        this.sortKey = sortKey;
        this.id = id;
    }

    public String encode() {
        String payload = kind.name() + "\n" + (sortKey == null ? "" : sortKey) + "\n" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "." + checksum(payload);
    }

    public static PageCursor decode(@Nullable String token, Kind expected) {
        if (token == null) {
            throw ValidationException.invalid(PATH, ValidationReason.REQUIRED);
        }
        int dot = token.lastIndexOf('.');
        if (dot < 1) {
            throw ValidationException.invalid(PATH, ValidationReason.CURSOR_DAMAGED);
        }
        String payload;
        try {
            // a new decoder reports a malformed byte, where a String would put U+FFFD in its place
            payload = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(token.substring(0, dot)))).toString();
        } catch (IllegalArgumentException | CharacterCodingException e) {
            throw ValidationException.invalid(PATH, ValidationReason.CURSOR_DAMAGED, e);
        }
        if (!Objects.equals(checksum(payload), token.substring(dot + 1))) {
            throw ValidationException.invalid(PATH, ValidationReason.CURSOR_DAMAGED);
        }
        int first = payload.indexOf('\n');
        int second = first < 0 ? -1 : payload.indexOf('\n', first + 1);
        if (second < 0 || payload.indexOf('\n', second + 1) >= 0) {
            throw ValidationException.invalid(PATH, ValidationReason.CURSOR_DAMAGED);
        }
        String[] parts = {payload.substring(0, first), payload.substring(first + 1, second),
            payload.substring(second + 1)};
        Kind kind = Arrays.stream(Kind.values()).filter(candidate -> Objects.equals(candidate.name(), parts[0])).findFirst()
                .orElseThrow(() -> ValidationException.invalid(PATH, ValidationReason.CURSOR_DAMAGED));
        if (kind != expected) {
            throw ValidationException.invalid(PATH, ValidationReason.CURSOR_OTHER_LIST);
        }
        return new PageCursor(kind, parts[1].isEmpty() ? null : parts[1], parts[2]);
    }

    private static String checksum(String payload) {
        return Sha256.ofText(payload).hex().substring(0, 8);
    }
}
