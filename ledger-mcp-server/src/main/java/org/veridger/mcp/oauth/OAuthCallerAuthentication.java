// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.io.Serial;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.value.AuthorId;

/**
 * Authenticated Spring Security token representing a verified OAuth 2.1 EdDSA access-token caller on {@code /mcp}.
 */
@NullMarked
public final class OAuthCallerAuthentication extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Key under which {@link AuthorId} is stored inside {@code McpTransportContext}. */
    public static final String TRANSPORT_AUTHOR_KEY = "veridger.oauth.author";

    private final String authorValue;
    private final String clientId;
    private final String familyId;

    public OAuthCallerAuthentication(AuthenticatedOAuthCaller caller) {
        super(List.of(new SimpleGrantedAuthority("ROLE_OAUTH_AGENT")));
        Objects.requireNonNull(caller, "caller");
        this.authorValue = caller.authorId().value();
        this.clientId = Objects.requireNonNull(caller.clientId(), "clientId");
        this.familyId = caller.familyId();
        setAuthenticated(true);
    }

    public AuthorId authorId() {
        return AuthorId.of(authorValue);
    }

    public String clientId() {
        return clientId;
    }

    public String familyId() {
        return familyId;
    }

    /**
     * Transport-level session ownership key scoped to both the OAuth author and client so two distinct clients sharing
     * an author cannot share or recover each other's MCP sessions.
     */
    public String sessionKey() {
        return "oauth:" + authorValue + "|" + clientId;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public String getPrincipal() {
        return authorValue;
    }

    @Override
    public String getName() {
        return "oauth:" + authorValue;
    }
}
