// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/** Through which tool family a change arrives; only the reviewer channel may record verifications. */
public enum Channel {
    AUTHOR("ledger_author"), REVIEWER("ledger_reviewer"), ADMIN("ledger_admin");

    private final String login;

    Channel(String login) {
        this.login = login;
    }

    /** The value recorded in the {@code login} column of history and receipts. */
    public String login() {
        return login;
    }

    /** Whether a change through this channel may record a verification. */
    public boolean mayVerify() {
        return this == REVIEWER;
    }
}
