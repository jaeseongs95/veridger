// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.io.Serial;
import java.util.Objects;

/**
 * Closed HTTP-layer OAuth 2.1 protocol exception carrying only a fixed {@link OAuthErrorCode} (never a free-form
 * message string, satisfying {@code ARC-016}).
 */
public final class OAuthProtocolException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final OAuthErrorCode code;
    private final boolean basicChallenge;

    public OAuthProtocolException(OAuthErrorCode code) {
        this(code, false);
    }

    public OAuthProtocolException(OAuthErrorCode code, boolean basicChallenge) {
        super(Objects.requireNonNull(code, "code").wireValue());
        this.code = code;
        this.basicChallenge = basicChallenge;
    }

    public OAuthErrorCode code() {
        return code;
    }

    public boolean basicChallenge() {
        return basicChallenge;
    }
}
