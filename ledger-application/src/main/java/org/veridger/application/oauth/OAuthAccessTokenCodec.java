// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.PublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthKeyStore.SigningMaterial;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.Ed25519Jws;
import org.veridger.attestation.PublicKeys;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.value.AuthorId;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Mints and verifies RFC 9068-style EdDSA ({@code at+jwt}) OAuth 2.1 access tokens using the injected
 * {@link JsonMapper} and {@link Ed25519Jws}. Payload bytes are never deserialized before Ed25519 signature
 * verification succeeds.
 */
@Component
public class OAuthAccessTokenCodec {

    private static final String ALG_EDDSA = "EdDSA";
    private static final String TYP_ACCESS_JWT = "at+jwt";
    private static final long MAX_IAT_FUTURE_SKEW_SECONDS = 60L;

    public record JwtHeader(String alg, String typ, String kid) {
    }

    public record AccessTokenClaims(String iss, String aud, String sub, String cid, String fam, String scope, long iat,
            long exp, String jti) {
    }

    private final JsonMapper json;
    private final OAuthKeyStore keyStore;
    private final OAuthSigningKeyRepository signingKeys;
    private final PublicKey dummyPublicKey;

    public OAuthAccessTokenCodec(JsonMapper json, OAuthKeyStore keyStore, OAuthSigningKeyRepository signingKeys) {
        this.json = json;
        this.keyStore = keyStore;
        this.signingKeys = signingKeys;
        this.dummyPublicKey = Ed25519Jws.generateKeyPair().getPublic();
    }

    /** Mints a signed compact EdDSA access JWT for the given session caller and token family. */
    public String mint(String issuer, String audience, AuthorId author, String clientId, String familyId,
            String grantedScopes, Instant issuedAt, Instant expiresAt) {
        SigningMaterial active = keyStore.requireActiveSigningMaterial();
        JwtHeader header = new JwtHeader(ALG_EDDSA, TYP_ACCESS_JWT, active.keyId());
        AccessTokenClaims claims = new AccessTokenClaims(
                issuer,
                audience,
                author.value(),
                clientId,
                familyId,
                grantedScopes,
                issuedAt.getEpochSecond(),
                expiresAt.getEpochSecond(),
                UUID.randomUUID().toString());
        try {
            byte[] headerBytes = json.writeValueAsBytes(header);
            byte[] payloadBytes = json.writeValueAsBytes(claims);
            return Ed25519Jws.sign(headerBytes, payloadBytes, active.privateKey());
        } catch (JacksonException failure) {
            throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), failure);
        }
    }

    /**
     * Verifies a compact EdDSA access JWT against {@code oauth_signing_key}, {@code expectedIssuer},
     * {@code expectedAudience}, and {@code now}. Returns empty on any structural, cryptographic, or claim mismatch.
     */
    public Optional<AccessTokenClaims> verifyJwt(String rawToken, String expectedIssuer, String expectedAudience,
            Instant now) {
        if (!Ed25519Jws.looksLikeCompactJws(rawToken)) {
            return Optional.empty();
        }
        boolean[] knownVerifyingKey = {false};
        Ed25519Jws.Verified verified;
        try {
            verified = Ed25519Jws.verify(rawToken, headerBytes -> {
                JwtHeader header;
                try {
                    header = json.readValue(headerBytes, JwtHeader.class);
                } catch (JacksonException malformedHeader) {
                    return null;
                }
                if (header == null || !ALG_EDDSA.equals(header.alg()) || !TYP_ACCESS_JWT.equals(header.typ())
                        || header.kid() == null || header.kid().isBlank() || header.kid().length() > 32) {
                    return null;
                }
                Optional<OAuthSigningKey> keyRow = signingKeys.findByKeyId(header.kid())
                        .filter(OAuthSigningKey::canVerify);
                if (keyRow.isEmpty()) {
                    return dummyPublicKey;
                }
                knownVerifyingKey[0] = true;
                try {
                    return PublicKeys.decode(keyRow.orElseThrow().publicKey());
                } catch (AttestationException invalidKey) {
                    return null;
                }
            });
        } catch (AttestationException rejected) {
            return Optional.empty();
        }
        if (!knownVerifyingKey[0]) {
            return Optional.empty();
        }

        AccessTokenClaims claims;
        try {
            claims = json.readValue(verified.payloadBytes(), AccessTokenClaims.class);
        } catch (JacksonException malformedPayload) {
            return Optional.empty();
        }
        if (claims == null) {
            return Optional.empty();
        }
        long nowEpoch = now.getEpochSecond();
        if (!Objects.equals(expectedIssuer, claims.iss())
                || !Objects.equals(expectedAudience, claims.aud())
                || !AuthorId.isSessionId(claims.sub())
                || claims.cid() == null || claims.cid().isBlank()
                || claims.fam() == null || claims.fam().isBlank()
                || claims.scope() == null || claims.scope().isBlank()
                || claims.exp() <= nowEpoch
                || claims.iat() > nowEpoch + MAX_IAT_FUTURE_SKEW_SECONDS) {
            return Optional.empty();
        }
        return Optional.of(claims);
    }
}
