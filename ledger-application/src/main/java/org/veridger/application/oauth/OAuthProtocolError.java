// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

/** Closed set of standard OAuth 2.1 / RFC 6749 / RFC 8707 protocol error codes. */
public enum OAuthProtocolError {
    INVALID_REQUEST("invalid_request", 400),
    INVALID_CLIENT("invalid_client", 401),
    INVALID_GRANT("invalid_grant", 400),
    UNAUTHORIZED_CLIENT("unauthorized_client", 400),
    UNSUPPORTED_GRANT_TYPE("unsupported_grant_type", 400),
    INVALID_SCOPE("invalid_scope", 400),
    INVALID_TARGET("invalid_target", 400),
    INVALID_REDIRECT_URI("invalid_redirect_uri", 400),
    INVALID_CLIENT_METADATA("invalid_client_metadata", 400),
    /** Dynamic registration refused while the limit of live dynamically registered clients is reached. */
    TEMPORARILY_UNAVAILABLE("temporarily_unavailable", 503);

    private final String wireCode;
    private final int httpStatus;

    OAuthProtocolError(String wireCode, int httpStatus) {
        this.wireCode = wireCode;
        this.httpStatus = httpStatus;
    }

    /** RFC wire error token. */
    public String wireCode() {
        return wireCode;
    }

    /** Standard HTTP status code associated with this OAuth error. */
    public int httpStatus() {
        return httpStatus;
    }
}
