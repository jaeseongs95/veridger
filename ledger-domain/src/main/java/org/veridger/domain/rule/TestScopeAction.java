// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.veridger.domain.value.Token;

/** What a change of the test scope of an issue or a task does: it adds a selector or takes one away. */
public enum TestScopeAction implements Token {
    ADD,
    REMOVE;

    @Override
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }
}
