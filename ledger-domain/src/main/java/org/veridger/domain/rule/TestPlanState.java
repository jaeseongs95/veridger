// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * The state of a revision of the plan of a milestone: built from an upload that is not complete yet (STAGING), in
 * force (PUBLISHED), waiting for a reviewer because it shrinks a scope or removes many cases (HELD), or turned down by
 * a reviewer (ABANDONED).
 */
public enum TestPlanState implements Token {
    STAGING,
    PUBLISHED,
    HELD,
    ABANDONED;

    @Override
    public String token() {
        return name();
    }
}
