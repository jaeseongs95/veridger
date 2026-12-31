// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.Arrays;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.veridger.application.oauth.OAuthProtocolError;

/** Closed set of OAuth 2.1 / RFC 7591 / RFC 8707 HTTP error codes rendered on {@code /oauth/*}. */
@RequiredArgsConstructor
public enum OAuthErrorCode {

    INVALID_REQUEST(OAuthProtocolError.INVALID_REQUEST),
    INVALID_CLIENT(OAuthProtocolError.INVALID_CLIENT),
    INVALID_GRANT(OAuthProtocolError.INVALID_GRANT),
    UNAUTHORIZED_CLIENT(OAuthProtocolError.UNAUTHORIZED_CLIENT),
    UNSUPPORTED_GRANT_TYPE(OAuthProtocolError.UNSUPPORTED_GRANT_TYPE),
    INVALID_SCOPE(OAuthProtocolError.INVALID_SCOPE),
    INVALID_TARGET(OAuthProtocolError.INVALID_TARGET),
    INVALID_REDIRECT_URI(OAuthProtocolError.INVALID_REDIRECT_URI),
    INVALID_CLIENT_METADATA(OAuthProtocolError.INVALID_CLIENT_METADATA),
    TEMPORARILY_UNAVAILABLE(OAuthProtocolError.TEMPORARILY_UNAVAILABLE);

    private final OAuthProtocolError protocolError;

    public String wireValue() {
        return protocolError.wireCode();
    }

    /** The code of a protocol error of the application; every protocol error has one. */
    public static OAuthErrorCode fromProtocolError(OAuthProtocolError error) {
        return Arrays.stream(values())
                .filter(code -> code.protocolError == error)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no OAuth error code for " + error));
    }

    /** The code with that value of the {@code error} member. */
    public static OAuthErrorCode fromWireValue(String wireValue) {
        return Arrays.stream(values())
                .filter(code -> Objects.equals(code.wireValue(), wireValue))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unknown OAuth error " + wireValue));
    }
}
