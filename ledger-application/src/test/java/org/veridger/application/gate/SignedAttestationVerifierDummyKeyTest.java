// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.slf4j.LoggerFactory;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.model.HostKey;

/**
 * SVC-GATE-41 (audit2 S6): a token whose key id is not live is answered after the same work as one for a live key, so the time
 * of the answer does not tell which keys exist: its signature is checked with Ed25519 against the dummy key of the verifier.
 * The test gives the verifier a dummy key whose private half it holds. Which check ran is then a fact the test can see, not a
 * measurement of time: a token signed with that private half passes the check and is still refused.
 */
@VeridgerKind("UNIT")
@ResourceLock(value = SignedAttestationVerifierDummyKeyTest.VERIFIER_LOG, mode = ResourceAccessMode.READ_WRITE)
class SignedAttestationVerifierDummyKeyTest {

    /**
     * The log of {@link SignedAttestationVerifier}, which this class reads: a test that makes the verifier log while this class runs
     * takes it for reading, so that its lines never mix with the lines this class reads.
     */
    static final String VERIFIER_LOG = "the log of org.veridger.application.gate.SignedAttestationVerifier";

    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");
    private static final String TOOL = "ledger_issue_save";
    private static final String KEY = "op-key-1";
    private static final String AUTHOR = "claude:s-1";

    /** The lookup of the host keys: the one live key, nothing else. */
    private static HostKeyStateRepository onlyKey(HostKey live) {
        HostKeyStateRepository keys = mock(HostKeyStateRepository.class);
        when(keys.findLiveByFingerprint(anyString())).thenReturn(Optional.empty());
        when(keys.findLiveByFingerprint(live.fingerprint())).thenReturn(Optional.of(live));
        return keys;
    }

    /** The lines the verifier logged while {@code token} was refused, after checking that it was refused as a bad signature. */
    private static List<ILoggingEvent> refusal(SignedAttestationVerifier verifier, String token) {
        Logger logger = (Logger) LoggerFactory.getLogger(SignedAttestationVerifier.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        Level previous = logger.getLevel();
        logger.setLevel(Level.INFO);
        logger.addAppender(events);
        try {
            assertThatThrownBy(() -> verifier.verifyForWrite(token, new ToolCall.Digested(TOOL, TestKeyRing.DIRECT_DIGEST), KEY))
                    .isInstanceOfSatisfying(LedgerException.class,
                            refused -> assertThat(refused.code()).isEqualTo(TrustCode.ATTESTATION_SIGNATURE_INVALID));
        } finally {
            logger.detachAppender(events);
            logger.setLevel(previous);
        }
        return List.copyOf(events.list);
    }

    private static boolean logged(List<ILoggingEvent> lines, Level level, String text) {
        return lines.stream().anyMatch(line -> line.getLevel() == level && line.getFormattedMessage().contains(text));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0562")
    @Test
    @DisplayName("SVC-GATE-41 / WCL-05: a token for a key id that is not live is checked with Ed25519 against the dummy key: one signed by another pair fails that check, one signed by the private half of the dummy key passes it and is still refused; both answers are ATTESTATION_SIGNATURE_INVALID, as for a live key whose signature does not match")
    void aTokenWithoutALiveKeyIsCheckedAgainstTheDummyKey() {
        KeyPair live = TestKeyRing.newPair();
        String liveId = PublicKeys.fingerprint(live.getPublic());
        HostKey row = HostKey.register(1L, "pc-dummy", PublicKeys.encode(live.getPublic()), liveId, "cli:tester", NOW, null);
        KeyPair dummy = TestKeyRing.newPair();
        SignedAttestationVerifier verifier = new SignedAttestationVerifier(onlyKey(row),
                new AttestationProperties(Duration.ofMinutes(5)), Clock.fixed(NOW, ZoneOffset.UTC),
                PublicKeys.encode(dummy.getPublic()));
        KeyPair stranger = TestKeyRing.newPair();
        String unknownId = PublicKeys.fingerprint(stranger.getPublic());

        List<ILoggingEvent> withKey = refusal(verifier, TestKeyRing.token(stranger, liveId, AUTHOR, TOOL, KEY, NOW));
        assertThat(logged(withKey, Level.INFO, "the signature does not match the live host key " + liveId)).isTrue();

        List<ILoggingEvent> withoutKey = refusal(verifier, TestKeyRing.token(stranger, unknownId, AUTHOR, TOOL, KEY, NOW));
        assertThat(logged(withoutKey, Level.INFO, "no live host key " + unknownId + " is registered"))
                .as("the signature was checked and failed").isTrue();
        assertThat(logged(withoutKey, Level.WARN, "verified under the dummy key")).isFalse();

        List<ILoggingEvent> underDummy = refusal(verifier, TestKeyRing.token(dummy, unknownId, AUTHOR, TOOL, KEY, NOW));
        assertThat(logged(underDummy, Level.WARN, "verified under the dummy key and is refused: no live host key " + unknownId))
                .as("only an Ed25519 check against the dummy key passes for this signature").isTrue();
        assertThat(logged(underDummy, Level.INFO, "is registered")).as("the check did not fail").isFalse();
    }
}
