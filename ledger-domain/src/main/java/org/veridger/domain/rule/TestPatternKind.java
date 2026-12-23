// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * How a selector matches a test case: by its number (CASE), by the code of a tag (TAG), or by its {@code TEST_CASE_KIND} code
 * (KIND). A case is never selected by the name or the path of its test.
 */
public enum TestPatternKind implements Token {
    CASE,
    TAG,
    KIND;

    @Override
    public String token() {
        return name();
    }
}
