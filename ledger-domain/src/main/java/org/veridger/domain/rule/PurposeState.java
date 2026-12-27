// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * Where a purpose of a project stands. An agent proposes it, and only the owner confirms it: a proposal is no standard that work is
 * judged by. A confirmed purpose that the product no longer serves is retired by the owner and kept for the history.
 */
public enum PurposeState implements Token {
    PROPOSED,
    CONFIRMED,
    RETIRED;

    @Override
    public String token() {
        return name();
    }
}
