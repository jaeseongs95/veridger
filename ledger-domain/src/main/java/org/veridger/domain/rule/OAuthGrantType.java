// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Supported OAuth 2.1 grant types ({@code grant_type} / {@code grant_types_supported}). */
public enum OAuthGrantType {
    AUTHORIZATION_CODE("authorization_code"),
    REFRESH_TOKEN("refresh_token");

    private static final List<String> WIRE_VALUES = Arrays.stream(values()).map(OAuthGrantType::wireValue).toList();

    private final String wireValue;

    OAuthGrantType(String wireValue) {
        this.wireValue = wireValue;
    }

    /** OAuth 2.1 wire value. */
    public String wireValue() {
        return wireValue;
    }

    /** Immutable wire values of all supported grant types in declaration order. */
    public static List<String> wireValues() {
        return WIRE_VALUES;
    }

    /** Resolves a {@code grant_type} wire value without string switch bytecode. */
    public static Optional<OAuthGrantType> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (OAuthGrantType grantType : values()) {
            if (Objects.equals(grantType.wireValue, value)) {
                return Optional.of(grantType);
            }
        }
        return Optional.empty();
    }
}
