// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * Where a call on an uploaded test file stands that the server accepted and carries out by itself: it waits for its turn
 * (WAITING), is being carried out (RUNNING), or is over with an answer (DONE) or a refusal (REFUSED).
 */
public enum TestJobState implements Token {
    WAITING,
    RUNNING,
    DONE,
    REFUSED;

    @Override
    public String token() {
        return name();
    }
}
