// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;

/** One generation of an agent session and the alias used to display its ledger entries. */
public record LedgerSession(String author, long number, String alias, Flag useYn, Flag delYn,
        long historyAfterId, Instant openedAt) {

    public boolean enabled() {
        return useYn == Flag.YES;
    }

    public boolean deleted() {
        return delYn == Flag.YES;
    }

    public enum Flag {
        YES, NO;

        public static Flag of(boolean set) {
            return set ? YES : NO;
        }
    }
}
