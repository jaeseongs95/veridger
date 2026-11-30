// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.veridger.application.gate.AttestationProperties;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.model.HostKey;

/**
 * SVC-GATE-41 (audit2 S6): the verifier over an in-memory key lookup (no database, no Spring context): the answer for a
 * token whose key id is not live costs what the answer for a live key costs, so the time does not tell which keys exist.
 */
class SignedAttestationVerifierTimingTest {

    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");
    private static final String TOOL = "ledger_issue_save";
    private static final String KEY = "op-key-1";
    private static final int WARM_UP_ROUNDS = 300;
    private static final int ROUNDS = 600;

    /** The lookup of the host keys in memory: the one live key, nothing else. */
    private static final class InMemoryKeys extends HostKeyStateRepository {

        private final HostKey live;

        InMemoryKeys(HostKey live) {
            super(null);
            this.live = live;
        }

        @Override
        public Optional<HostKey> findLiveByFingerprint(String fingerprint) {
            return Objects.equals(live.fingerprint(), fingerprint) ? Optional.of(live) : Optional.empty();
        }
    }

    private static long median(long[] nanos) {
        long[] sorted = nanos.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    /** The time one refused verification takes, in nanoseconds. */
    private static long timeOf(SignedAttestationVerifier verifier, String token) {
        ToolCall call = new ToolCall.Digested(TOOL, TestKeyRing.DIRECT_DIGEST);
        long start = System.nanoTime();
        LedgerException refused = null;
        try {
            verifier.verifyForWrite(token, call, KEY);
        } catch (LedgerException failure) {
            refused = failure;
        }
        long elapsed = System.nanoTime() - start;
        assertThat(refused).as("the token must be refused").isNotNull();
        assertThat(refused.code()).isEqualTo(TrustCode.ATTESTATION_SIGNATURE_INVALID);
        return elapsed;
    }

    @Test
    @DisplayName("SVC-GATE-41: a token for an author with a live key (signed by another key pair) and one for a key that is not live are both ATTESTATION_SIGNATURE_INVALID, and the median time of the answer without a key is more than half of the median with a key")
    void gate41_noKeyCostsAsMuchAsALiveKey() {
        KeyPair live = TestKeyRing.newPair();
        String liveId = PublicKeys.fingerprint(live.getPublic());
        HostKey row = HostKey.register(1L, "pc-timing", PublicKeys.encode(live.getPublic()), liveId, "cli:tester", NOW,
                null);
        SignedAttestationVerifier verifier = new SignedAttestationVerifier(new InMemoryKeys(row),
                new AttestationProperties(Duration.ofMinutes(5)), Clock.fixed(NOW, ZoneOffset.UTC));
        KeyPair stranger = TestKeyRing.newPair();
        // both are signed by a key pair that is not the one registered: one names the live key id, the other an unknown one
        String withKey = TestKeyRing.token(stranger, liveId, "claude:s-1", TOOL, KEY, NOW);
        String withoutKey = TestKeyRing.token(stranger, PublicKeys.fingerprint(stranger.getPublic()), "claude:s-1", TOOL,
                KEY, NOW);

        // the refusals are logged by the verifier, one line each: not the subject of this case
        Logger logger = (Logger) LoggerFactory.getLogger(SignedAttestationVerifier.class);
        Level previous = logger.getLevel();
        logger.setLevel(Level.OFF);
        long[] measuredWithKey = new long[ROUNDS];
        long[] measuredWithoutKey = new long[ROUNDS];
        try {
            for (int round = 0; round < WARM_UP_ROUNDS; round++) {
                timeOf(verifier, withKey);
                timeOf(verifier, withoutKey);
            }
            for (int round = 0; round < ROUNDS; round++) {
                measuredWithKey[round] = timeOf(verifier, withKey);
                measuredWithoutKey[round] = timeOf(verifier, withoutKey);
            }
        } finally {
            logger.setLevel(previous);
        }
        long medianWithKey = median(measuredWithKey);
        long medianWithoutKey = median(measuredWithoutKey);

        assertThat(medianWithoutKey)
                .as("median without a key %d ns, with a key %d ns: the no-key case must run an Ed25519 check too",
                        medianWithoutKey, medianWithKey)
                .isGreaterThan(medianWithKey / 2);
    }
}
