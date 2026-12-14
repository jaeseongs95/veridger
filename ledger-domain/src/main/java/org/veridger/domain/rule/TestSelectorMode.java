// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** Whether a selector adds the cases it matches to a scope or takes them out again (INCLUDE selectors apply first). */
public enum TestSelectorMode implements Token {
    INCLUDE,
    EXCLUDE;

    @Override
    public String token() {
        return name();
    }
}
