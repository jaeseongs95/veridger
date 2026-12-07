// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** The overall result of a verification record. */
public enum VerificationVerdict implements Token {
    PASS,
    FAIL;

    @Override
    public String token() {
        return name();
    }
}
