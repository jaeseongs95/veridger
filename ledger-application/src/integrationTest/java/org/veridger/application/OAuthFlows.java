// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.application.oauth.OAuthTokenService.TokenRequest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;

/** The steps of an OAuth 2.1 authorization code flow that the OAuth service tests share. */
final class OAuthFlows {

    static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    static final String ISSUER = "https://mcp.example.test";
    static final String RESOURCE_URI = "https://mcp.example.test/mcp";
    static final TokenPolicy POLICY = new TokenPolicy(ISSUER, RESOURCE_URI, Duration.ofMinutes(15),
            Duration.ofDays(30));
    static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-oauth-flows";

    private OAuthFlows() {
    }

    /** Prepares a signing key in {@code directory}, records it and makes it the key that signs. */
    static OAuthSigningKey installKey(Scenario s, Path directory) {
        OAuthKeyStore keyStore = s.bean(OAuthKeyStore.class);
        OAuthSigningKey active = s.bean(OAuthKeyBootstrapService.class)
                .reconcileDatabase(keyStore.prepareOnDisk(directory));
        keyStore.selectActiveKey(active.keyId());
        return active;
    }

    /** Registers a manual public client and answers its client id. */
    static String publicClient(Scenario s, String... redirectUris) {
        return s.bean(OAuthAdminService.class).registerManualClient(new ManualClientCommand(
                "Flow Client " + UUID.randomUUID(), List.of(redirectUris), OAuthClientAuthMethod.NONE), OWNER)
                .client().clientId();
    }

    /** Registers a public client by dynamic registration (loopback or allowlisted redirects) and answers its client id. */
    static String dynamicPublicClient(Scenario s, String... redirectUris) {
        DcrOutcome outcome = s.bean(OAuthAdminService.class).registerDynamicClient(new DcrRequest(
                "Flow Client " + UUID.randomUUID(), List.of(redirectUris),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), Integer.MAX_VALUE);
        return ((DcrOutcome.Registered) outcome).client().client().clientId();
    }

    /** The authorization query of a client for the PKCE verifier {@link #VERIFIER}. */
    static AuthorizeQuery query(String clientId, String redirectUri, @Nullable String scope) {
        return new AuthorizeQuery(clientId, redirectUri, "code", "state-1", challenge(VERIFIER), "S256", null,
                scope, RESOURCE_URI);
    }

    /** The owner approves the query; the plaintext authorization code that the redirect carries. */
    static String approvedCode(Scenario s, AuthorizeQuery query) {
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(query,
                "oauth:flow-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null), OWNER);
        return queryParams(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri()).get("code");
    }

    /** Exchanges an authorization code as the public client {@code clientId}. */
    static TokenOutcome exchange(Scenario s, String clientId, String code, String redirectUri, String verifier,
            @Nullable String scope) {
        return s.bean(OAuthTokenService.class).exchange(new TokenRequest("authorization_code", code, redirectUri,
                verifier, null, null, scope, new ClientCredentials(null, clientId, null), POLICY));
    }

    /** Exchanges a refresh token as the public client {@code clientId}. */
    static TokenOutcome refresh(Scenario s, String clientId, String refreshToken, @Nullable String scope) {
        return s.bean(OAuthTokenService.class).exchange(new TokenRequest("refresh_token", null, null, null,
                refreshToken, null, scope, new ClientCredentials(null, clientId, null), POLICY));
    }

    /** The whole flow for one public client: registration, consent and code exchange. */
    static TokenOutcome.Issued issued(Scenario s, String redirectUri, @Nullable String scope) {
        String clientId = publicClient(s, redirectUri);
        String code = approvedCode(s, query(clientId, redirectUri, scope));
        return (TokenOutcome.Issued) exchange(s, clientId, code, redirectUri, VERIFIER, null);
    }

    static String challenge(String verifier) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(sha);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Map<String, String> queryParams(String uriText) {
        URI uri = URI.create(uriText);
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
