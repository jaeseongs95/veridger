// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import org.veridger.domain.value.Token;

/** Lifecycle state of a work rule proposal. */
public enum WorkRuleProposalState implements Token {
    PENDING,
    ACCEPTED,
    REJECTED;

    @Override
    public String token() {
        return name();
    }
}
