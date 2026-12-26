// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.oauth.CreatedCursor;
import org.veridger.application.oauth.CreatedPosition;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The {@code cursor} parameter of the OAuth lists. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OAuthListCursor {

    /**
     * The place the page starts after; null (the first page) without a cursor. The console starts over at a cursor it cannot
     * read; a client that follows the cursors would read the first page again and again, so here it is refused.
     */
    static @Nullable CreatedPosition after(@Nullable String cursor) {
        if (cursor == null) {
            return null;
        }
        return CreatedCursor.decode(cursor)
                .orElseThrow(() -> ValidationException.invalid("cursor", ValidationReason.CURSOR_DAMAGED));
    }
}
