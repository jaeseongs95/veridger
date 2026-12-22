// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.archfixture;

import java.util.function.Predicate;

/**
 * A class that does what the security package must never do: it compares a token with {@code String.equals}. It
 * exists only so that the architecture rule against that comparison can be shown to fail.
 */
public final class LeakyTokenCheck implements Predicate<String> {

    private final String expected;

    public LeakyTokenCheck(String expected) {
        this.expected = expected;
    }

    @Override
    public boolean test(String presented) {
        return expected.equals(presented);
    }
}
