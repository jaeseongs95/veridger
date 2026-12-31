// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.veridger.domain.value.Token;

/**
 * What a change of the links of a record to the test cases that check it does: it adds a link, takes one away, or carries one to
 * another item of the record when the text of the item it checked changed.
 */
public enum TestLinkAction implements Token {
    ADD,
    REMOVE,
    CARRY;

    @Override
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }
}
