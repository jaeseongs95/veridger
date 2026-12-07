// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** The outcome of one check item of a verification record; {@code NA} is a check that does not apply. */
public enum CheckOutcome implements Token {
    PASS,
    FAIL,
    NA;

    @Override
    public String token() {
        return name();
    }
}
