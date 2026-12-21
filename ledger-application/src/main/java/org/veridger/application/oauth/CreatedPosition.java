// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.CreatedKey;

/**
 * The place a page of a console list (newest first) starts after: the creation time and the id of the last row of the page
 * before (rows created at the same time are in the order of their ids).
 *
 * @param createdAt the creation time of the last row of the page before
 * @param id        the id of that row
 */
public record CreatedPosition(Instant createdAt, String id) {

    /** The place as the repositories read it; {@code null} (the first page) stays {@code null}. */
    static @Nullable CreatedKey key(@Nullable CreatedPosition position) {
        return position == null ? null : new CreatedKey(position.createdAt(), position.id());
    }
}
