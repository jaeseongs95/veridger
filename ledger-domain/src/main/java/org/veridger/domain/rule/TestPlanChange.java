// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * How a case changed from the revision before: it joined (ADDED), left (REMOVED), was renamed from or to another key
 * (RENAMED_FROM, RENAMED_TO), or was turned off or on in the source (DISABLED, ENABLED).
 */
public enum TestPlanChange implements Token {
    ADDED,
    REMOVED,
    RENAMED_FROM,
    RENAMED_TO,
    DISABLED,
    ENABLED;

    @Override
    public String token() {
        return name();
    }
}
