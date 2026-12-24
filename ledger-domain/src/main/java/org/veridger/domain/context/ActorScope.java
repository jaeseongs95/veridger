// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.context;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.value.ActorId;

/**
 * The actor of the current request, carried by a {@link ScopedValue} so it cannot leak between calls and is
 * unbound after the call. Auditing ({@code created_by}) reads it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ActorScope {

    public static final ScopedValue<ActorId> CURRENT = ScopedValue.newInstance();
}
