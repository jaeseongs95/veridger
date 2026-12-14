// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/**
 * The life of an uploaded file of test results or a test manifest: its bytes are arriving or wait to be read (STAGED), it was
 * read and published (PARSED), it could not be read (FAILED), or its bytes were deleted after the retention (PURGED). The row
 * itself, with the SHA-256 and the parser version, is kept for good.
 */
public enum TestIngestState implements Token {
    STAGED,
    PARSED,
    FAILED,
    PURGED;

    @Override
    public String token() {
        return name();
    }
}
