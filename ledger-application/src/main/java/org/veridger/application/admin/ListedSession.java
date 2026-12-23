// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.model.LedgerSession;

/**
 * A session as the grants list shows it: the latest generation of its author, the latest use of a grant of that generation,
 * the earliest end of a live grant of the author, and the key the alias order sorts it by.
 *
 * @param session        the latest generation of the author
 * @param lastUsedAt     the latest use of a grant of the generation, or {@code null} when none was used
 * @param earliestExpiry the earliest end of a live grant, or {@code null} when none ends
 * @param aliasKey       the alias in lower case, or the author where there is no alias
 */
public record ListedSession(LedgerSession session, @Nullable Instant lastUsedAt, @Nullable Instant earliestExpiry,
        String aliasKey) {
}
