// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

/**
 * An error token of the external contract (MCP tool error code, admin ProblemDetail code). Every code enum
 * belongs to exactly one {@link ErrorCategory}; the constant name is the token.
 */
public sealed interface ErrorCode
        permits TrustCode, ValidationCode, TransitionCode, ConflictCode, LookupCode, AdminCode, InfrastructureCode {

    /** The constant name, which is the contract token. */
    String name();

    ErrorCategory category();

    default String token() {
        return name();
    }

    /** Message bundle key of this code. */
    String messageKey();
}
