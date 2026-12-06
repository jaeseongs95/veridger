// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import org.veridger.application.oauth.OAuthProtocolError;

/** Closed set of OAuth 2.1 / RFC 7591 / RFC 8707 HTTP error codes rendered on {@code /oauth/*}. */
public enum OAuthErrorCode {

    INVALID_REQUEST("invalid_request"),
    INVALID_CLIENT("invalid_client"),
    INVALID_GRANT("invalid_grant"),
    UNAUTHORIZED_CLIENT("unauthorized_client"),
    UNSUPPORTED_GRANT_TYPE("unsupported_grant_type"),
    INVALID_SCOPE("invalid_scope"),
    INVALID_TARGET("invalid_target"),
    INVALID_REDIRECT_URI("invalid_redirect_uri"),
    INVALID_CLIENT_METADATA("invalid_client_metadata"),
    TEMPORARILY_UNAVAILABLE("temporarily_unavailable");

    private final String wireValue;

    OAuthErrorCode(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static OAuthErrorCode fromProtocolError(OAuthProtocolError error) {
        return switch (error) {
            case INVALID_REQUEST -> INVALID_REQUEST;
            case INVALID_CLIENT -> INVALID_CLIENT;
            case INVALID_GRANT -> INVALID_GRANT;
            case UNAUTHORIZED_CLIENT -> UNAUTHORIZED_CLIENT;
            case UNSUPPORTED_GRANT_TYPE -> UNSUPPORTED_GRANT_TYPE;
            case INVALID_SCOPE -> INVALID_SCOPE;
            case INVALID_TARGET -> INVALID_TARGET;
            case INVALID_REDIRECT_URI -> INVALID_REDIRECT_URI;
            case INVALID_CLIENT_METADATA -> INVALID_CLIENT_METADATA;
            case TEMPORARILY_UNAVAILABLE -> TEMPORARILY_UNAVAILABLE;
        };
    }
}
