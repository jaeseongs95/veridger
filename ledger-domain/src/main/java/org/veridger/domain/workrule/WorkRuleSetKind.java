// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import org.veridger.domain.value.Token;

/** Kind of work rule set: automatically owned by one project, or a shared set created by the owner. */
public enum WorkRuleSetKind implements Token {
    PROJECT,
    SHARED;

    @Override
    public String token() {
        return name();
    }
}
