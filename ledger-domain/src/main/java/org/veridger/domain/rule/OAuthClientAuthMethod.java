// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Token-endpoint client authentication method of an OAuth 2.1 client. */
public enum OAuthClientAuthMethod {
    NONE("none"),
    CLIENT_SECRET_POST("client_secret_post"),
    CLIENT_SECRET_BASIC("client_secret_basic");

    private static final List<String> WIRE_VALUES = Arrays.stream(values()).map(OAuthClientAuthMethod::wireValue)
            .toList();

    private final String wireValue;

    OAuthClientAuthMethod(String wireValue) {
        this.wireValue = wireValue;
    }

    /** RFC 7591 / RFC 8414 wire value. */
    public String wireValue() {
        return wireValue;
    }

    /** Immutable wire values of all supported authentication methods in declaration order. */
    public static List<String> wireValues() {
        return WIRE_VALUES;
    }

    /** Resolves an RFC 7591 {@code token_endpoint_auth_method} value without string switch bytecode. */
    public static Optional<OAuthClientAuthMethod> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (OAuthClientAuthMethod method : values()) {
            if (Objects.equals(method.wireValue, value)) {
                return Optional.of(method);
            }
        }
        return Optional.empty();
    }
}
