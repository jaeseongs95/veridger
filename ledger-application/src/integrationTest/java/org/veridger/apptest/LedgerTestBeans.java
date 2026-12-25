// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.time.Clock;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.veridger.application.LedgerApplicationConfiguration;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.support.LedgerTestFixtures;
import org.veridger.application.support.RecordingDataSource;
import org.veridger.application.support.TestClock;

/**
 * What every context of the service tests adds to the application, whatever its database: the injected UTC clock, the recording of
 * the SQL texts at the data source, the fixtures of a context, and the host key pair that signs for the authors of the tests.
 *
 * <p>This class lives outside {@code org.veridger.application} on purpose: the application scans its own package for components,
 * and a test configuration that it found by itself would be part of every context.
 *
 * <p>The signing verifier stands on the ledger services ({@link LedgerApplicationConfiguration}: the real verifier and the host key
 * service) and on the transaction manager of the data source, which Spring Boot makes
 * ({@link DataSourceTransactionManagerAutoConfiguration}) unless the application declares its own; so it imports both. The
 * application of the tests imports the same classes, and Spring registers each of them once.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(LedgerApplicationConfiguration.class)
@ImportAutoConfiguration(DataSourceTransactionManagerAutoConfiguration.class)
public class LedgerTestBeans {

    @Bean
    static BeanPostProcessor recordingDataSource() {
        return new RecordingDataSource.Installer();
    }

    @Bean
    TestClock clock() {
        return new TestClock(TestClock.START);
    }

    @Bean
    LedgerTestFixtures ledgerTestFixtures() {
        return new LedgerTestFixtures();
    }

    /** The host key pair of the test PC; the hook of the service tests (see {@link SigningAttestationVerifier}). */
    @Bean
    TestKeyRing testKeyRing() {
        return new TestKeyRing();
    }

    /** The key source of the OIDC verifier: no test fetches the keys of an issuer over the network. */
    @Bean
    @Primary
    StubOidcKeys stubOidcKeys() {
        return new StubOidcKeys();
    }

    /**
     * Signs the plain authors of the service tests with the host key of the context and hands the signed attestation to the real
     * verifier. It is the primary {@link org.veridger.application.gate.AttestationVerifier} of the context; the real one stays a
     * bean of its own type for the tests of the verification.
     */
    @Bean
    @Primary
    SigningAttestationVerifier signingAttestationVerifier(SignedAttestationVerifier real, TestKeyRing keys, Clock clock,
            HostKeyService hostKeys, PlatformTransactionManager transactions) {
        return new SigningAttestationVerifier(real, keys, clock, hostKeys, transactions);
    }
}
