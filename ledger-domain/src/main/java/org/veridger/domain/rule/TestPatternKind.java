// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * How a selector matches a test case: by exact {@code test_ref} (KEY), prefix of {@code test_ref} (PREFIX),
 * glob of * and ? on {@code test_ref} (GLOB), engine tag (TAG), source path prefix (PATH), or exact
 * {@code TEST_CASE_KIND} code (KIND, supporting manual cases too). There are no regular expressions.
 */
public enum TestPatternKind implements Token {
    KEY,
    PREFIX,
    GLOB,
    TAG,
    PATH,
    KIND;

    @Override
    public String token() {
        return name();
    }
}
