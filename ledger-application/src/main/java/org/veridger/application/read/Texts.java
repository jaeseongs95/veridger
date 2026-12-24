// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** The one meaning of a blank text in a filter of a read call (the filter is not given), and of a NULL long text (it is empty). */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Texts {

    /**
     * The text of a field that may be empty: the row holds NULL for it (no column holds {@code ''}), and the tools show
     * {@code ""} again (a pure function of its argument).
     */
    static String orEmpty(@Nullable String text) {
        return text == null ? "" : text;
    }

    /** The text, or null when it is null or blank (a pure function of its argument). */
    static @Nullable String nullIfBlank(@Nullable String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
