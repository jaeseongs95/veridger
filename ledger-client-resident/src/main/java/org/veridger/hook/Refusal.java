// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Why a ledger call is denied. The wording is shown to the user by the host. */
@RequiredArgsConstructor
enum Refusal {
    MALFORMED_INPUT("ledger: hook input must be valid JSON"),
    ARGUMENTS_NOT_OBJECT("ledger: tool arguments must be an object"),
    ARGUMENTS_NOT_JSON_OBJECT("ledger: Arguments must contain a JSON object"),
    RESERVED_FIELD("ledger: _hostAttestation is reserved for the host hook; omit it from the tool arguments"),
    HOST_ID_INVALID("ledger: a valid host session id is required (1 to 128 characters of A-Z a-z 0-9 . _ -)"),
    OPERATION_KEY_INVALID("ledger: operationKey must be a text (or null or omitted) so that the host hook can attest it"),
    ARGUMENTS_NOT_SIGNABLE("ledger: the tool arguments cannot be signed: RFC 8785 refuses a number that is not a finite IEEE 754 double (for example 1e999) and text with an unpaired surrogate"),
    HOST_KEY_UNAVAILABLE(
            "ledger: the host key of this PC cannot be used (see the key folder and its permissions; hook command host-key <server>)");

    @Getter(AccessLevel.PACKAGE)
    private final String message;
}
