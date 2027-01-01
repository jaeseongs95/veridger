// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;

/** Links (or unlinks) two entities; the kind is a token of {@link org.veridger.domain.rule.LinkKind} or a relation code. */
public record LinkCommand(@Nullable String operationKey, @Nullable String kind, @Nullable String a, @Nullable String b,
        @Nullable String reason, @Nullable Boolean remove)
        implements WriteCommand {
}
