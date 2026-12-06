// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Objects;
import java.util.Optional;

/** Token-endpoint client authentication method of an OAuth 2.1 client. */
public enum OAuthClientAuthMethod {
    NONE("none"),
    CLIENT_SECRET_POST("client_secret_post"),
    CLIENT_SECRET_BASIC("client_secret_basic");

    private final String wireValue;

    OAuthClientAuthMethod(String wireValue) {
        this.wireValue = wireValue;
    }

    /** RFC 7591 / RFC 8414 wire value. */
    public String wireValue() {
        return wireValue;
    }

    /** Resolves an RFC 7591 {@code token_endpoint_auth_method} value without string switch bytecode. */
    public static Optional<OAuthClientAuthMethod> fromWireValue(String value) {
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
