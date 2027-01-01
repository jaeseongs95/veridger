// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.io.Serial;
import java.util.Objects;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.OAuthGrantType;

/**
 * Closed HTTP-layer OAuth 2.1 protocol exception carrying only a fixed {@link OAuthErrorCode} (never a free-form
 * message string, satisfying {@code ARC-016}), and what the one handler of HTTP errors logs about the refusal.
 */
@Getter
public final class OAuthProtocolException extends RuntimeException {

    /** Which log line a refusal makes; {@link #UNREPORTED} makes none. */
    public enum Source { UNREPORTED, TOKEN, REVOKE, ENDPOINT }

    @Serial
    private static final long serialVersionUID = 1L;

    private final OAuthErrorCode code;
    private final boolean basicChallenge;
    private final Source source;
    private final @Nullable String grantType;
    private final @Nullable String reason;

    private OAuthProtocolException(OAuthErrorCode code, boolean basicChallenge, Source source, @Nullable String grantType,
            @Nullable String reason) {
        super(Objects.requireNonNull(code, "code").wireValue());
        this.code = code;
        this.basicChallenge = basicChallenge;
        this.source = source;
        this.grantType = grantType;
        this.reason = reason;
    }

    /** A refusal that makes no log line of its own. */
    public static OAuthProtocolException unreported(OAuthErrorCode code) {
        return new OAuthProtocolException(code, false, Source.UNREPORTED, null, null);
    }

    /** A token request that the token service refused; {@code grantType} is a fixed word, never the text of the request. */
    static OAuthProtocolException tokenRefused(OAuthErrorCode code, boolean basicChallenge, String grantType) {
        return new OAuthProtocolException(code, basicChallenge, Source.TOKEN, grantType, null);
    }

    /** A token request refused by the endpoint itself; {@code reason} is a fixed word. */
    static OAuthProtocolException tokenPaused() {
        // only the exchange of a code is paused, a refresh goes on
        return new OAuthProtocolException(OAuthErrorCode.TEMPORARILY_UNAVAILABLE, false, Source.TOKEN,
                OAuthGrantType.AUTHORIZATION_CODE.wireValue(), "oauth_paused");
    }

    static OAuthProtocolException revokeRefused(OAuthErrorCode code, boolean basicChallenge) {
        return new OAuthProtocolException(code, basicChallenge, Source.REVOKE, null, null);
    }

    /** A request whose shape the endpoint refuses before the token service sees it; {@code reason} is a fixed word. */
    static OAuthProtocolException malformed(String reason) {
        return new OAuthProtocolException(OAuthErrorCode.INVALID_REQUEST, false, Source.ENDPOINT, null, reason);
    }
}
