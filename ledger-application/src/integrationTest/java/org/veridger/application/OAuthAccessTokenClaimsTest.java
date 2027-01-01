// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAccessTokenCodec;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-15: an access token signed by the server's key is accepted only when its claims are those the server writes for
 * this issuer and resource: a session author as {@code sub}, a client, a family and a scope, an expiry in the future
 * and an issue time not ahead of the clock. A token that is not a compact JWS, whose header or claims are not a JSON
 * object, or whose key row holds no usable public key, is refused.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthAccessTokenClaimsTest {

    private static final long NOW = Instant.parse("2026-11-05T10:00:00Z").getEpochSecond();

    private static String claims(String iss, String aud, String sub, @Nullable String cid, @Nullable String fam,
            @Nullable String scope, long iat, long exp) {
        return "{" + member("iss", iss) + member("aud", aud) + member("sub", sub) + member("cid", cid)
                + member("fam", fam) + member("scope", scope) + "\"iat\":" + iat + ",\"exp\":" + exp
                + ",\"jti\":\"j-1\"}";
    }

    private static String member(String name, @Nullable String value) {
        return value == null ? "" : "\"" + name + "\":\"" + value + "\",";
    }

    private static String sign(LedgerAppContext ctx, String header, String payload) {
        return Ed25519Jws.sign(header.getBytes(StandardCharsets.UTF_8), payload.getBytes(StandardCharsets.UTF_8),
                ctx.bean(OAuthKeyStore.class).requireActiveSigningMaterial().privateKey());
    }

    private static boolean accepted(LedgerAppContext ctx, String token) {
        return ctx.bean(OAuthAccessTokenCodec.class).verifyJwt(token, OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                Instant.ofEpochSecond(NOW)).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8386")
    @Test
    @DisplayName("OAP-15: only the claims the server writes for this issuer and resource, valid now, are accepted")
    void claimsAreChecked(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthSigningKey key = OAuthFlows.installKey(ctx, keys);
        String header = "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"" + key.keyId() + "\"}";
        String iss = OAuthFlows.ISSUER;
        String aud = OAuthFlows.RESOURCE_URI;

        assertThat(accepted(ctx, sign(ctx, header, claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW,
                NOW + 600)))).isTrue();
        assertThat(accepted(ctx, sign(ctx, header, claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW + 60,
                NOW + 600)))).as("issued up to a minute ahead").isTrue();
        String[] refused = {
            claims("https://other.example.test", aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW, NOW + 600),
            claims(iss, "https://other.example.test/mcp", "oauth:a", "oc_c", "fam", "mcp:tools", NOW, NOW + 600),
            claims(iss, aud, "not-an-author", "oc_c", "fam", "mcp:tools", NOW, NOW + 600),
            claims(iss, aud, "oauth:a", null, "fam", "mcp:tools", NOW, NOW + 600),
            claims(iss, aud, "oauth:a", " ", "fam", "mcp:tools", NOW, NOW + 600),
            claims(iss, aud, "oauth:a", "oc_c", null, "mcp:tools", NOW, NOW + 600),
            claims(iss, aud, "oauth:a", "oc_c", " ", "mcp:tools", NOW, NOW + 600),
            claims(iss, aud, "oauth:a", "oc_c", "fam", null, NOW, NOW + 600),
            claims(iss, aud, "oauth:a", "oc_c", "fam", " ", NOW, NOW + 600),
            claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW - 600, NOW),
            claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW + 61, NOW + 600),
            claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW + 60, NOW + 30),
            claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW + 60, NOW + 60),
            claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW, NOW + 600).replaceFirst("\\{", "{\"sub\":\"oauth:b\","),
            "null",
            "[1]",
            "[]",
            "[" + claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW, NOW + 600) + "]",
            "\"\"",
            "\"text\"",
            "7",
            "true",
            "{\"iss\":"
        };
        for (String payload : refused) {
            assertThat(accepted(ctx, sign(ctx, header, payload))).as(payload).isFalse();
        }
        assertThat(accepted(ctx, sign(ctx, "null", claims(iss, aud, "oauth:a", "oc_c", "fam", "mcp:tools", NOW,
                NOW + 600)))).as("a header that is not an object").isFalse();
        assertThat(accepted(ctx, "not-a-jws")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8387")
    @Test
    @DisplayName("OAP-15: a token whose key row holds no usable public key is refused")
    void unusableKeyRowIsRefused(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthSigningKey key = OAuthFlows.installKey(ctx, keys);
        String token = sign(ctx, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"" + key.keyId() + "\"}",
                claims(OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI, "oauth:a", "oc_c", "fam", "mcp:tools", NOW,
                        NOW + 600));
        assertThat(accepted(ctx, token)).isTrue();
        ctx.jdbc().sql("UPDATE oauth_signing_key SET public_key = 'AAAA' WHERE key_id = :kid")
                .param("kid", key.keyId()).update();
        try {
            assertThat(accepted(ctx, token)).isFalse();
        } finally {
            // the key table is shared by the tests of this context: the row gets its public key back
            ctx.jdbc().sql("UPDATE oauth_signing_key SET public_key = :pk WHERE key_id = :kid")
                    .param("pk", key.publicKey()).param("kid", key.keyId()).update();
        }
        assertThat(accepted(ctx, token)).isTrue();
    }
}
