// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import org.veridger.testformat.XmlCaseMerger;
import java.util.function.Supplier;
import org.commonmark.parser.Parser;
import org.commonmark.parser.IncludeSourceSpans;
import java.time.Clock;
import org.veridger.application.gate.AttestationProperties;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.database.jdbc.LedgerJdbcConfiguration;
import org.veridger.database.repository.HostKeyStateRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * What an application imports to use the ledger services: the services themselves and the Spring Data JDBC
 * setup of the database module. The DataSource, the UTC {@code Clock} and the transaction manager come from the
 * application (see {@code LedgerDatabaseConfiguration} and the data source configuration of the database module).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AttestationProperties.class, ServiceAccountProperties.class})
@Import(LedgerJdbcConfiguration.class)
@ComponentScan(basePackageClasses = LedgerApplicationConfiguration.class)
public class LedgerApplicationConfiguration {

    /** A new merger for each upload or file: it accumulates what it reads. */
    @Bean
    Supplier<XmlCaseMerger> xmlCaseMergers() {
        return XmlCaseMerger::new;
    }

    /** The parser of {@code RecordItems}; a {@code @Bean} method because it is a class of a library. */
    @Bean
    public Parser recordItemParser() {
        return Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
    }

    /** A bean method because the key for the tokens of an unknown host key is made here, once for the process. */
    @Bean
    SignedAttestationVerifier signedAttestationVerifier(HostKeyStateRepository keys, AttestationProperties properties, Clock clock) {
        return new SignedAttestationVerifier(keys, properties, clock, SignedAttestationVerifier.newDummyKey());
    }
}
