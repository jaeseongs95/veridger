// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The rule of a milestone id given by a caller ({@code milestone_id}): the id of a milestone is the key the ledger made for it
 * (a UUID, or a composite id of an upgraded installation), at most as long as the column ({@code VARCHAR(200)}, counted in
 * characters as the database counts them). It holds no character that a one-line text field may not hold (control, format and
 * bidirectional, unassigned, private-use: {@link VisibleText#firstDisallowed}) and has a visible glyph. The id is compared as it
 * is: it is never stripped or normalized.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MilestoneIds {

    /** The length of {@code milestone.id}, in characters (code points). */
    public static final int MAX_LENGTH = 200;

    /** The field name of a milestone id in requests. */
    public static final String FIELD = "milestone_id";

    /** The id given as {@link #FIELD}, or a validation failure when it is blank, too long or holds a control character. */
    public static String required(@Nullable String raw) {
        return required(FIELD, raw);
    }

    /**
     * The id given as {@code field}, or a validation failure: CONTAINS_CONTROL_CHAR when it holds a character a one-line text
     * field may not hold, REQUIRED when it has no visible glyph, MUST_BE_AT_MOST_CHARS when it is too long.
     */
    public static String required(String field, @Nullable String raw) {
        if (raw == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        int bad = VisibleText.firstDisallowed(raw, false);
        if (bad >= 0) {
            throw ValidationException.invalid(field, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
        }
        if (!VisibleText.hasVisibleGlyph(raw)) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        if (raw.codePointCount(0, raw.length()) > MAX_LENGTH) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, String.valueOf(MAX_LENGTH));
        }
        return raw;
    }

    /**
     * The id given as {@link #FIELD}, or {@code null} when none with a visible glyph is given; a character it may not hold
     * is refused as by {@link #required(String)}.
     */
    public static @Nullable String optional(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (VisibleText.firstDisallowed(raw, false) < 0 && !VisibleText.hasVisibleGlyph(raw)) {
            return null;
        }
        return required(raw);
    }
}
