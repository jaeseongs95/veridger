// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;

/** One generation of an agent session and the alias used to display its ledger entries. */
public record LedgerSession(String author, long number, String alias, boolean enabled, boolean deleted,
        long historyAfterId, Instant openedAt) {
}
