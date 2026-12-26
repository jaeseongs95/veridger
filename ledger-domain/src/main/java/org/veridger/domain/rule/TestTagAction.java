// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.veridger.domain.value.Token;

/** What an operation does to a tag of the test cases of a project. */
public enum TestTagAction implements Token {
    CREATE,
    RENAME,
    RETIRE,
    RESTORE;

    @Override
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }
}
