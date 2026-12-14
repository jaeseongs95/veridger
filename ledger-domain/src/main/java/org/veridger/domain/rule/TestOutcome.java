// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * The outcome of one test case in one run: the first attempt passed or a retry passed (PASS, see the flaky flag),
 * failed an assertion (FAIL), broke before it could decide (ERROR), or did not run here (SKIP).
 */
public enum TestOutcome implements Token {
    PASS,
    FAIL,
    ERROR,
    SKIP;

    @Override
    public String token() {
        return name();
    }
}
