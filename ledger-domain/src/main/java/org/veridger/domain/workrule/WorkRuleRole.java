// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;

/** Target role to which a work rule applies. */
public enum WorkRuleRole implements Token {
    AUTHOR,
    REVIEWER,
    ALL;

    @Override
    public String token() {
        return name();
    }

    /** Whether this rule applies to an author completing work. */
    public boolean appliesToAuthor() {
        return this == AUTHOR || this == ALL;
    }

    /** Whether this rule matches a role filter. */
    public boolean matchesFilter(@Nullable WorkRuleRole filter) {
        return filter == null || this == ALL || this == filter;
    }
}
