// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.security.Provider;
import java.security.Security;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.AttestationProperties;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.HostKeyStateRepository;

/**
 * OCV-22: the host attestation check cannot be made on a Java runtime without Ed25519: it refuses to start
 * ({@code IllegalStateException} naming the missing generator) instead of starting without the key that keeps the time of
 * an answer for an unknown host key equal to that for a known one. The provider is out of the provider list of this test
 * JVM for the construction only and is put back in its place in {@code finally}; no other test of the JVM runs meanwhile.
 */
@VeridgerKind("UNIT")
@Isolated("takes the Ed25519 providers out of the security provider list of the JVM")
class SignedAttestationVerifierProviderTest {

    /** The verifier as the application makes it. */
    private static SignedAttestationVerifier verifier(HostKeyStateRepository keys, AttestationProperties properties) {
        return new LedgerApplicationConfiguration().signedAttestationVerifier(keys, properties,
                Clock.fixed(TestClock.START, ZoneOffset.UTC));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0486")
    @Test
    @DisplayName("OCV-22: without an Ed25519 provider the attestation verifier is not made (IllegalStateException: This JDK has no Ed25519 key pair generator); with the provider back it is")
    void noVerifierWithoutEd25519() {
        // the construction reads no key; the repository is used by the checks only
        HostKeyStateRepository keys = mock(HostKeyStateRepository.class);
        AttestationProperties properties = new AttestationProperties(Duration.ofMinutes(5));
        Provider[] before = Security.getProviders();
        Provider[] ed25519 = Security.getProviders("KeyPairGenerator.Ed25519");
        assertThat(ed25519).isNotEmpty();
        try {
            for (Provider provider : ed25519) {
                Security.removeProvider(provider.getName());
            }
            assertThatThrownBy(() -> verifier(keys, properties))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 key pair generator");
        } finally {
            for (Provider provider : ed25519) {
                Security.insertProviderAt(provider, Arrays.asList(before).indexOf(provider) + 1);
            }
        }
        assertThat(Security.getProviders()).containsExactly(before);
        assertThat(verifier(keys, properties)).isNotNull();
    }
}
