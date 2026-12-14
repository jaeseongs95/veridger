// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * The life of a test run: results are being uploaded (OPEN), all shards are in (SEALED), the results count
 * (PUBLISHED), the upload could not be read (FAILED_IMPORT), or it was given up (ABANDONED).
 */
public enum TestRunState implements Token {
    OPEN,
    SEALED,
    PUBLISHED,
    FAILED_IMPORT,
    ABANDONED;

    @Override
    public String token() {
        return name();
    }
}
