// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * What a waiver of a case lets pass: a failure or error (FAIL), a skip (SKIP), a case that passes only on retries
 * (FLAKY), or a case that was not run (NOT_RUN).
 */
public enum TestWaiverKind implements Token {
    FAIL,
    SKIP,
    FLAKY,
    NOT_RUN;

    @Override
    public String token() {
        return name();
    }
}
