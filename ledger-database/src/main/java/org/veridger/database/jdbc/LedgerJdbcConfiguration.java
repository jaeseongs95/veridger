// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.jdbc;

import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.NullMarked;
import org.veridger.database.repository.IssueRepository;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.value.ActorId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.jdbc.core.convert.JdbcCustomConversions;
import org.springframework.data.jdbc.core.mapping.JdbcMappingContext;
import org.springframework.data.jdbc.repository.config.AbstractJdbcConfiguration;
import org.springframework.data.jdbc.repository.config.EnableJdbcAuditing;
import org.springframework.data.jdbc.repository.config.EnableJdbcRepositories;
import org.springframework.data.relational.RelationalManagedTypes;
import org.springframework.data.relational.core.mapping.NamingStrategy;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.RollbackOn;
import org.veridger.database.validation.LedgerValidationConfiguration;

/**
 * Spring Data JDBC for the ledger: unquoted lower-case identifiers, as in the schema files, the
 * converters of {@link LedgerConverters}, and auditing of {@code created_by} from the actor of the request.
 *
 * <p>A transaction rolls back for every exception that leaves it. By default Spring commits when it is a checked one, which would
 * keep the half of a write that was done before the failure. Said here once for every {@code @Transactional} of the programs; the
 * proxies are those that Spring Boot would make.
 */
@Configuration(proxyBeanMethods = false)
@EnableJdbcRepositories(basePackageClasses = IssueRepository.class)
@EnableJdbcAuditing(auditorAwareRef = "ledgerAuditorAware")
@EnableTransactionManagement(proxyTargetClass = true, rollbackOn = RollbackOn.ALL_EXCEPTIONS)
@ComponentScan(basePackageClasses = IssueRepository.class)
@Import(LedgerValidationConfiguration.class)
public class LedgerJdbcConfiguration extends AbstractJdbcConfiguration {

    /**
     * Our DDL and the hand-written statements use lower-case unquoted identifiers; Spring Data JDBC quotes identifiers by
     * default, and is told to write them the same way. The {@code Optional} parameter is not ours: it is the signature of the method
     * of Spring Data's {@code AbstractJdbcConfiguration} that this overrides.
     */
    @NullMarked
    @Override
    @Bean
    public JdbcMappingContext jdbcMappingContext(Optional<NamingStrategy> namingStrategy,
            JdbcCustomConversions customConversions, RelationalManagedTypes jdbcManagedTypes) {
        JdbcMappingContext context = super.jdbcMappingContext(namingStrategy, customConversions, jdbcManagedTypes);
        context.setForceQuote(false);
        return context;
    }

    @NullMarked
    @Override
    protected List<?> userConverters() {
        return LedgerConverters.all();
    }

    /**
     * The actor bound by {@link ActorScope}; saving without an actor fails loudly, there is no default author. A
     * {@code @Bean} method because the type is Spring Data's {@code AuditorAware} (an external interface) and the actor
     * is read from a {@code ScopedValue} that the request code binds; there is no class of ours to make a component of.
     */
    @Bean
    AuditorAware<ActorId> ledgerAuditorAware() {
        return () -> {
            if (!ActorScope.CURRENT.isBound()) {
                throw new IllegalStateException("no actor is bound: writes run inside an ActorScope");
            }
            return Optional.of(ActorScope.CURRENT.get());
        };
    }
}
