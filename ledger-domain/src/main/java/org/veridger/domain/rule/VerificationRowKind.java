// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Closed set of row kinds returned by the verification list (either a verification record or a waived completion). */
public enum VerificationRowKind {
    VERIFICATION("verification"),
    WAIVER("waiver");

    private final String wireValue;

    VerificationRowKind(String wireValue) {
        this.wireValue = wireValue;
    }

    /** Wire value emitted in list payloads and templates. */
    public String wireValue() {
        return wireValue;
    }

    /** Resolves a row kind wire value without string switch bytecode. */
    public static Optional<VerificationRowKind> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (VerificationRowKind kind : values()) {
            if (Objects.equals(kind.wireValue, value)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
