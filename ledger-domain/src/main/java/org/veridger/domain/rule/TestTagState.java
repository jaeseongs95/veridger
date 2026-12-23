// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * State of a tag of the test cases of a project ({@code test_tag.state}). A retired tag stays on the cases and in the scope
 * selectors that have it, and is given to no other.
 */
public enum TestTagState implements Token {
    ACTIVE,
    RETIRED;

    @Override
    public String token() {
        return name();
    }
}
