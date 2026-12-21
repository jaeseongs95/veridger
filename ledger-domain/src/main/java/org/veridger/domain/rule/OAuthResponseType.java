// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Supported OAuth 2.1 authorization response types ({@code response_type} / {@code response_types_supported}). */
public enum OAuthResponseType {
    CODE("code");

    private static final List<String> WIRE_VALUES = Arrays.stream(values()).map(OAuthResponseType::wireValue).toList();

    private final String wireValue;

    OAuthResponseType(String wireValue) {
        this.wireValue = wireValue;
    }

    /** OAuth 2.1 wire value. */
    public String wireValue() {
        return wireValue;
    }

    /** Immutable wire values of all supported response types in declaration order. */
    public static List<String> wireValues() {
        return WIRE_VALUES;
    }

    /** Resolves a {@code response_type} wire value without string switch bytecode. */
    public static Optional<OAuthResponseType> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (OAuthResponseType responseType : values()) {
            if (Objects.equals(responseType.wireValue, value)) {
                return Optional.of(responseType);
            }
        }
        return Optional.empty();
    }
}
