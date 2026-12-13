// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import org.veridger.domain.value.Token;

/** Action of a work rule draft or proposal. */
public enum WorkRuleDraftAction implements Token {
    ADD,
    CHANGE,
    RETIRE;

    @Override
    public String token() {
        return name();
    }
}
