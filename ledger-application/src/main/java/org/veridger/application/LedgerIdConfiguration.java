// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.security.SecureRandom;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.IdGenerator;
import org.springframework.util.JdkIdGenerator;

/**
 * The one generator of random ids of the Spring applications (trace ids of a server failure), Spring's {@link IdGenerator},
 * and the one random source of the ledger services (secrets, codes, salts, keys and IVs), each as a bean, so that a test can
 * replace it and no class makes one itself. It is found by the component scan of {@link LedgerApplicationConfiguration}.
 */
@Configuration(proxyBeanMethods = false)
public class LedgerIdConfiguration {

    /** The name of the random source: other modules of the product have a {@link SecureRandom} of their own, so it is asked for by name. */
    public static final String RANDOM = "ledgerSecureRandom";

    @Bean
    IdGenerator idGenerator() {
        return new JdkIdGenerator();
    }

    @Bean(name = RANDOM)
    SecureRandom ledgerSecureRandom() {
        return new SecureRandom();
    }
}
