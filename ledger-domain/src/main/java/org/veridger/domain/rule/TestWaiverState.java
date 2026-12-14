// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * The life of a waiver of a case: asked by an author (REQUESTED), approved or rejected by a reviewer, no longer in
 * force because the plan moved on (EXPIRED), or taken back by the author (WITHDRAWN).
 */
public enum TestWaiverState implements Token {
    REQUESTED,
    APPROVED,
    REJECTED,
    EXPIRED,
    WITHDRAWN;

    @Override
    public String token() {
        return name();
    }
}
