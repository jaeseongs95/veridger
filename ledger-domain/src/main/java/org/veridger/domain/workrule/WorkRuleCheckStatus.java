// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import org.veridger.domain.value.Token;

/** Closed set of per-rule check statuses rendered in verification and target detail views. */
public enum WorkRuleCheckStatus implements Token {
    PASS,
    NA,
    WAIVED,
    STALE_VER,
    MISSING;

    @Override
    public String token() {
        return name();
    }
}
