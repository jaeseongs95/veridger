// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Through which tool family a change arrives; only the reviewer channel may record verifications. */
@RequiredArgsConstructor
public enum Channel {
    AUTHOR("ledger_author"), REVIEWER("ledger_reviewer"), ADMIN("ledger_admin");

    /** The value recorded in the {@code login} column of history and receipts. */
    @Getter
    private final String login;

    /** Whether a change through this channel may record a verification. */
    public boolean mayVerify() {
        return this == REVIEWER;
    }
}
