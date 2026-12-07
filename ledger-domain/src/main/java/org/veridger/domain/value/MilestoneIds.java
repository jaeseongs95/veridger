// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The rule of a milestone id given by a caller ({@code milestone_id}): the id of a milestone is the key the ledger made for it
 * (a UUID, or a composite id of an upgraded installation), at most as long as the column ({@code VARCHAR(200)}, counted in
 * characters as the database counts them) and without control characters. The id is compared as it is: it is never stripped.
 */
public final class MilestoneIds {

    /** The length of {@code milestone.id}, in characters (code points). */
    public static final int MAX_LENGTH = 200;

    /** The field name of a milestone id in requests. */
    public static final String FIELD = "milestone_id";

    private MilestoneIds() {
    }

    /** The id given as {@link #FIELD}, or a validation failure when it is blank, too long or holds a control character. */
    public static String required(String raw) {
        return required(FIELD, raw);
    }

    /** The id given as {@code field}, or a validation failure when it is blank, too long or holds a control character. */
    public static String required(String field, String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        if (raw.codePointCount(0, raw.length()) > MAX_LENGTH) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, String.valueOf(MAX_LENGTH));
        }
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isISOControl(raw.charAt(i))) {
                throw ValidationException.invalid(field, ValidationReason.MUST_MATCH,
                        "printable characters without control characters");
            }
        }
        return raw;
    }

    /** The id given as {@link #FIELD}, or {@code null} when none (or a blank one) is given. */
    public static String optional(String raw) {
        return raw == null || raw.isBlank() ? null : required(raw);
    }
}
