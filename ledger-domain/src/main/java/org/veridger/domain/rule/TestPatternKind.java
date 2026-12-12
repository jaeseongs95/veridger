// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * How a selector matches the key of a case: exactly (KEY), by the start of the key (PREFIX), by a glob of * and ?
 * (GLOB), by an engine tag (TAG), or by the start of the source path (PATH). There are no regular expressions.
 */
public enum TestPatternKind implements Token {
    KEY,
    PREFIX,
    GLOB,
    TAG,
    PATH;

    @Override
    public String token() {
        return name();
    }
}
