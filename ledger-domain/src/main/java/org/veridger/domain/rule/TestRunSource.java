// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** Who uploaded a test run: a host-attested local session, an OAuth user, or a CI credential. */
public enum TestRunSource implements Token {
    LOCAL,
    OAUTH,
    CI;

    @Override
    public String token() {
        return name();
    }
}
