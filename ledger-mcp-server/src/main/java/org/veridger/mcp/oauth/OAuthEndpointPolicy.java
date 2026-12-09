// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;

/**
 * Resolves canonical OAuth 2.1 issuer, MCP protected-resource URI, and endpoint URLs from
 * {@link LedgerMcpProperties}.
 */
@Component
public class OAuthEndpointPolicy {

    private final boolean enabled;
    private final boolean dcrEnabled;
    private final int dcrMaxClients;
    private final String issuer;
    private final String resourceUri;
    private final String authorizationEndpoint;
    private final String tokenEndpoint;
    private final String revocationEndpoint;
    private final String registrationEndpoint;
    private final String jwksUri;
    private final String protectedResourceMetadataUrl;
    private final Duration defaultAccessTokenTtl;
    private final Duration defaultRefreshTokenTtl;
    private final OAuthTokenPolicyService tokenPolicyService;

    public OAuthEndpointPolicy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties) {
        this(properties, streamableProperties, null);
    }

    @Autowired
    public OAuthEndpointPolicy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties,
            ObjectProvider<OAuthTokenPolicyService> tokenPolicyService) {
        LedgerMcpProperties.OAuth oauth = properties.oauth();
        this.enabled = oauth.enabled();
        if (!this.enabled) {
            this.dcrEnabled = false;
            this.dcrMaxClients = 0;
            this.issuer = "";
            this.resourceUri = "";
            this.authorizationEndpoint = "";
            this.tokenEndpoint = "";
            this.revocationEndpoint = "";
            this.registrationEndpoint = null;
            this.jwksUri = "";
            this.protectedResourceMetadataUrl = "";
            this.defaultAccessTokenTtl = null;
            this.defaultRefreshTokenTtl = null;
            this.tokenPolicyService = null;
            return;
        }
        String mcpPath = resolveMcpPath(streamableProperties.getIfAvailable());
        String canonicalPublic = OAuthUriPolicy.canonicalHttpUri(oauth.publicUrl())
                .orElseThrow(() -> new IllegalArgumentException("Invalid ledger.mcp.oauth.public-url"));
        URI publicUri = URI.create(canonicalPublic);
        this.issuer = publicUri.getScheme() + "://" + publicUri.getRawAuthority();
        String rawPublicPath = publicUri.getRawPath();
        this.resourceUri = (rawPublicPath == null || rawPublicPath.isEmpty() || "/".equals(rawPublicPath))
                ? this.issuer + mcpPath
                : canonicalPublic;

        String canonicalAuth = OAuthUriPolicy.canonicalHttpUri(oauth.authorizationUrl())
                .orElseThrow(() -> new IllegalArgumentException("Invalid ledger.mcp.oauth.authorization-url"));
        URI authUri = URI.create(canonicalAuth);
        String rawAuthPath = authUri.getRawPath();
        this.authorizationEndpoint = (rawAuthPath == null || rawAuthPath.isEmpty() || "/".equals(rawAuthPath))
                ? canonicalAuth + "/oauth/authorize"
                : canonicalAuth;

        this.dcrEnabled = oauth.dcrEnabled();
        this.dcrMaxClients = oauth.dcrMaxClients();
        this.tokenEndpoint = this.issuer + "/oauth/token";
        this.revocationEndpoint = this.issuer + "/oauth/revoke";
        this.registrationEndpoint = this.dcrEnabled ? this.issuer + "/oauth/register" : null;
        this.jwksUri = this.issuer + "/.well-known/jwks.json";
        this.protectedResourceMetadataUrl = this.issuer + "/.well-known/oauth-protected-resource";
        this.defaultAccessTokenTtl = oauth.accessTokenTtl();
        this.defaultRefreshTokenTtl = oauth.refreshTokenTtl();
        this.tokenPolicyService = tokenPolicyService == null ? null : tokenPolicyService.getIfAvailable();
    }

    private static String resolveMcpPath(McpServerStreamableHttpProperties props) {
        if (props == null || props.getMcpEndpoint() == null || props.getMcpEndpoint().isBlank()) {
            return "/mcp";
        }
        String path = props.getMcpEndpoint().strip();
        return path.startsWith("/") ? path : "/" + path;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean dcrEnabled() {
        return dcrEnabled;
    }

    /** The most live dynamically registered clients ({@code ledger.mcp.oauth.dcr-max-clients}); 0 when OAuth is off. */
    public int dcrMaxClients() {
        return dcrMaxClients;
    }

    public String issuer() {
        return issuer;
    }

    public String resourceUri() {
        return resourceUri;
    }

    public String authorizationEndpoint() {
        return authorizationEndpoint;
    }

    public String tokenEndpoint() {
        return tokenEndpoint;
    }

    public String revocationEndpoint() {
        return revocationEndpoint;
    }

    public String registrationEndpoint() {
        return registrationEndpoint;
    }

    public String jwksUri() {
        return jwksUri;
    }

    public String protectedResourceMetadataUrl() {
        return protectedResourceMetadataUrl;
    }

    public TokenPolicy tokenPolicy() {
        if (!enabled) {
            return null;
        }
        if (tokenPolicyService != null) {
            EffectiveTokenPolicy effective = tokenPolicyService.resolveEffective(defaultAccessTokenTtl,
                    defaultRefreshTokenTtl);
            return new TokenPolicy(issuer, resourceUri, effective.accessTokenTtl(), effective.refreshTokenTtl());
        }
        return new TokenPolicy(issuer, resourceUri, defaultAccessTokenTtl, defaultRefreshTokenTtl);
    }
}
