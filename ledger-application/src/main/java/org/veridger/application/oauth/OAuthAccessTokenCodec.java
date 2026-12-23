// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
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
    private static final Set<String> HEADER_MEMBERS = Set.of("alg", "typ", "kid");

    public record JwtHeader(String alg, String typ, String kid) {
    }

    public record AccessTokenClaims(String iss, String aud, String sub, String cid, String fam, String scope, long iat,
            long exp, @Nullable String jti) {
    }

    private record RawClaims(@Nullable String iss, @Nullable String aud, @Nullable String sub, @Nullable String cid,
            @Nullable String fam, @Nullable String scope, long iat, long exp, @Nullable String jti) {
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
        return verifyJwt(rawToken, expectedIssuer, expectedAudience, now, Duration.ZERO);
    }

    /**
     * As {@link #verifyJwt(String, String, String, Instant)}, with the {@code RETIRED} keys that still verify for
     * {@code tokenLifetime} after they were retired (the longest an access token they issued can be valid): such a key
     * verifies only a token issued before it was retired, so it leaves verification when its last token expired.
     */
    public Optional<AccessTokenClaims> verifyJwt(String rawToken, String expectedIssuer, String expectedAudience,
            Instant now, Duration tokenLifetime) {
        if (!Ed25519Jws.looksLikeCompactJws(rawToken)) {
            return Optional.empty();
        }
        @Nullable OAuthSigningKey[] verifyingKey = {null};
        Ed25519Jws.Verified verified;
        try {
            verified = Ed25519Jws.verify(rawToken, headerBytes -> {
                JwtHeader header = acceptedHeader(headerBytes);
                if (header == null) {
                    return null;
                }
                Optional<OAuthSigningKey> keyRow = signingKeys.findByKeyId(header.kid())
                        .filter(row -> row.canVerifyAt(now, tokenLifetime));
                if (keyRow.isEmpty()) {
                    return dummyPublicKey;
                }
                verifyingKey[0] = keyRow.orElseThrow();
                try {
                    return PublicKeys.decode(keyRow.orElseThrow().publicKey());
                } catch (AttestationException invalidKey) {
                    return null;
                }
            });
        } catch (AttestationException rejected) {
            return Optional.empty();
        }
        OAuthSigningKey key = verifyingKey[0];
        if (key == null) {
            return Optional.empty();
        }

        RawClaims raw;
        try {
            if (!(json.readValue(verified.payloadBytes(), Object.class) instanceof Map)) {
                return Optional.empty();
            }
            raw = json.readValue(verified.payloadBytes(), RawClaims.class);
        } catch (JacksonException malformedPayload) {
            return Optional.empty();
        }
        long nowEpoch = now.getEpochSecond();
        if (!Objects.equals(expectedIssuer, raw.iss())
                || !Objects.equals(expectedAudience, raw.aud())
                || !AuthorId.isSessionId(raw.sub())
                || raw.cid() == null || raw.cid().isBlank()
                || raw.fam() == null || raw.fam().isBlank()
                || raw.scope() == null || raw.scope().isBlank()
                || raw.exp() <= nowEpoch
                || raw.iat() > nowEpoch + MAX_IAT_FUTURE_SKEW_SECONDS
                || issuedAfterRetirement(key, raw.iat())) {
            return Optional.empty();
        }
        return Optional.of(new AccessTokenClaims(raw.iss(), raw.aud(), raw.sub(), raw.cid(), raw.fam(), raw.scope(),
                raw.iat(), raw.exp(), raw.jti()));
    }

    private static boolean issuedAfterRetirement(OAuthSigningKey key, long iat) {
        return key.retiredAt() != null && iat > key.retiredAt().getEpochSecond();
    }

    /**
     * The JOSE header of an access token, or {@code null} when it is not exactly the header that {@link #mint} writes:
     * a JSON object with the string members {@code alg} ({@code EdDSA}), {@code typ} ({@code at+jwt}) and {@code kid}
     * (1..32 characters) and no other member. RFC 7515 section 4.1.11 requires a recipient to refuse a {@code crit}
     * member it does not understand; the server understands no extension, and it never takes a key from the token
     * ({@code jku}, {@code jwk}, {@code x5u}, {@code x5c}), so every member it did not write is refused.
     */
    private @Nullable JwtHeader acceptedHeader(byte[] headerBytes) {
        Map<?, ?> members;
        try {
            members = json.readValue(headerBytes, Map.class);
        } catch (JacksonException malformedHeader) {
            return null;
        }
        if (members == null || !HEADER_MEMBERS.equals(members.keySet())
                || !(members.get("alg") instanceof String alg) || !(members.get("typ") instanceof String typ)
                || !(members.get("kid") instanceof String kid)) {
            return null;
        }
        if (!ALG_EDDSA.equals(alg) || !TYP_ACCESS_JWT.equals(typ) || kid.isBlank() || kid.length() > 32) {
            return null;
        }
        return new JwtHeader(alg, typ, kid);
    }
}
