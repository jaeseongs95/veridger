// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.ci.OidcJwtVerifier.ParsedJwt;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.application.ci.OidcTrustService.SavePolicyCommand;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.OidcTrustRepository.PolicyRow;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security boundary tests for {@link OidcJwtVerifier}, {@link OidcTrustService}, {@link GlobMatcher}, and
 * {@link CiCaller}: algorithm allowlist, RS256/ES256 key strength and signature format, clock skew, max lifetime,
 * audience and claim rules, reserved claims, wildcard-only policy refusal, protected-condition sync gating,
 * optimistic locking conflicts, and value equality on {@link ParsedJwt}.
 */
@VeridgerKind("UNIT")
class OidcTrustAndVerifierBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final LedgerJson JSON = new LedgerJson(JsonMapper.builder().build());
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final OwnerIdentity ACTOR = OwnerIdentity.of("passkey:owner");

    private static @Nullable KeyPair rsa2048;
    private static @Nullable KeyPair rsa1024;
    private static @Nullable KeyPair ec256;
    private static @Nullable KeyPair ec384;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        rsa2048 = rsaGen.generateKeyPair();
        rsaGen.initialize(1024);
        rsa1024 = rsaGen.generateKeyPair();

        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        ec256 = ecGen.generateKeyPair();
        ecGen.initialize(new ECGenParameterSpec("secp384r1"));
        ec384 = ecGen.generateKeyPair();
    }

    private static String signJwt(String alg, @Nullable String kid, Map<String, Object> claims, PrivateKey key)
            throws GeneralSecurityException {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", alg);
        if (kid != null) {
            header.put("kid", kid);
        }
        header.put("typ", "JWT");
        String h = B64.encodeToString(JSON.write(header).text().getBytes(StandardCharsets.UTF_8));
        String p = B64.encodeToString(JSON.write(claims).text().getBytes(StandardCharsets.UTF_8));
        String signingInput = h + "." + p;
        Signature sig = Signature.getInstance("RS256".equals(alg) ? "SHA256withRSA" : "SHA256withECDSAinP1363Format");
        sig.initSign(key);
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + B64.encodeToString(sig.sign());
    }

    private static Map<String, Object> baseClaims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", "https://idp.example");
        claims.put("aud", "veridger:demo");
        claims.put("sub", "repo:acme/app:ref:refs/heads/main");
        claims.put("iat", NOW.minusSeconds(60).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(600).getEpochSecond());
        claims.put("jti", "jti-unique-1");
        claims.put("ref", "refs/heads/main");
        claims.put("sha", "abcdef1234567890");
        return claims;
    }

    private static OidcTrustPolicy policy(OidcTrustState state, List<OidcClaimRule> rules, @Nullable String refClaim,
            @Nullable String commitClaim) {
        return new OidcTrustPolicy("tp_1", "DEMO", "Main CI", "https://idp.example", "veridger:demo",
                "repo:acme/*", rules, 0, 0, refClaim, commitClaim, state, 0L, ACTOR.value(), NOW, ACTOR.value(), NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1652")
    @Test
    @DisplayName("OidcJwtVerifier.parseStructure rejects malformed, oversized, non-RS256/ES256 tokens and supports value equality")
    void parseStructureRejectsInvalidTokensAndPreservesValueEquality() throws Exception {
        OidcJwtVerifier verifier = new OidcJwtVerifier((_, _, _) -> List.of(), JSON, FIXED_CLOCK);

        assertThat(verifier.parseStructure(null)).isEmpty();
        assertThat(verifier.parseStructure("   ")).isEmpty();
        assertThat(verifier.parseStructure("a".repeat(OidcJwtVerifier.MAX_TOKEN_BYTES + 1))).isEmpty();
        assertThat(verifier.parseStructure("nodots")).isEmpty();
        assertThat(verifier.parseStructure(".lead.dot")).isEmpty();
        assertThat(verifier.parseStructure("one.dot")).isEmpty();
        assertThat(verifier.parseStructure("a..c")).isEmpty();
        assertThat(verifier.parseStructure("a.b.c.d")).isEmpty();
        assertThat(verifier.parseStructure("a.b.")).isEmpty();
        assertThat(verifier.parseStructure("!!!.@@@.###")).isEmpty();

        String b64Null = B64.encodeToString("null".getBytes(StandardCharsets.UTF_8));
        String b64Payload = B64.encodeToString("{\"iss\":\"https://idp.example\"}".getBytes(StandardCharsets.UTF_8));
        String b64Sig = B64.encodeToString(new byte[] { 1, 2, 3, 4 });
        assertThat(verifier.parseStructure(b64Null + "." + b64Payload + "." + b64Sig)).isEmpty();

        String b64None = B64.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String b64Hs256 = B64.encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8));
        String b64Rs256 = B64.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(verifier.parseStructure(b64None + "." + b64Payload + "." + b64Sig)).isEmpty();
        assertThat(verifier.parseStructure(b64Hs256 + "." + b64Payload + "." + b64Sig)).isEmpty();
        assertThat(verifier.parseStructure(b64Rs256 + "." + b64Null + "." + b64Sig)).isEmpty();

        // bytes that are not UTF-8 are refused, not replaced: in the header (a kid) and in the payload (a claim)
        String latinKid = B64.encodeToString("{\"alg\":\"RS256\",\"kid\":\"é\"}".getBytes(StandardCharsets.ISO_8859_1));
        String latinClaim = B64.encodeToString("{\"iss\":\"é\"}".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(verifier.parseStructure(latinKid + "." + b64Payload + "." + b64Sig)).isEmpty();
        assertThat(verifier.parseStructure(b64Rs256 + "." + latinClaim + "." + b64Sig)).isEmpty();

        // a member named twice is refused, whichever value a reader would take: in the header and in the payload
        String twoAlgs = B64.encodeToString("{\"alg\":\"none\",\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8));
        String twoSubjects = B64.encodeToString("{\"iss\":\"https://idp.example\",\"sub\":\"a\",\"sub\":\"b\"}"
                .getBytes(StandardCharsets.UTF_8));
        assertThat(verifier.parseStructure(b64Rs256 + "." + b64Payload + "." + b64Sig)).isPresent();
        assertThat(verifier.parseStructure(twoAlgs + "." + b64Payload + "." + b64Sig)).isEmpty();
        assertThat(verifier.parseStructure(b64Rs256 + "." + twoSubjects + "." + b64Sig)).isEmpty();

        String valid = signJwt("RS256", "k1", baseClaims(), Objects.requireNonNull(rsa2048).getPrivate());
        ParsedJwt p1 = verifier.parseStructure(valid).orElseThrow();
        ParsedJwt p2 = verifier.parseStructure(" " + valid + " ").orElseThrow();
        assertThat(p1).isEqualTo(p2);
        assertThat(p1.hashCode()).isEqualTo(p2.hashCode());
        assertThat(p1.toString()).contains("RS256").contains("k1");

        // Canonical unpadded Base64URL: reject '=' padding on header, payload, or signature and non-zero trailing bits
        String[] parts = valid.split("\\.");
        assertThat(verifier.parseStructure(parts[0] + "=" + "." + parts[1] + "." + parts[2])).isEmpty();
        assertThat(verifier.parseStructure(parts[0] + "." + parts[1] + "==" + "." + parts[2])).isEmpty();
        assertThat(verifier.parseStructure(parts[0] + "." + parts[1] + "." + parts[2] + "==")).isEmpty();

        // 64-byte ES256 signature encodes to 86 Base64URL chars whose last char has 4 unused low bits
        String validEs = signJwt("ES256", "ec1", baseClaims(), Objects.requireNonNull(ec256).getPrivate());
        String[] esParts = validEs.split("\\.");
        assertThat(verifier.parseStructure(esParts[0] + "." + esParts[1] + "." + esParts[2] + "==")).isEmpty();
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        char lastChar = esParts[2].charAt(esParts[2].length() - 1);
        int lastIdx = alphabet.indexOf(lastChar);
        char mutatedLast = alphabet.charAt(lastIdx ^ 0x01); // flip one unused trailing bit
        String mutatedSig = esParts[2].substring(0, esParts[2].length() - 1) + mutatedLast;
        assertThat(verifier.parseStructure(esParts[0] + "." + esParts[1] + "." + mutatedSig)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1653")
    @Test
    @DisplayName("OidcJwtVerifier.verifyAgainst safely rejects extreme epochs, 64-bit lifetime overflow, and BigInteger/floating claims without DateTimeException")
    void verifyAgainstRejectsExtremeEpochsAndOverflowSafely() throws GeneralSecurityException {
        // Empty key source: time bounds MUST fail cleanly BEFORE key lookup and NEVER throw DateTimeException
        OidcJwtVerifier verifier = new OidcJwtVerifier((_, _, _) -> List.of(), JSON, FIXED_CLOCK);
        OidcTrustPolicy activePolicy = policy(OidcTrustState.ACTIVE, List.of(), null, null);

        // Extreme future epoch (> Instant.MAX)
        Map<String, Object> extremeExp = baseClaims();
        extremeExp.put("iat", 40_000_000_000_000_000L - 600L);
        extremeExp.put("exp", 40_000_000_000_000_000L);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", extremeExp, Objects.requireNonNull(rsa2048).getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        // 64-bit signed subtraction overflow: exp - iat wraps Long.MIN_VALUE - Long.MAX_VALUE == +1 <= 3600
        Map<String, Object> wrappedOverflow = baseClaims();
        wrappedOverflow.put("iat", Long.MAX_VALUE);
        wrappedOverflow.put("exp", Long.MIN_VALUE);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", wrappedOverflow, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        // exp within CLOCK_SKEW of Instant.MAX (exp.plus(CLOCK_SKEW) would overflow Instant.MAX)
        Map<String, Object> nearMax = baseClaims();
        nearMax.put("exp", Instant.MAX.getEpochSecond());
        nearMax.put("iat", Instant.MAX.getEpochSecond() - 600L);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", nearMax, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        // Extreme nbf (> Instant.MAX, Long.MIN_VALUE, and non-numeric nbf)
        for (Object badNbf : List.of(40_000_000_000_000_000L, Long.MIN_VALUE, "not-a-timestamp")) {
            Map<String, Object> badNbfClaims = baseClaims();
            badNbfClaims.put("nbf", badNbf);
            assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", badNbfClaims, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();
        }

        // BigInteger outside long range (would truncate mod 2^64 via Number.longValue()) and floating-point exp
        Map<String, Object> bigIntExp = baseClaims();
        bigIntExp.put("exp", java.math.BigInteger.ONE.shiftLeft(64).add(java.math.BigInteger.valueOf(NOW.plusSeconds(600).getEpochSecond())));
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", bigIntExp, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> floatExp = baseClaims();
        floatExp.put("exp", 1e30d);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", floatExp, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();
    }

    /** A verifier whose issuer publishes the keys of this class, and among them keys of another id or algorithm. */
    private static OidcJwtVerifier verifierOfTheKeys() {
        return new OidcJwtVerifier((_, _, _) -> List.of(
                new OidcKeySource.VerificationKey("other-kid", "RS256", Objects.requireNonNull(rsa2048).getPublic()),
                new OidcKeySource.VerificationKey("k1", "ES256", Objects.requireNonNull(ec256).getPublic()),
                new OidcKeySource.VerificationKey("k1", "RS256", Objects.requireNonNull(rsa2048).getPublic()),
                new OidcKeySource.VerificationKey("ec1", "ES256", Objects.requireNonNull(ec256).getPublic())),
                JSON, FIXED_CLOCK);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6017")
    @Test
    @DisplayName("OidcJwtVerifier.verifyAgainst enforces time bounds, claims, audience shapes, RS256/ES256 key strength, and jti/claim extraction")
    void verifyAgainstEnforcesAllSecurityBoundaries() throws Exception {
        OidcJwtVerifier verifier = verifierOfTheKeys();
        OidcTrustPolicy activePolicy = policy(OidcTrustState.ACTIVE, List.of(), "ref", "sha");

        // Null / inactive policy
        String goodJwt = signJwt("RS256", "k1", baseClaims(), Objects.requireNonNull(rsa2048).getPrivate());
        ParsedJwt goodParsed = verifier.parseStructure(goodJwt).orElseThrow();
        assertThat(verifier.verifyAgainst(null, activePolicy)).isEmpty();
        assertThat(verifier.verifyAgainst(goodParsed, null)).isEmpty();
        assertThat(verifier.verifyAgainst(goodParsed, policy(OidcTrustState.PAUSED, List.of(), null, null))).isEmpty();

        // Valid RS256 with kid/alg filtering across candidate keys + jti hash + mapped claims
        VerifiedToken ok = verifier.verifyAgainst(goodParsed, activePolicy).orElseThrow();
        assertThat(ok.subject()).isEqualTo("repo:acme/app:ref:refs/heads/main");
        assertThat(ok.jtiHash()).isEqualTo(Sha256.ofText("jti:jti-unique-1").hex());
        assertThat(ok.ciRef()).isEqualTo("refs/heads/main");
        assertThat(ok.ciCommit()).isEqualTo("abcdef1234567890");

        // Missing jti falls back to tok:<raw>, null/blank refClaim/commitClaim, and overlong claim truncation
        Map<String, Object> noJtiClaims = baseClaims();
        noJtiClaims.remove("jti");
        noJtiClaims.put("aud", List.of(123, "other", "veridger:demo"));
        noJtiClaims.put("nbf", NOW.plusSeconds(120).getEpochSecond()); // within 5m skew
        noJtiClaims.put("ref", "r".repeat(250));
        noJtiClaims.put("sha", "   ");
        noJtiClaims.put("build_num", 42);
        noJtiClaims.put("protected_branch", true);
        String ecJwt = signJwt("ES256", "ec1", noJtiClaims, Objects.requireNonNull(ec256).getPrivate());
        OidcTrustPolicy rulePolicy = policy(OidcTrustState.ACTIVE, List.of(
                new OidcClaimRule("build_num", OidcClaimMatch.EXACT, "42", 0),
                new OidcClaimRule("protected_branch", OidcClaimMatch.GLOB, "tr*", 0)), "ref", "sha");
        VerifiedToken ecOk = verifier.verifyAgainst(verifier.parseStructure(ecJwt).orElseThrow(), rulePolicy).orElseThrow();
        assertThat(ecOk.jtiHash()).isEqualTo(Sha256.ofText("tok:" + ecJwt).hex());
        assertThat(ecOk.ciRef()).hasSize(200);
        assertThat(ecOk.ciCommit()).isNull();

        // Blank jti also falls back to tok:<raw>, and blank kid tries all candidate keys
        Map<String, Object> blankJtiClaims = baseClaims();
        blankJtiClaims.put("jti", "   ");
        String blankKidJwt = signJwt("RS256", "  ", blankJtiClaims, rsa2048.getPrivate());
        VerifiedToken blankJtiOk = verifier.verifyAgainst(verifier.parseStructure(blankKidJwt).orElseThrow(), activePolicy)
                .orElseThrow();
        assertThat(blankJtiOk.jtiHash()).isEqualTo(Sha256.ofText("tok:" + blankKidJwt).hex());

        // Blank refClaim/commitClaim -> null
        OidcTrustPolicy blankMapped = policy(OidcTrustState.ACTIVE, List.of(), "  ", null);
        VerifiedToken noMapped = verifier.verifyAgainst(goodParsed, blankMapped).orElseThrow();
        assertThat(noMapped.ciRef()).isNull();
        assertThat(noMapped.ciCommit()).isNull();

        // Issuer mismatch & non-string issuer
        Map<String, Object> badIss = baseClaims();
        badIss.put("iss", "https://other.example");
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", badIss, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();
        badIss.put("iss", 999);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", badIss, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        // Audience mismatch: wrong string, list without expected, non-string/non-list
        for (Object badAud : List.of("wrong-aud", List.of("a", 42), 12345)) {
            Map<String, Object> c = baseClaims();
            c.put("aud", badAud);
            assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", c, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();
        }

        // Time bounds: missing exp, missing iat, exp <= iat, lifetime > 3600, expired beyond skew, iat in future beyond skew, nbf in future beyond skew
        Map<String, Object> noExp = baseClaims();
        noExp.remove("exp");
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", noExp, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> noIat = baseClaims();
        noIat.remove("iat");
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", noIat, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> zeroLife = baseClaims();
        zeroLife.put("exp", zeroLife.get("iat"));
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", zeroLife, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> tooLongLife = baseClaims();
        tooLongLife.put("exp", NOW.plusSeconds(4000).getEpochSecond());
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", tooLongLife, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> expired = baseClaims();
        expired.put("iat", NOW.minusSeconds(1000).getEpochSecond());
        expired.put("exp", NOW.minusSeconds(301).getEpochSecond());
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", expired, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> futureIat = baseClaims();
        futureIat.put("iat", NOW.plusSeconds(301).getEpochSecond());
        futureIat.put("exp", NOW.plusSeconds(900).getEpochSecond());
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", futureIat, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        Map<String, Object> futureNbf = baseClaims();
        futureNbf.put("nbf", NOW.plusSeconds(301).getEpochSecond());
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", futureNbf, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        // Subject bounds: missing, blank, > 500 chars, glob mismatch
        for (Object badSub : List.of("   ", "x".repeat(501), "repo:other/app")) {
            Map<String, Object> c = baseClaims();
            c.put("sub", badSub);
            assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", c, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();
        }
        Map<String, Object> missingSub = baseClaims();
        missingSub.remove("sub");
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", missingSub, rsa2048.getPrivate())).orElseThrow(), activePolicy)).isEmpty();

        // Claim rule failures: missing claim, map-typed non-scalar claim, exact mismatch, glob mismatch
        OidcTrustPolicy missingClaimPolicy = policy(OidcTrustState.ACTIVE,
                List.of(new OidcClaimRule("missing", OidcClaimMatch.EXACT, "v", 0)), null, null);
        assertThat(verifier.verifyAgainst(goodParsed, missingClaimPolicy)).isEmpty();

        Map<String, Object> mapClaim = baseClaims();
        mapClaim.put("nested", Map.of("k", "v"));
        OidcTrustPolicy nestedPolicy = policy(OidcTrustState.ACTIVE,
                List.of(new OidcClaimRule("nested", OidcClaimMatch.EXACT, "v", 0)), null, null);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", mapClaim, rsa2048.getPrivate())).orElseThrow(), nestedPolicy)).isEmpty();

        OidcTrustPolicy globMismatchPolicy = policy(OidcTrustState.ACTIVE,
                List.of(new OidcClaimRule("ref", OidcClaimMatch.GLOB, "refs/tags/*", 0)), null, null);
        assertThat(verifier.verifyAgainst(goodParsed, globMismatchPolicy)).isEmpty();

        // Cryptographic key/signature failures: no keys, weak 1024-bit RSA, EC P-384, wrong ES256 sig length, alg/key type mismatch, null kid/alg candidate
        OidcJwtVerifier emptyKeysVerifier = new OidcJwtVerifier((_, _, _) -> List.of(), JSON, FIXED_CLOCK);
        assertThat(emptyKeysVerifier.verifyAgainst(goodParsed, activePolicy)).isEmpty();

        OidcJwtVerifier weakRsaVerifier = new OidcJwtVerifier(
                (_, _, _) -> List.of(new OidcKeySource.VerificationKey(null, null, Objects.requireNonNull(rsa1024).getPublic())), JSON, FIXED_CLOCK);
        String weakJwt = signJwt("RS256", null, baseClaims(), Objects.requireNonNull(rsa1024).getPrivate());
        assertThat(weakRsaVerifier.verifyAgainst(weakRsaVerifier.parseStructure(weakJwt).orElseThrow(), activePolicy)).isEmpty();

        OidcJwtVerifier mismatchKeyTypeVerifier = new OidcJwtVerifier(
                (_, _, _) -> List.of(new OidcKeySource.VerificationKey("k1", "", Objects.requireNonNull(ec256).getPublic())), JSON, FIXED_CLOCK);
        assertThat(mismatchKeyTypeVerifier.verifyAgainst(goodParsed, activePolicy)).isEmpty();

        OidcJwtVerifier p384Verifier = new OidcJwtVerifier(
                (_, _, _) -> List.of(new OidcKeySource.VerificationKey("ec1", "ES256", Objects.requireNonNull(ec384).getPublic())), JSON, FIXED_CLOCK);
        String validEcJwt = signJwt("ES256", "ec1", baseClaims(), Objects.requireNonNull(ec256).getPrivate());
        assertThat(p384Verifier.verifyAgainst(p384Verifier.parseStructure(validEcJwt).orElseThrow(), activePolicy)).isEmpty();

        // ES256 token with truncated signature bytes (!= 64)
        String[] parts = validEcJwt.split("\\.");
        String shortSigJwt = parts[0] + "." + parts[1] + "." + B64.encodeToString(new byte[] { 1, 2, 3 });
        assertThat(verifier.verifyAgainst(verifier.parseStructure(shortSigJwt).orElseThrow(), activePolicy)).isEmpty();

        // RS256 token with corrupted signature bytes -> false
        String[] rsaParts = goodJwt.split("\\.");
        String badRsaSigJwt = rsaParts[0] + "." + rsaParts[1] + "." + B64.encodeToString(new byte[] { 9, 8, 7 });
        assertThat(verifier.verifyAgainst(verifier.parseStructure(badRsaSigJwt).orElseThrow(), activePolicy)).isEmpty();

        // ES256 token verified against non-EC (RSA) public key -> false
        OidcJwtVerifier rsaForEcVerifier = new OidcJwtVerifier(
                (_, _, _) -> List.of(new OidcKeySource.VerificationKey("ec1", "ES256", Objects.requireNonNull(rsa2048).getPublic())),
                JSON, FIXED_CLOCK);
        assertThat(rsaForEcVerifier.verifyAgainst(rsaForEcVerifier.parseStructure(validEcJwt).orElseThrow(), activePolicy))
                .isEmpty();

        // Valid canonical Base64URL encoding malformed JSON header/payload -> empty (no InfrastructureException leak)
        String badJsonPart = B64.encodeToString("{not-json".getBytes(StandardCharsets.UTF_8));
        assertThat(verifier.parseStructure(badJsonPart + "." + rsaParts[1] + "." + rsaParts[2])).isEmpty();
        assertThat(verifier.parseStructure(rsaParts[0] + "." + badJsonPart + "." + rsaParts[2])).isEmpty();

        // Out-of-bounds negative iat -> empty without DateTimeException
        Map<String, Object> negIat = baseClaims();
        negIat.put("iat", -40_000_000_000_000_000L);
        assertThat(verifier.verifyAgainst(verifier.parseStructure(signJwt("RS256", "k1", negIat, rsa2048.getPrivate())).orElseThrow(), activePolicy))
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1654")
    @Test
    @DisplayName("OidcTrustService validates policies, reserved claims, sync protection, updates, state changes, and conflicts")
    void oidcTrustServiceBoundaries() {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        CiExchangeTokenRepository exchanges = mock(CiExchangeTokenRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        OwnerAuditRepository auditRepo = mock(OwnerAuditRepository.class);
        IdAllocator ids = mock(IdAllocator.class);
        when(ids.next(Counter.OWNER_AUDIT)).thenReturn(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
        OwnerAuditWriter audit = new OwnerAuditWriter(auditRepo, ids, FIXED_CLOCK);
        OidcTrustService service = new OidcTrustService(trusts, exchanges, projects, JSON, audit, FIXED_CLOCK, new SecureRandom());

        // defaultAudience boundaries
        assertThat(OidcTrustService.defaultAudience("https://Ledger.Example.com:8443/mcp")).isEqualTo("veridger:ledger.example.com");
        assertThat(OidcTrustService.defaultAudience(null)).isEqualTo("veridger:ledger");
        assertThat(OidcTrustService.defaultAudience("   ")).isEqualTo("veridger:ledger");
        assertThat(OidcTrustService.defaultAudience("urn:no-host")).isEqualTo("veridger:ledger");
        assertThat(OidcTrustService.defaultAudience("https://[::bad")).isEqualTo("veridger:ledger");

        // findById & list helpers
        assertThat(service.findById(null)).isEmpty();
        assertThat(service.findById("  ")).isEmpty();
        when(trusts.listAll(anyInt())).thenReturn(List.of());
        service.listAll(0);
        verify(trusts).listAll(1);
        service.listAll(999);
        verify(trusts).listAll(500);

        // Validation rejections on create
        assertThatThrownBy(() -> service.create(null, ACTOR, () -> { })).satisfies(refusal("oidc_trust", ValidationReason.REQUIRED));
        when(projects.existsById(ProjectId.of("MISSING"))).thenReturn(false);
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("MISSING", "CI", "https://idp.example",
                "veridger:x", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "project", "MISSING"));

        when(projects.existsById(ProjectId.of("DEMO"))).thenReturn(true);

        // Issuer rejections (malformed URI preserves URISyntaxException cause; http/blank host/userinfo/query/fragment)
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://[::bad",
                "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("issuer", ValidationReason.CI_OIDC_ISSUER_HTTPS))
                .hasCauseInstanceOf(java.net.URISyntaxException.class);
        for (String badIssuer : List.of("http://idp.example", "https:///nohost",
                "https://u@idp.example", "https://idp.example?q=1", "https://idp.example#f")) {
            assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", badIssuer,
                    "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                    .satisfies(refusal("issuer", ValidationReason.CI_OIDC_ISSUER_HTTPS));
        }

        // Label blank / overlong / control char / format char
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "  ", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("label", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "a".repeat(121), "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("label", ValidationReason.MUST_BE_AT_MOST_CHARS, "120"));
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "bad\u0007label", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("label", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0007"));
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "bad\u202Elabel", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("label", ValidationReason.CONTAINS_CONTROL_CHAR, "U+202E"));

        // Wildcard-only subject without rules, or only with rules that accept every value, rejected
        for (List<OidcClaimRule> rules : List.of(List.<OidcClaimRule>of(),
                List.of(new OidcClaimRule("repository", OidcClaimMatch.GLOB, "*", 0)))) {
            assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://idp.example",
                    "veridger:demo", " * ", rules, false, false, null, null, null), ACTOR, () -> { }))
                    .satisfies(refusal("subject_pattern", ValidationReason.CI_OIDC_POLICY_TOO_BROAD));
        }

        // allowSync without protected rule rejected
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://idp.example",
                "veridger:demo", "repo:acme/*",
                List.of(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 0)),
                true, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("allow_sync", ValidationReason.CI_OIDC_SYNC_REQUIRES_PROTECTED));

        // Claim rule boundaries: >20 rules, null rule, reserved claim, overlong claim/value, control char, protected + GLOB
        List<OidcClaimRule> tooMany = new ArrayList<>();
        for (int i = 0; i <= OidcTrustService.MAX_CLAIM_RULES; i++) {
            tooMany.add(new OidcClaimRule("c" + i, OidcClaimMatch.EXACT, "v" + i, 0));
        }
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://idp.example",
                "veridger:demo", "repo:acme/*", tooMany, false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("claim_rules", ValidationReason.MUST_HOLD_ITEMS, "0", "20"));

        List<@Nullable OidcClaimRule> listWithNull = new ArrayList<>();
        listWithNull.add(null);
        assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://idp.example",
                "veridger:demo", "repo:acme/*", listWithNull, false, false, null, null, null), ACTOR, () -> { }))
                .satisfies(refusal("claim_rules[0]", ValidationReason.CI_OIDC_CLAIM_RULE_INVALID));

        for (OidcClaimRule badRule : List.of(
                new OidcClaimRule("iss", OidcClaimMatch.EXACT, "https://idp.example", 0),
                new OidcClaimRule("a".repeat(121), OidcClaimMatch.EXACT, "v", 0),
                new OidcClaimRule("c", OidcClaimMatch.EXACT, "v".repeat(501), 0),
                new OidcClaimRule("c\u0000", OidcClaimMatch.EXACT, "v", 0),
                new OidcClaimRule("c", OidcClaimMatch.EXACT, "v\u0000", 0),
                new OidcClaimRule("ref", OidcClaimMatch.GLOB, "refs/*", 1))) {
            assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://idp.example",
                    "veridger:demo", "repo:acme/*", List.of(badRule), false, false, null, null, null), ACTOR, () -> { }))
                    .satisfies(refusal("claim_rules[0]", ValidationReason.CI_OIDC_CLAIM_RULE_INVALID));
        }

        // Optional ref_claim / commit_claim validation
        for (String badClaim : List.of("iss", "x".repeat(121), "bad\u0007claim")) {
            assertThatThrownBy(() -> service.create(new SavePolicyCommand("DEMO", "CI", "https://idp.example",
                    "veridger:demo", "repo:acme/*", List.of(), false, false, badClaim, null, null), ACTOR, () -> { }))
                    .satisfies(refusal("ref_claim", ValidationReason.CI_OIDC_CLAIM_RULE_INVALID));
        }

        // Successful create with protected rule, allowSync=true, allowPrivateJwks=true, explicit state=PAUSED and default state=null
        OidcClaimRule protRule = new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 1);
        OidcTrustPolicy created = service.create(new SavePolicyCommand("DEMO", "Main", "https://idp.example",
                "veridger:demo", "*", List.of(protRule), true, true, "ref", "sha", OidcTrustState.PAUSED), ACTOR, () -> { });
        assertThat(created.state()).isEqualTo(OidcTrustState.PAUSED);
        assertThat(created.allowsSync()).isTrue();
        assertThat(created.allowsPrivateJwks()).isTrue();

        OidcTrustPolicy createdDefaultState = service.create(new SavePolicyCommand("DEMO", "Default", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(), false, false, "  ", null, null), ACTOR, () -> { });
        assertThat(createdDefaultState.state()).isEqualTo(OidcTrustState.ACTIVE);
        assertThat(createdDefaultState.refClaim()).isNull();

        when(trusts.listByProject("DEMO")).thenReturn(List.of());
        assertThat(service.listByProject("DEMO")).isEmpty();

        // Update boundaries: blank policyId, missing policy, version conflict, allowSync downgrade revokes exchanges, state->PAUSED revokes exchanges
        assertThatThrownBy(() -> service.update(" ", null, 0L, ACTOR, () -> { }))
                .satisfies(refusal("policy_id", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.update(null, null, 0L, ACTOR, () -> { }))
                .satisfies(refusal("policy_id", ValidationReason.REQUIRED));
        when(trusts.findById("tp_missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.update("tp_missing", new SavePolicyCommand("DEMO", "Main",
                "https://idp.example", "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, null),
                0L, ACTOR, () -> { })).satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", "tp_missing"));

        PolicyRow existingRow = new PolicyRow("tp_1", "DEMO", "Main", "https://idp.example", "veridger:demo",
                "repo:acme/*", JsonDocument.of("[{\"claim\":\"ref\",\"match\":\"EXACT\",\"expected\":\"refs/heads/main\",\"protected_flag\":1}]"),
                1, 0, "ref", "sha", OidcTrustState.ACTIVE, 2L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(trusts.findById("tp_1")).thenReturn(Optional.of(existingRow));
        when(trusts.update(any(), eq(1L))).thenReturn(false);
        assertThatThrownBy(() -> service.update("tp_1", new SavePolicyCommand("DEMO", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(protRule), true, false, "ref", "sha", null), 1L, ACTOR, () -> { }))
                .isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).code())
                .isEqualTo(ConflictCode.VERSION_CONFLICT);

        // Update keeping ACTIVE + allowSync=true does NOT revoke exchanges
        when(trusts.update(any(), eq(2L))).thenReturn(true);
        OidcTrustPolicy updatedSame = service.update("tp_1", new SavePolicyCommand("DEMO", "Main2", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(protRule), true, false, "ref", "sha", null), 2L, ACTOR, () -> { });
        assertThat(updatedSame.state()).isEqualTo(OidcTrustState.ACTIVE);
        assertThat(updatedSame.version()).isEqualTo(3L);
        // neither does a change of the metadata claims, nor a permission that is added
        service.update("tp_1", new SavePolicyCommand("DEMO", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", List.of(protRule), true, true, "branch", null, null), 2L, ACTOR, () -> { });
        verify(exchanges, never()).revokeByTrustId(eq("tp_1"), any());

        // each change of what the policy accepts, and each withdrawal, revokes the exchange tokens by itself
        when(trusts.findById("tp_1")).thenReturn(Optional.of(new PolicyRow("tp_1", "DEMO", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", existingRow.claimRulesJson(), 1, 1, "ref", "sha", OidcTrustState.ACTIVE, 2L,
                ACTOR.value(), NOW, ACTOR.value(), NOW)));
        OidcClaimRule otherRule = new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/release", 1);
        int revocations = 0;
        for (SavePolicyCommand narrower : List.of(
                new SavePolicyCommand("DEMO", "Main", "https://other.example", "veridger:demo", "repo:acme/*", List.of(protRule),
                        true, true, "ref", "sha", null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:other", "repo:acme/*", List.of(protRule),
                        true, true, "ref", "sha", null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/app", List.of(protRule),
                        true, true, "ref", "sha", null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/*", List.of(otherRule),
                        true, true, "ref", "sha", null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/*",
                        List.of(protRule, new OidcClaimRule("env", OidcClaimMatch.EXACT, "prod", 0)), true, true, "ref", "sha",
                        null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/*", List.of(protRule),
                        false, true, "ref", "sha", null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/*", List.of(protRule),
                        true, false, "ref", "sha", null),
                new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/*", List.of(protRule),
                        true, true, "ref", "sha", OidcTrustState.PAUSED))) {
            service.update("tp_1", narrower, 2L, ACTOR, () -> { });
            verify(exchanges, times(++revocations)).revokeByTrustId(eq("tp_1"), any());
        }
        // findById returns the mapped model
        assertThat(service.findById(" tp_1 ")).isPresent();

        // setState boundaries: null state, version conflict, transition to PAUSED revokes exchanges
        assertThatThrownBy(() -> service.setState("tp_1", null, 2L, ACTOR, () -> { }))
                .satisfies(refusal("state", ValidationReason.REQUIRED));
        when(trusts.updateState(eq("tp_1"), eq(OidcTrustState.PAUSED), eq(1L), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.setState("tp_1", OidcTrustState.PAUSED, 1L, ACTOR, () -> { }))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        when(trusts.updateState(eq("tp_1"), eq(OidcTrustState.PAUSED), eq(2L), any(), any())).thenReturn(true);
        service.setState("tp_1", OidcTrustState.PAUSED, 2L, ACTOR, () -> { });
        verify(exchanges, times(revocations + 1)).revokeByTrustId(eq("tp_1"), any());
        when(trusts.updateState(eq("tp_1"), eq(OidcTrustState.ACTIVE), eq(2L), any(), any())).thenReturn(true);
        service.setState("tp_1", OidcTrustState.ACTIVE, 2L, ACTOR, () -> { });

        // a revoked policy is over: no change finds it, and the re-authentication is not spent
        when(trusts.findById("tp_over")).thenReturn(Optional.of(new PolicyRow("tp_over", "DEMO", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", existingRow.claimRulesJson(), 0, 0, null, null, OidcTrustState.REVOKED, 2L,
                ACTOR.value(), NOW, ACTOR.value(), NOW)));
        AtomicInteger spent = new AtomicInteger();
        for (OidcTrustState next : OidcTrustState.values()) {
            assertThatThrownBy(() -> service.setState("tp_over", next, 2L, ACTOR, spent::incrementAndGet))
                    .satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", "tp_over"));
            assertThatThrownBy(() -> service.update("tp_over", new SavePolicyCommand("DEMO", "Main", "https://idp.example",
                    "veridger:demo", "repo:acme/*", List.of(), false, false, null, null, next), 2L, ACTOR, spent::incrementAndGet))
                    .satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", "tp_over"));
        }
        assertThat(spent).hasValue(0);
        verify(trusts, never()).updateState(eq("tp_over"), any(), anyLong(), any(), any());
        assertThat(service.findById("tp_over")).as("the lists and the pages still show it").isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7969")
    @Test
    @DisplayName("a trust policy that is refused for what it says or for its version keeps the re-authentication, and each change spends one")
    void aRefusedTrustPolicyKeepsTheReauthentication() {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        OwnerAuditWriter audit = new OwnerAuditWriter(mock(OwnerAuditRepository.class), mock(IdAllocator.class), FIXED_CLOCK);
        OidcTrustService service = new OidcTrustService(trusts, mock(CiExchangeTokenRepository.class), projects, JSON, audit,
                FIXED_CLOCK, new SecureRandom());
        when(projects.existsById(ProjectId.of("DEMO"))).thenReturn(true);
        when(trusts.findById("tp_1")).thenReturn(Optional.of(new PolicyRow("tp_1", "DEMO", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 2L, ACTOR.value(), NOW,
                ACTOR.value(), NOW)));
        when(trusts.update(any(), eq(2L))).thenReturn(true);
        when(trusts.updateState(eq("tp_1"), eq(OidcTrustState.PAUSED), eq(2L), any(), any())).thenReturn(true);
        SavePolicyCommand good = new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "repo:acme/*",
                List.of(), false, false, null, null, null);
        SavePolicyCommand tooBroad = new SavePolicyCommand("DEMO", "Main", "https://idp.example", "veridger:demo", "*",
                List.of(), false, false, null, null, null);
        AtomicInteger spent = new AtomicInteger();

        assertThatThrownBy(() -> service.create(tooBroad, ACTOR, spent::incrementAndGet))
                .satisfies(refusal("subject_pattern", ValidationReason.CI_OIDC_POLICY_TOO_BROAD));
        assertThatThrownBy(() -> service.update("tp_1", tooBroad, 2L, ACTOR, spent::incrementAndGet))
                .satisfies(refusal("subject_pattern", ValidationReason.CI_OIDC_POLICY_TOO_BROAD));
        assertThatThrownBy(() -> service.update("tp_1", good, 1L, ACTOR, spent::incrementAndGet))
                .satisfies(failedWith(ConflictCode.VERSION_CONFLICT, "oidc_trust", "tp_1", "1", "2"));
        assertThatThrownBy(() -> service.setState("tp_1", OidcTrustState.PAUSED, 1L, ACTOR, spent::incrementAndGet))
                .satisfies(failedWith(ConflictCode.VERSION_CONFLICT, "oidc_trust", "tp_1", "1", "2"));
        assertThat(spent).hasValue(0);

        service.create(good, ACTOR, spent::incrementAndGet);
        service.update("tp_1", good, 2L, ACTOR, spent::incrementAndGet);
        service.setState("tp_1", OidcTrustState.PAUSED, 2L, ACTOR, spent::incrementAndGet);
        assertThat(spent).hasValue(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1655")
    @Test
    @DisplayName("GlobMatcher and CiCaller enforce wildcard matching and scope/milestone access boundaries")
    void globMatcherAndCiCallerBoundaries() {
        assertThat(GlobMatcher.matches(null, "abc")).isFalse();
        assertThat(GlobMatcher.matches("abc", null)).isFalse();
        assertThat(GlobMatcher.matches("a?c", "abc")).isTrue();
        assertThat(GlobMatcher.matches("a?c", "ab")).isFalse();
        assertThat(GlobMatcher.matches("repo:acme/*", "repo:acme/service")).isTrue();
        assertThat(GlobMatcher.matches("repo:acme/*:main", "repo:acme/svc:ref:main")).isTrue();
        assertThat(GlobMatcher.matches("repo:acme/*", "repo:other/service")).isFalse();
        assertThat(GlobMatcher.matches("abc**", "abc")).isTrue();
        assertThat(GlobMatcher.matches("abc*def", "abc")).isFalse();

        assertThat(GlobMatcher.isWildcardOnly(null)).isTrue();
        assertThat(GlobMatcher.isWildcardOnly("   ")).isTrue();
        assertThat(GlobMatcher.isWildcardOnly("* ? *")).isTrue();
        assertThat(GlobMatcher.isWildcardOnly("repo:*")).isFalse();

        CiCaller uploadOnly = new CiCaller(AuthorId.of("ci:ct_1"), "ct_1", "DEMO", "ms_1", false, null, null, null, false);
        uploadOnly.requireAccess("DEMO", Scope.TEST_UPLOAD);
        uploadOnly.requireMilestone("ms_1");
        assertThatThrownBy(() -> uploadOnly.requireAccess("OTHER", Scope.TEST_UPLOAD))
                .satisfies(failedWith(TrustCode.CI_SCOPE_FORBIDDEN, Scope.TEST_UPLOAD.token(), "OTHER"));
        assertThatThrownBy(() -> uploadOnly.requireAccess("DEMO", Scope.TEST_SYNC))
                .satisfies(failedWith(TrustCode.CI_SCOPE_FORBIDDEN, Scope.TEST_SYNC.token(), "DEMO"));
        assertThatThrownBy(() -> uploadOnly.requireAccess("DEMO", Scope.READ))
                .satisfies(failedWith(TrustCode.CI_SCOPE_FORBIDDEN, Scope.READ.token(), "DEMO"));
        assertThatThrownBy(() -> uploadOnly.requireMilestone("ms_2"))
                .satisfies(failedWith(TrustCode.CI_SCOPE_FORBIDDEN, Scope.TEST_UPLOAD.token(), "ms_2"));

        CiCaller syncAllowed = new CiCaller(AuthorId.of("ci-oidc:tp_1"), "cx_1", "DEMO", null, true, "sub", null, null, true);
        syncAllowed.requireAccess("DEMO", Scope.TEST_SYNC);
        syncAllowed.requireMilestone("ms_any");
        assertThatThrownBy(() -> syncAllowed.requireAccess("DEMO", Scope.READ))
                .satisfies(failedWith(TrustCode.CI_SCOPE_FORBIDDEN, Scope.READ.token(), "DEMO"));
    }
}
