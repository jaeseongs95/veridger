// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** Execution priority of a test case: P1 (high), P2 (medium), or P3 (low). */
public enum TestCasePriority implements Token {
    P1,
    P2,
    P3;

    @Override
    public String token() {
        return name();
    }
}
