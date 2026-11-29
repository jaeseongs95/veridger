// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.time.Clock;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The stand-in of the hook for an application that restarts on the schema of a running one
 * ({@link LedgerTestRunners#restartOf}): the same host key pair as the running context ({@link TestKeyRing} is a bean of the
 * restart that the runner gives), so the host key that is registered in the schema already signs for the restarted application
 * too. Like the running context, it is the primary verifier, and the real one stays a bean of its own type.
 */
@TestConfiguration(proxyBeanMethods = false)
class RestartSigning {

    @Bean
    @Primary
    SigningAttestationVerifier signingAttestationVerifier(SignedAttestationVerifier real, TestKeyRing keys, Clock clock,
            HostKeyService hostKeys, PlatformTransactionManager transactions) {
        return new SigningAttestationVerifier(real, keys, clock, hostKeys, transactions);
    }
}
