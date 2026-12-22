// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.json.LedgerJson;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.value.Sha256;

/**
 * Pure-JDK OIDC compact JWS verifier for CI exchange tokens.
 * Enforces {@code RS256}/{@code ES256} only (rejecting {@code none}, {@code HS*}, and all other algorithms),
 * 5-minute clock skew on {@code exp}/{@code nbf}/{@code iat}, 1-hour maximum token lifetime, exact issuer and audience
 * matching, glob subject matching, and generic claim rules.
 */
@Component
public class OidcJwtVerifier {

    public static final int MAX_TOKEN_BYTES = 16 * 1024;
    public static final Duration CLOCK_SKEW = Duration.ofMinutes(5);
    public static final long MAX_LIFETIME_SECONDS = 3600L;
    private static final long MIN_EPOCH_SECOND = Instant.MIN.getEpochSecond();
    private static final long MAX_EPOCH_SECOND = Instant.MAX.getEpochSecond() - CLOCK_SKEW.getSeconds();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final int MIN_RSA_BITS = 2048;
    private static final int ES256_SIG_BYTES = 64;
    private static final int MAX_SUBJECT_LENGTH = 500;
    private static final int MAX_REF_LENGTH = 200;
    private static final int MAX_COMMIT_LENGTH = 64;

    /** Closed set of asymmetric JWS algorithms permitted for OIDC CI exchange tokens. */
    enum OidcJwsAlgorithm {
        RS256("RS256", "SHA256withRSA"),
        ES256("ES256", "SHA256withECDSAinP1363Format");

        private final String wireName;
        private final String jcaName;

        OidcJwsAlgorithm(String wireName, String jcaName) {
            this.wireName = wireName;
            this.jcaName = jcaName;
        }

        String wireName() {
            return wireName;
        }

        String jcaName() {
            return jcaName;
        }

        static Optional<OidcJwsAlgorithm> parse(@Nullable String raw) {
            for (OidcJwsAlgorithm candidate : values()) {
                if (Objects.equals(candidate.wireName, raw)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        }
    }

    private record JwtHeader(@Nullable String alg, @Nullable String kid, @Nullable String typ) {
    }

    /** Verified OIDC JWT facts needed to record jti replay protection and mint a short-lived CI credential. */
    public record VerifiedToken(String subject, @Nullable String ciRef, @Nullable String ciCommit, String jtiHash,
            Instant expiresAt) {
    }

    /** Minimal unverified header + payload parsed before policy lookup (signature is NEVER trusted until verify()). */
    record ParsedJwt(OidcJwsAlgorithm alg, @Nullable String kid, String signingInput, String signatureBase64,
            Map<?, ?> claims) {
        @Nullable String issuer() {
            return stringClaim(claims, "iss");
        }

        String canonicalToken() {
            return signingInput + "." + signatureBase64;
        }
    }

    private final OidcKeySource keySource;
    private final LedgerJson json;
    private final Clock clock;

    public OidcJwtVerifier(OidcKeySource keySource, LedgerJson json, Clock clock) {
        this.keySource = keySource;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Parses structure, algorithm allowlist ({@code RS256}/{@code ES256} only), and JSON payloads without trusting
     * claims. Returns empty for malformed or unsupported-algorithm tokens.
     */
    Optional<ParsedJwt> parseStructure(@Nullable String rawJwt) {
        if (rawJwt == null || rawJwt.isBlank() || rawJwt.length() > MAX_TOKEN_BYTES) {
            return Optional.empty();
        }
        String trimmed = rawJwt.strip();
        int firstDot = trimmed.indexOf('.');
        if (firstDot <= 0) {
            return Optional.empty();
        }
        int secondDot = trimmed.indexOf('.', firstDot + 1);
        if (secondDot <= firstDot + 1 || trimmed.indexOf('.', secondDot + 1) >= 0) {
            return Optional.empty();
        }
        String headerPart = trimmed.substring(0, firstDot);
        String payloadPart = trimmed.substring(firstDot + 1, secondDot);
        String sigPart = trimmed.substring(secondDot + 1);
        Optional<byte[]> headerOpt = decodeCanonicalBase64Url(headerPart);
        Optional<byte[]> payloadOpt = decodeCanonicalBase64Url(payloadPart);
        Optional<byte[]> sigOpt = decodeCanonicalBase64Url(sigPart);
        if (headerOpt.isEmpty() || payloadOpt.isEmpty() || sigOpt.isEmpty()) {
            return Optional.empty();
        }
        try {
            // a new decoder reports bytes that are not UTF-8 instead of replacing them
            String headerText = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(headerOpt.orElseThrow())).toString();
            String payloadText = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payloadOpt.orElseThrow())).toString();
            JwtHeader header = json.read(headerText, JwtHeader.class);
            Optional<OidcJwsAlgorithm> algOpt = header == null ? Optional.empty() : OidcJwsAlgorithm.parse(header.alg());
            if (algOpt.isEmpty()) {
                return Optional.empty();
            }
            Map<?, ?> claims = json.read(payloadText, Map.class);
            if (claims == null) {
                return Optional.empty();
            }
            String signatureBase64 = URL_ENCODER.encodeToString(sigOpt.orElseThrow());
            String signingInput = headerPart + "." + payloadPart;
            return Optional.of(new ParsedJwt(algOpt.orElseThrow(), header.kid(), signingInput, signatureBase64, claims));
        } catch (InfrastructureException | CharacterCodingException bad) {
            return Optional.empty();
        }
    }

    /**
     * Decodes a single RFC 7515/4648 unpadded Base64URL segment and rejects any {@code '='} padding or non-zero unused
     * trailing bits so equivalent non-canonical encodings cannot bypass {@code jti}-less replay hashing.
     */
    private static Optional<byte[]> decodeCanonicalBase64Url(String part) {
        if (part.isEmpty() || part.indexOf('=') >= 0) {
            return Optional.empty();
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(part);
            if (!Objects.equals(URL_ENCODER.encodeToString(decoded), part)) {
                return Optional.empty();
            }
            return Optional.of(decoded);
        } catch (IllegalArgumentException bad) {
            return Optional.empty();
        }
    }

    /**
     * Verifies cryptographic signature, time bounds, issuer, audience, subject pattern, and every generic claim rule
     * of {@code policy}. Returns empty if any condition fails.
     */
    Optional<VerifiedToken> verifyAgainst(@Nullable ParsedJwt parsed, @Nullable OidcTrustPolicy policy) {
        if (parsed == null || policy == null || !policy.isActive()) {
            return Optional.empty();
        }
        Map<?, ?> claims = parsed.claims();
        if (!Objects.equals(policy.issuer(), stringClaim(claims, "iss"))) {
            return Optional.empty();
        }
        if (!audienceMatches(claims.get("aud"), policy.audience())) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Long expSec = longClaim(claims, "exp");
        Long iatSec = longClaim(claims, "iat");
        if (expSec == null || iatSec == null || isOutsideEpoch(expSec) || isOutsideEpoch(iatSec)) {
            return Optional.empty();
        }
        if (expSec <= iatSec || expSec - iatSec > MAX_LIFETIME_SECONDS) {
            return Optional.empty();
        }
        Instant exp = Instant.ofEpochSecond(expSec);
        Instant iat = Instant.ofEpochSecond(iatSec);
        if (now.isAfter(exp.plus(CLOCK_SKEW))) {
            return Optional.empty();
        }
        if (iat.isAfter(now.plus(CLOCK_SKEW))) {
            return Optional.empty();
        }
        if (claims.get("nbf") != null) {
            Long nbfSec = longClaim(claims, "nbf");
            if (nbfSec == null || isOutsideEpoch(nbfSec)) {
                return Optional.empty();
            }
            Instant nbf = Instant.ofEpochSecond(nbfSec);
            if (nbf.isAfter(now.plus(CLOCK_SKEW))) {
                return Optional.empty();
            }
        }
        String sub = stringClaim(claims, "sub");
        if (sub == null || sub.isBlank() || sub.length() > MAX_SUBJECT_LENGTH) {
            return Optional.empty();
        }
        if (!GlobMatcher.matches(policy.subjectPattern(), sub)) {
            return Optional.empty();
        }
        for (OidcClaimRule rule : policy.claimRules()) {
            if (!claimMatches(claims, rule)) {
                return Optional.empty();
            }
        }
        List<OidcKeySource.VerificationKey> keys = keySource.resolveKeys(policy.issuer(), parsed.kid(),
                policy.allowsPrivateJwks());
        if (!verifySignature(parsed, keys)) {
            return Optional.empty();
        }
        String jti = stringClaim(claims, "jti");
        String jtiHash = jti != null && !jti.isBlank()
                ? Sha256.ofText("jti:" + jti).hex()
                : Sha256.ofText("tok:" + parsed.canonicalToken()).hex();
        String ciRef = extractMappedClaim(claims, policy.refClaim(), MAX_REF_LENGTH);
        String ciCommit = extractMappedClaim(claims, policy.commitClaim(), MAX_COMMIT_LENGTH);
        return Optional.of(new VerifiedToken(sub, ciRef, ciCommit, jtiHash, exp));
    }

    private static boolean verifySignature(ParsedJwt parsed, @Nullable List<OidcKeySource.VerificationKey> keys) {
        if (keys == null || keys.isEmpty()) {
            return false;
        }
        byte[] input = parsed.signingInput().getBytes(StandardCharsets.US_ASCII);
        byte[] signatureBytes = Base64.getUrlDecoder().decode(parsed.signatureBase64());
        for (OidcKeySource.VerificationKey candidate : keys) {
            if (parsed.kid() != null && !parsed.kid().isBlank() && candidate.kid() != null
                    && !Objects.equals(parsed.kid(), candidate.kid())) {
                continue;
            }
            if (candidate.alg() != null && !candidate.alg().isBlank()
                    && !Objects.equals(parsed.alg().wireName(), candidate.alg())) {
                continue;
            }
            if (verifyWithKey(parsed.alg(), candidate.publicKey(), input, signatureBytes)) {
                return true;
            }
        }
        return false;
    }

    private static boolean verifyWithKey(OidcJwsAlgorithm alg, PublicKey key, byte[] input, byte[] sigBytes) {
        try {
            return switch (alg) {
                case RS256 -> {
                    if (!(key instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() < MIN_RSA_BITS) {
                        yield false;
                    }
                    Signature sig = Signature.getInstance(alg.jcaName());
                    sig.initVerify(rsa);
                    sig.update(input);
                    yield sig.verify(sigBytes);
                }
                case ES256 -> {
                    if (!(key instanceof ECPublicKey ec) || sigBytes.length != ES256_SIG_BYTES
                            || ec.getParams().getCurve().getField().getFieldSize() != 256) {
                        yield false;
                    }
                    Signature sig = Signature.getInstance(alg.jcaName());
                    sig.initVerify(ec);
                    sig.update(input);
                    yield sig.verify(sigBytes);
                }
            };
        } catch (GeneralSecurityException invalid) {
            return false;
        }
    }

    private static boolean isOutsideEpoch(long epochSecond) {
        return epochSecond < MIN_EPOCH_SECOND || epochSecond > MAX_EPOCH_SECOND;
    }

    private static boolean audienceMatches(Object audClaim, String expected) {
        if (audClaim instanceof String single) {
            return Objects.equals(expected, single);
        }
        if (audClaim instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String text && Objects.equals(expected, text)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean claimMatches(Map<?, ?> claims, OidcClaimRule rule) {
        String actual = scalarClaim(claims.get(rule.claim()));
        if (actual == null) {
            return false;
        }
        return rule.match() == OidcClaimMatch.EXACT
                ? Objects.equals(rule.expected(), actual)
                : GlobMatcher.matches(rule.expected(), actual);
    }

    private static @Nullable String extractMappedClaim(Map<?, ?> claims, @Nullable String claimName, int maxLength) {
        if (claimName == null || claimName.isBlank()) {
            return null;
        }
        String raw = scalarClaim(claims.get(claimName));
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.strip();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    private static @Nullable String stringClaim(Map<?, ?> claims, String name) {
        Object value = claims.get(name);
        return value instanceof String text ? text : null;
    }

    private static @Nullable String scalarClaim(@Nullable Object value) {
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return null;
    }

    private static @Nullable Long longClaim(Map<?, ?> claims, String name) {
        Object value = claims.get(name);
        if (value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        return null;
    }
}
