// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import org.veridger.domain.value.Token;

/** Obligation strength of a project work rule. */
public enum WorkRuleLevel implements Token {
    MUST,
    SHOULD,
    MAY;

    @Override
    public String token() {
        return name();
    }
}
