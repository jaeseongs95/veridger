// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.domain.rule.OAuthOperationalState;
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
    private final Duration defaultPruneRetention;
    private final YamlCeiling yamlCeiling;
    private final String issuer;
    private final String resourceUri;
    private final String authorizationEndpoint;
    private final String tokenEndpoint;
    private final String revocationEndpoint;
    private final String registrationEndpoint;
    private final String jwksUri;
    private final String protectedResourceMetadataUrl;
    static final Duration POLICY_CACHE_TTL = Duration.ofSeconds(5);

    private final Duration defaultAccessTokenTtl;
    private final Duration defaultRefreshTokenTtl;
    private final Duration existingTokenRetentionWindow;
    private final OAuthTokenPolicyService tokenPolicyService;
    private final OAuthSettingService settingService;
    private final Clock clock;
    private volatile CachedPolicy cachedPolicy;
    private volatile CachedSetting cachedSetting;

    private record CachedPolicy(TokenPolicy policy, Instant expiresAt) {
    }

    private record CachedSetting(EffectiveSetting setting, Instant expiresAt) {
    }

    public OAuthEndpointPolicy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties) {
        this(properties, streamableProperties, null, null, null);
    }

    public OAuthEndpointPolicy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties,
            ObjectProvider<OAuthTokenPolicyService> tokenPolicyService) {
        this(properties, streamableProperties, tokenPolicyService, null, null);
    }

    public OAuthEndpointPolicy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties,
            ObjectProvider<OAuthTokenPolicyService> tokenPolicyService,
            ObjectProvider<Clock> clock) {
        this(properties, streamableProperties, tokenPolicyService, clock, null);
    }

    @Autowired
    public OAuthEndpointPolicy(LedgerMcpProperties properties,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties,
            ObjectProvider<OAuthTokenPolicyService> tokenPolicyService,
            ObjectProvider<Clock> clock,
            ObjectProvider<OAuthSettingService> settingService) {
        LedgerMcpProperties.OAuth oauth = properties.oauth();
        this.enabled = oauth.enabled();
        this.defaultPruneRetention = oauth.pruneRetention();
        this.yamlCeiling = new YamlCeiling(oauth.enabled(), oauth.dcrEnabled(), oauth.dcrMaxClients(),
                oauth.pruneRetention());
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
            this.existingTokenRetentionWindow = null;
            this.tokenPolicyService = null;
            this.settingService = null;
            this.clock = null;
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
        this.registrationEndpoint = this.issuer + "/oauth/register";
        this.jwksUri = this.issuer + "/.well-known/jwks.json";
        this.protectedResourceMetadataUrl = this.issuer + "/.well-known/oauth-protected-resource";
        this.defaultAccessTokenTtl = oauth.accessTokenTtl();
        this.defaultRefreshTokenTtl = oauth.refreshTokenTtl();
        this.tokenPolicyService = tokenPolicyService == null ? null : tokenPolicyService.getIfAvailable();
        this.settingService = settingService == null ? null : settingService.getIfAvailable();
        this.clock = clock == null ? null : clock.getIfAvailable();
        this.existingTokenRetentionWindow = this.tokenPolicyService == null
                ? this.defaultAccessTokenTtl
                : maxDuration(this.defaultAccessTokenTtl, OAuthTokenPolicyService.MAX_ACCESS_TTL);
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

    /** Effective runtime operational state ({@code ON}, {@code PAUSED}, or {@code OFF}), cached at most 5 seconds. */
    public OAuthOperationalState effectiveState() {
        if (!enabled) {
            return OAuthOperationalState.OFF;
        }
        return effectiveSetting().opState();
    }

    public boolean dcrEnabled() {
        if (!enabled) {
            return false;
        }
        return effectiveSetting().dcrEnabled();
    }

    /** The effective live dynamic client limit (bounded by {@code ledger.mcp.oauth.dcr-max-clients}); 0 when OAuth is off. */
    public int dcrMaxClients() {
        if (!enabled) {
            return 0;
        }
        return effectiveSetting().dcrMaxClients();
    }

    /** The effective retention duration for OAuth pruning (bounded by {@code ledger.mcp.oauth.prune-retention}). */
    public Duration effectivePruneRetention() {
        if (!enabled) {
            return defaultPruneRetention;
        }
        return effectiveSetting().pruneRetention();
    }

    public List<String> effectiveDcrRedirectHosts() {
        if (!enabled) {
            return List.of();
        }
        return effectiveSetting().dcrRedirectHosts();
    }

    /** Clears in-memory cached runtime settings and token policy (mainly for deterministic tests). */
    public void invalidateCache() {
        this.cachedPolicy = null;
        this.cachedSetting = null;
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
        return dcrEnabled() && effectiveState() != OAuthOperationalState.OFF ? registrationEndpoint : null;
    }

    private EffectiveSetting effectiveSetting() {
        if (settingService == null) {
            return new EffectiveSetting(OAuthOperationalState.ON, dcrEnabled, Math.max(1, dcrMaxClients),
                    defaultPruneRetention, List.of(), null, null);
        }
        Instant now = clock == null ? null : clock.instant();
        CachedSetting cached = this.cachedSetting;
        if (now != null && cached != null && now.isBefore(cached.expiresAt())) {
            return cached.setting();
        }
        EffectiveSetting resolved = settingService.resolveEffective(yamlCeiling);
        if (now != null) {
            this.cachedSetting = new CachedSetting(resolved, now.plus(POLICY_CACHE_TTL));
        }
        return resolved;
    }

    public String jwksUri() {
        return jwksUri;
    }

    public String protectedResourceMetadataUrl() {
        return protectedResourceMetadataUrl;
    }

    /**
     * Upper-bound access-token lifetime used for retired signing-key verification windows and refresh-less existing
     * connection liveness/pruning so lowering the dynamic access-token TTL never retroactively invalidates already-issued
     * tokens or connections.
     */
    public Duration existingTokenRetentionWindow() {
        return existingTokenRetentionWindow;
    }

    public TokenPolicy tokenPolicy() {
        if (!enabled) {
            return null;
        }
        if (tokenPolicyService != null) {
            Instant now = clock == null ? null : clock.instant();
            CachedPolicy cached = this.cachedPolicy;
            if (now != null && cached != null && now.isBefore(cached.expiresAt())) {
                return cached.policy();
            }
            EffectiveTokenPolicy effective = tokenPolicyService.resolveEffective(defaultAccessTokenTtl,
                    defaultRefreshTokenTtl);
            Duration retiredWindow = maxDuration(existingTokenRetentionWindow, effective.accessTokenTtl());
            TokenPolicy resolved = new TokenPolicy(issuer, resourceUri, effective.accessTokenTtl(),
                    effective.refreshTokenTtl(), retiredWindow);
            if (now != null) {
                this.cachedPolicy = new CachedPolicy(resolved, now.plus(POLICY_CACHE_TTL));
            }
            return resolved;
        }
        return new TokenPolicy(issuer, resourceUri, defaultAccessTokenTtl, defaultRefreshTokenTtl);
    }

    private static Duration maxDuration(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
