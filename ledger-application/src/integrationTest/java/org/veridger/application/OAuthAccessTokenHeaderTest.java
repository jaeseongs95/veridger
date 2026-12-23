// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAccessTokenCodec;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.value.AuthorId;

/**
 * OAP-03: an access token is accepted only with the JOSE header that the server writes: {@code alg} {@code EdDSA},
 * {@code typ} {@code at+jwt} and the {@code kid} of a verifying key, all strings, and no other member. A header with
 * {@code crit} (RFC 7515 section 4.1.11), {@code jku}, {@code jwk}, {@code x5u}, {@code x5c} or any other member is
 * refused even when the server's own key signed it.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthAccessTokenHeaderTest {

    private static String token(Scenario s, String headerJson) {
        long now = Instant.now().getEpochSecond();
        String claims = "{\"iss\":\"" + OAuthFlows.ISSUER + "\",\"aud\":\"" + OAuthFlows.RESOURCE_URI
                + "\",\"sub\":\"oauth:header-test\",\"cid\":\"oc_header\",\"fam\":\"" + UUID.randomUUID()
                + "\",\"scope\":\"mcp:tools\",\"iat\":" + now + ",\"exp\":" + (now + 600) + ",\"jti\":\"j-1\"}";
        return Ed25519Jws.sign(headerJson.getBytes(StandardCharsets.UTF_8), claims.getBytes(StandardCharsets.UTF_8),
                s.bean(OAuthKeyStore.class).requireActiveSigningMaterial().privateKey());
    }

    private static boolean accepted(Scenario s, String headerJson) {
        return s.bean(OAuthAccessTokenCodec.class)
                .verifyJwt(token(s, headerJson), OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI, Instant.now())
                .isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8388")
    @Test
    @DisplayName("OAP-03: the header the server writes, in any member order, is accepted, and so is a minted token")
    void serverHeaderIsAccepted(Scenario s, @TempDir Path keys) {
        OAuthSigningKey key = OAuthFlows.installKey(s, keys);
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"" + key.keyId() + "\"}")).isTrue();
        assertThat(accepted(s, "{\"kid\":\"" + key.keyId() + "\",\"typ\":\"at+jwt\",\"alg\":\"EdDSA\"}")).isTrue();
        Instant now = Instant.now();
        String minted = s.bean(OAuthAccessTokenCodec.class).mint(OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                AuthorId.of("oauth:header-test"), "oc_header", UUID.randomUUID().toString(), "mcp:tools", now,
                now.plusSeconds(600));
        assertThat(s.bean(OAuthAccessTokenCodec.class).verifyJwt(minted, OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                now)).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8389")
    @ParameterizedTest
    @ValueSource(strings = {
        "\"crit\":[\"exp\"]",
        "\"crit\":[\"x-unknown\"],\"x-unknown\":true",
        "\"jku\":\"https://keys.example.test/jwks.json\"",
        "\"jwk\":{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"x\":\"11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo\"}",
        "\"x5u\":\"https://keys.example.test/cert.pem\"",
        "\"x5c\":[\"MIIB\"]",
        "\"cty\":\"JWT\"",
        "\"b64\":false"
    })
    @DisplayName("OAP-03: a header with any other member is refused although the server's key signed it")
    void extraHeaderMemberIsRefused(String member, Scenario s, @TempDir Path keys) {
        OAuthSigningKey key = OAuthFlows.installKey(s, keys);
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"" + key.keyId() + "\"," + member
                + "}")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8390")
    @Test
    @DisplayName("OAP-03: a header whose alg, typ or kid is missing, of another value or not a string is refused")
    void algTypKidAreChecked(Scenario s, @TempDir Path keys) {
        String kid = OAuthFlows.installKey(s, keys).keyId();
        assertThat(accepted(s, "{\"alg\":\"none\",\"typ\":\"at+jwt\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"HS256\",\"typ\":\"at+jwt\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"eddsa\",\"typ\":\"at+jwt\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"typ\":\"at+jwt\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"JWT\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"" + "0".repeat(33) + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":[\"" + kid + "\"]}")).isFalse();
        assertThat(accepted(s, "{\"alg\":[\"EdDSA\"],\"typ\":\"at+jwt\",\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":null,\"kid\":\"" + kid + "\"}")).isFalse();
        assertThat(accepted(s, "[\"EdDSA\"]")).isFalse();
        assertThat(accepted(s, "not json")).isFalse();
        assertThat(accepted(s, "{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\"" + "f".repeat(32) + "\"}"))
                .as("an unknown kid").isFalse();
    }
}
