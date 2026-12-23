// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

/** Error tokens of category VALIDATION. */
public enum ValidationCode implements ErrorCode {
    VALIDATION_FAILED("error.VALIDATION_FAILED"),
    REASON_INVALID("error.REASON_INVALID"),
    CODE_REQUIRED("error.CODE_REQUIRED"),
    CODE_INVALID("error.CODE_INVALID"),
    ID_PREFIX_MISMATCH("error.ID_PREFIX_MISMATCH"),
    /** An explicit issue, spec or task id whose number is above the next number of the project. Arguments: the id, the next id. */
    ID_NUMBER_AHEAD("error.ID_NUMBER_AHEAD"),
    /** An upload purpose that the ledger does not support (it supports only evidence). Argument: the purpose. */
    ARTIFACT_UNSUPPORTED_PURPOSE("error.ARTIFACT_UNSUPPORTED_PURPOSE");

    private final String messageKey;

    ValidationCode(String messageKey) {
        this.messageKey = messageKey;
    }

    @Override
    public ErrorCategory category() {
        return ErrorCategory.VALIDATION;
    }

    @Override
    public String messageKey() {
        return messageKey;
    }
}
