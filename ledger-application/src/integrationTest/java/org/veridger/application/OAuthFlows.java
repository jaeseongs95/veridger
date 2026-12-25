// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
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
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;

/** The steps of an OAuth 2.1 authorization code flow that the OAuth service tests share. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OAuthFlows {

    static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    static final String ISSUER = "https://mcp.example.test";
    static final String RESOURCE_URI = "https://mcp.example.test/mcp";
    static final TokenPolicy POLICY = new TokenPolicy(ISSUER, RESOURCE_URI, Duration.ofMinutes(15),
            Duration.ofDays(30));
    static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-oauth-flows";

    /** Prepares a signing key in {@code directory}, records it and makes it the key that signs. */
    static OAuthSigningKey installKey(LedgerAppContext ctx, Path directory) {
        OAuthKeyStore keyStore = ctx.bean(OAuthKeyStore.class);
        OAuthSigningKey active = ctx.bean(OAuthKeyBootstrapService.class)
                .reconcileDatabase(keyStore.prepareOnDisk(directory));
        keyStore.selectActiveKey(active.keyId());
        return active;
    }

    /** Registers a manual public client and answers its client id. */
    static String publicClient(LedgerAppContext ctx, String... redirectUris) {
        return ctx.bean(OAuthAdminService.class).registerManualClient(new ManualClientCommand(
                "Flow Client " + UUID.randomUUID(), List.of(redirectUris), OAuthClientAuthMethod.NONE), OWNER)
                .client().clientId();
    }

    /** Registers a public client by dynamic registration (loopback or allowlisted redirects) and answers its client id. */
    static String dynamicPublicClient(LedgerAppContext ctx, String... redirectUris) {
        DcrOutcome outcome = ctx.bean(OAuthAdminService.class).registerDynamicClient(new DcrRequest(
                "Flow Client " + UUID.randomUUID(), List.of(redirectUris),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), Integer.MAX_VALUE);
        return ((DcrOutcome.Registered) outcome).client().client().clientId();
    }

    /** The authorization query of a client for the PKCE verifier {@link #VERIFIER}. */
    static AuthorizeQuery query(String clientId, String redirectUri, @Nullable String scope) {
        return new AuthorizeQuery(clientId, redirectUri, "code", "state-1", challenge(), "S256", null,
                scope, RESOURCE_URI);
    }

    /** The owner approves the query; the plaintext authorization code that the redirect carries. */
    static String approvedCode(LedgerAppContext ctx, AuthorizeQuery query) {
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(query,
                "oauth:flow-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null), OWNER);
        return queryParams(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri()).get("code");
    }

    /** Exchanges an authorization code as the public client {@code clientId}. */
    static TokenOutcome exchange(LedgerAppContext ctx, String clientId, String code, String redirectUri, String verifier,
            @Nullable String scope) {
        return ctx.bean(OAuthTokenService.class).exchange(new TokenRequest("authorization_code", code, redirectUri,
                verifier, null, null, scope, new ClientCredentials(null, clientId, null), POLICY));
    }

    /** Exchanges a refresh token as the public client {@code clientId}. */
    static TokenOutcome refresh(LedgerAppContext ctx, String clientId, String refreshToken, @Nullable String scope) {
        return ctx.bean(OAuthTokenService.class).exchange(new TokenRequest("refresh_token", null, null, null,
                refreshToken, null, scope, new ClientCredentials(null, clientId, null), POLICY));
    }

    /** The whole flow for one public client: registration, consent and code exchange. */
    static TokenOutcome.Issued issued(LedgerAppContext ctx, String redirectUri, @Nullable String scope) {
        String clientId = publicClient(ctx, redirectUri);
        String code = approvedCode(ctx, query(clientId, redirectUri, scope));
        return (TokenOutcome.Issued) exchange(ctx, clientId, code, redirectUri, VERIFIER, null);
    }

    /** An authorization the owner approved for a public client, whose code is not exchanged yet. */
    record Approved(String clientId, String code, String redirectUri) {

        /** Exchanges the code for the scope that was approved, or for {@code scope} of it. */
        TokenOutcome exchange(LedgerAppContext ctx, @Nullable String scope) {
            return OAuthFlows.exchange(ctx, clientId, code, redirectUri, VERIFIER, scope);
        }
    }

    /** Installs a key, registers a public client and lets the owner approve {@code scope} (null: what the server grants). */
    static Approved approved(LedgerAppContext ctx, Path keys, String redirectUri, @Nullable String scope) {
        installKey(ctx, keys);
        String clientId = publicClient(ctx, redirectUri);
        return new Approved(clientId, approvedCode(ctx, query(clientId, redirectUri, scope)), redirectUri);
    }

    /** A connected public client: the tokens of its code exchange and their family. */
    record Connection(String clientId, TokenOutcome.Issued issued, String familyId) {
    }

    /** The whole flow for one public client on a new key, with the refresh token that {@code offline_access} brings. */
    static Connection connected(LedgerAppContext ctx, Path keys, String redirectUri) {
        Approved approved = approved(ctx, keys, redirectUri, null);
        TokenOutcome.Issued issued = (TokenOutcome.Issued) approved.exchange(ctx, null);
        String familyId = ctx.bean(OAuthTokenService.class).authenticateAccessToken(issued.accessToken(), POLICY)
                .orElseThrow().familyId();
        return new Connection(approved.clientId(), issued, familyId);
    }

    /** A token family that ended at {@code expiresAt}. */
    static OAuthTokenFamily expiredFamily(String familyId, String clientId, Instant expiresAt) {
        return new OAuthTokenFamily(familyId, clientId, AuthorId.of("oauth:expired"), RESOURCE_URI,
                "mcp:tools offline_access", OWNER.value(), expiresAt.minus(Duration.ofDays(30)),
                expiresAt.minus(Duration.ofDays(30)), expiresAt, null, null, null);
    }

    /**
     * Three stored families of one client that a pruning up to {@code cutoff} removes: their ids are in the order low, middle,
     * high and their ends in the order high, middle, low.
     */
    record ExpiredFamilies(String low, String middle, String high, Instant cutoff) {

        static ExpiredFamilies insert(LedgerAppContext ctx, String clientId) {
            String suffix = UUID.randomUUID().toString().substring(1);
            Instant longAgo = Instant.parse("2001-01-01T00:00:00Z");
            ExpiredFamilies made = new ExpiredFamilies("a" + suffix, "b" + suffix, "c" + suffix,
                    longAgo.plus(Duration.ofDays(10)));
            OAuthTokenRepository families = ctx.bean(OAuthTokenRepository.class);
            ctx.txVoid(() -> {
                families.insertFamily(expiredFamily(made.high(), clientId, longAgo));
                families.insertFamily(expiredFamily(made.middle(), clientId, longAgo.plus(Duration.ofDays(1))));
                families.insertFamily(expiredFamily(made.low(), clientId, longAgo.plus(Duration.ofDays(2))));
            });
            return made;
        }

        List<String> ids() {
            return List.of(low, middle, high);
        }
    }

    /** Holds the row of a client. */
    static HeldTransaction<Integer> holdClient(LedgerAppContext ctx, String clientId) {
        return hold(ctx, "SELECT client_id FROM oauth_client WHERE client_id = :key FOR UPDATE", clientId);
    }

    /** Holds the row of an authorization code. */
    static HeldTransaction<Integer> holdCode(LedgerAppContext ctx, String code) {
        return hold(ctx, "SELECT code_hash FROM oauth_auth_code WHERE code_hash = :key FOR UPDATE", Sha256.ofText(code).hex());
    }

    /** Holds the row of a refresh token. */
    static HeldTransaction<Integer> holdRefreshToken(LedgerAppContext ctx, String refreshToken) {
        return hold(ctx, "SELECT token_hash FROM oauth_refresh_token WHERE token_hash = :key FOR UPDATE",
                Sha256.ofText(refreshToken).hex());
    }

    /** Holds the row of a token family. */
    static HeldTransaction<Integer> holdFamily(LedgerAppContext ctx, String familyId) {
        return hold(ctx, "SELECT family_id FROM oauth_token_family WHERE family_id = :key FOR UPDATE", familyId);
    }

    private static HeldTransaction<Integer> hold(LedgerAppContext ctx, String select, String key) {
        return HeldTransaction.start(ctx, () -> ctx.jdbc().sql(select).param("key", key).query(String.class)
                .list().size());
    }

    /** Runs {@code work} in a transaction in which the database reads rows through an index only. */
    static <T> T withIndexPlans(LedgerAppContext ctx, Supplier<T> work) {
        return ctx.tx(() -> {
            ctx.jdbc().sql("SET LOCAL enable_seqscan = off").update();
            ctx.jdbc().sql("SET LOCAL enable_bitmapscan = off").update();
            return work.get();
        });
    }

    /** The PKCE challenge of {@link #VERIFIER}. */
    static String challenge() {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII));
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
