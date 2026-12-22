// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.McpCallerResolver.Proof;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.ProductVersion;
import org.veridger.attestation.PublicKeys;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.value.AuthorId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The Ed25519 check of the host attestation. The checks run in a fixed order and the first one that fails is the
 * answer, so a caller that cannot prove who it is learns nothing about the later checks: the form of the text, the major
 * version of the hook that made it (a token of another format generation, or of a hook of another major version than this
 * server, is {@link TrustCode#CLIENT_VERSION_UNSUPPORTED} with the version of the hook and the major version of the server,
 * so the hook is updated instead of looking malformed; nothing else of the token is read for it), the parse and the author
 * format, the signature under the live registered host key that the token names (a missing key, a revoked key and a
 * wrong signature are one and the same answer, {@link TrustCode#ATTESTATION_SIGNATURE_INVALID} without any argument, so a
 * caller that cannot sign cannot find out which host keys are registered; the precise reason is logged here and nowhere
 * else), the binding to the tool, the operation key and the arguments of the call, the time window. The time is the injected
 * {@link Clock}. The grants of the author come after all of it ({@link WriteGate}): a signature proves the host, and what
 * the session may do is decided by its grants.
 */
@Component
public class SignedAttestationVerifier implements AttestationVerifier {

    private static final Logger LOG = LoggerFactory.getLogger(SignedAttestationVerifier.class);

    /**
     * The public key of an Ed25519 key pair that is generated when the verifier is made (JDK {@code KeyPairGenerator},
     * <a href="https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/security/KeyPairGenerator.html">Javadoc</a>) and whose private
     * key is dropped at once, so nobody can sign for it. It is a real curve point, so a check against it costs what a
     * check against a registered key costs. A token whose key id is not live is checked against it ({@link #requireProven});
     * the result of that check is never used for anything but the time it takes.
     */
    private final String dummyPublicKey;

    private final HostKeyStateRepository keys;
    private final AttestationProperties properties;
    private final Clock clock;

    @Autowired
    public SignedAttestationVerifier(HostKeyStateRepository keys, AttestationProperties properties, Clock clock) {
        this(keys, properties, clock, newDummyKey());
    }

    /** @param dummyPublicKey the key that a token naming no live key is checked against ({@link #dummyPublicKey}) */
    SignedAttestationVerifier(HostKeyStateRepository keys, AttestationProperties properties, Clock clock,
            String dummyPublicKey) {
        this.keys = keys;
        this.properties = properties;
        this.clock = clock;
        this.dummyPublicKey = dummyPublicKey;
    }

    private static String newDummyKey() {
        try {
            // the private key of the pair is not kept: only its public half is needed, and nobody can sign for it
            return PublicKeys.encode(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 key pair generator", failure);
        }
    }

    @Override
    public Proof prove(@Nullable String presented, ToolCall call, @Nullable String operationKey) {
        return check(presented, call, operationKey);
    }

    /**
     * ceiling: the live key is read, not locked (principle 4.4: no lock device, READ_COMMITTED). The write that follows
     * ({@link WriteGate} stamps the grant with a conditional UPDATE) does not touch the row of the key, and the close of a
     * key does not touch the grants of any author (they stay), so no statement of the write can decide a race with a
     * close of the key. The window is the time of the write transaction: a write that read the key as live before the
     * owner's close committed may commit after it. Every write that reads the key after the close committed is refused
     * ({@code ATTESTATION_SIGNATURE_INVALID}).
     */
    @Override
    public AuthorId verifyForWrite(@Nullable String presented, ToolCall call, @Nullable String operationKey) {
        return check(presented, call, operationKey).requireAuthor();
    }

    private Proof check(@Nullable String presented, ToolCall call, @Nullable String operationKey) {
        requireTokenForm(presented);
        Objects.requireNonNull(presented);
        if (isNoToken(presented)) {
            // not a token and not a bare author (requireTokenForm refused that): a malformed author
            return new Proof.MalformedAuthor(presented);
        }
        AttestationToken.otherGenerationClient(presented).ifPresent(client -> {
            throw clientVersionUnsupported(client);
        });
        AttestationToken token = parse(presented);
        AttestationClaims claims = token.claims();
        requireSameMajor(claims.clientVersion());
        // the clients oauth, ci, and ci-oidc are reserved for OAuth and CI credentials; host attestations cannot claim them
        if (!AuthorId.isSessionId(claims.author()) || AuthorId.isOAuthSessionId(claims.author())
                || AuthorId.isCiSessionId(claims.author())) {
            return new Proof.MalformedAuthor(claims.author());
        }
        AuthorId author = AuthorId.of(claims.author());
        requireProven(token);
        verifyBinding(claims, call, operationKey);
        verifyWindow(claims);
        return new Proof.Proven(author);
    }

    /**
     * A value that is not a token is told apart: a bare {@code <vendor>:<session-id>} is the unsigned format of the
     * versions before the host key (ATTESTATION_UNSIGNED); nothing at all, or blank, is HOST_ATTESTATION_REQUIRED. Any other
     * value that is not a token has a malformed author, which the caller decides.
     */
    private static void requireTokenForm(@Nullable String presented) {
        if (presented == null || presented.isBlank()) {
            throw new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
        }
        if (isNoToken(presented) && AuthorId.matches(presented)) {
            throw new TrustException(TrustCode.ATTESTATION_UNSIGNED, List.of());
        }
    }

    /**
     * Whether the text is not meant as a token. A text is meant as one when its first part, up to the first dot, is a version
     * prefix, and no colon comes before that dot (an author holds dots in its session id, after its colon). A token of another format generation
     * ({@code ala4} and older) is refused as {@link TrustCode#CLIENT_VERSION_UNSUPPORTED}; any other prefix is meant as a
     * token too, and refused as {@link TrustCode#ATTESTATION_MALFORMED} by the parse.
     */
    private static boolean isNoToken(String presented) {
        int dot = presented.indexOf('.');
        int colon = presented.indexOf(':');
        return dot <= 0 || (colon >= 0 && colon < dot);
    }

    /**
     * The hook works with this server only when the two are of the same major version; the minor and patch versions do not
     * matter (docs/compatibility.md). The version is a canonical one: the parse refused every other text.
     */
    private static void requireSameMajor(String clientVersion) {
        ProductVersion client = ProductVersion.parse(clientVersion).orElseThrow();
        if (!client.compatibleWith(ProductVersion.current())) {
            throw clientVersionUnsupported(clientVersion);
        }
    }

    /** The refusal names the version of the client and the major version of this server: the hook is to be updated to it. */
    static TrustException clientVersionUnsupported(String clientVersion) {
        String serverMajor = Integer.toString(ProductVersion.current().major());
        return new TrustException(TrustCode.CLIENT_VERSION_UNSUPPORTED, List.of(clientVersion, serverMajor),
                Map.of("client_version", List.of(clientVersion), "server_major", List.of(serverMajor)));
    }

    private static AttestationToken parse(String presented) {
        try {
            return AttestationToken.parse(presented);
        } catch (AttestationException failure) {
            throw new TrustException(TrustCode.ATTESTATION_MALFORMED, List.of(), Map.of(), failure);
        }
    }

    /**
     * Proves the signature of the token under the live host key that it names; every other outcome is one answer. A
     * key id that is not live (never registered, or revoked) is answered after the same work as one that is: the signature
     * is checked against {@link #dummyPublicKey}, a valid key made at start that nobody can sign for, so the time of the
     * answer does not tell a caller which keys are registered (the answer itself is already one for all cases).
     */
    private void requireProven(AttestationToken token) {
        Optional<HostKey> registered = keys.findLiveByFingerprint(token.claims().keyId());
        String keyText = registered.map(HostKey::publicKey).orElse(dummyPublicKey);
        try {
            PublicKey key = PublicKeys.decode(keyText);
            token.verify(key);
        } catch (AttestationException failure) {
            LOG.info(registered.isPresent()
                    ? "attestation of {} refused: the signature does not match the live host key {}"
                    : "attestation of {} refused: no live host key {} is registered", token.claims().author(),
                    token.claims().keyId());
            throw new TrustException(TrustCode.ATTESTATION_SIGNATURE_INVALID, List.of(), Map.of(), failure);
        }
        // an empty registration is not reachable (nobody can sign for the dummy key); the answer would be the same if it were
        if (registered.isEmpty()) {
            LOG.warn("attestation of {} verified under the dummy key and is refused: no live host key {}",
                    token.claims().author(), token.claims().keyId());
            throw signatureInvalid();
        }
    }

    private static TrustException signatureInvalid() {
        return new TrustException(TrustCode.ATTESTATION_SIGNATURE_INVALID, List.of());
    }

    private static void verifyBinding(AttestationClaims claims, ToolCall call, @Nullable String operationKey) {
        call.firstMismatch(claims, operationKey).ifPresent(field -> {
            throw mismatch(field.token());
        });
    }

    private static TrustException mismatch(String field) {
        return new TrustException(TrustCode.ATTESTATION_BINDING_MISMATCH, List.of(field),
                Map.of("field", List.of(field)));
    }

    private void verifyWindow(AttestationClaims claims) {
        long window = properties.window().toSeconds();
        if (Math.abs(clock.instant().getEpochSecond() - claims.issuedAt()) > window) {
            throw new TrustException(TrustCode.ATTESTATION_TIME_WINDOW, List.of(Long.toString(window)),
                    Map.of("window_seconds", List.of(Long.toString(window))));
        }
    }
}
