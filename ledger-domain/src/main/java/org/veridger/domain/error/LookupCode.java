// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Error tokens of category LOOKUP. */
@RequiredArgsConstructor
public enum LookupCode implements ErrorCode {
    NOT_FOUND("error.NOT_FOUND"),
    /** No upload or attachment of this id (an upload or attachment of another author is answered the same way). Argument: the id. */
    ARTIFACT_NOT_FOUND("error.ARTIFACT_NOT_FOUND");

    @Getter
    private final String messageKey;

    @Override
    public ErrorCategory category() {
        return ErrorCategory.LOOKUP;
    }
}
