// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.time.Clock;
import javax.sql.DataSource;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.CriterionVersionLinkRepository;
import org.veridger.database.repository.ProjectVersionIdRepair;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaFileApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/**
 * The schema services of the product over a data source a test hands in, for the tests that run the migration by hand and do not
 * start a Spring context. In the product the container makes these (the {@code JdbcClient} and the transaction manager of
 * Boot, the repositories and services as components, {@code LedgerSchemaConfiguration}); here the same objects are put together
 * the same way, with one difference that matters: the service {@link SchemaFileApplier} is called through the transaction
 * interceptor of Spring over the {@code @Transactional} of its method, exactly as the proxy of the container does, so a file and
 * its history row are one transaction here too. The data source decides the schema ({@link TestDatabase#scoped}); nothing here
 * picks one.
 *
 * <p>A test of the wiring itself uses a context ({@code SchemaWiringTest}); this class is for the tests of what the services do.
 */
public final class TestSchemaServices {

    private TestSchemaServices() {
    }

    public static SchemaHistoryRepository history(DataSource dataSource) {
        return new SchemaHistoryRepository(JdbcClient.create(dataSource), dataSource);
    }

    /** The encoding probes of the dialect that the {@code sqlBuilder} reports, over the data source. */
    public static DatabaseEncodingRepository encodings(DataSource dataSource, SqlBuilder sqlBuilder) {
        return new DatabaseEncodingRepository(JdbcClient.create(dataSource), sqlBuilder);
    }

    public static SessionClockRepository sessionClock(DataSource dataSource) {
        return new SessionClockRepository(JdbcClient.create(dataSource));
    }

    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock) {
        return migrator(dataSource, properties, clock, new SqlBuilder(dataSource));
    }

    /** The same with the {@link SqlBuilder} a test hands in (one that reports another product than the database it runs on). */
    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock,
            SqlBuilder sqlBuilder) {
        SchemaHistoryRepository history = history(dataSource);
        ProxyFactory proxy = new ProxyFactory(new SchemaFileApplier(dataSource, history,
                new MigrationDataCheckRepository(JdbcClient.create(dataSource), sqlBuilder),
                new ProjectVersionIdRepair(JdbcClient.create(dataSource)),
                new CriterionVersionLinkRepository(JdbcClient.create(dataSource),
                        new IdAllocator(JdbcClient.create(dataSource)))));
        proxy.setProxyTargetClass(true);
        // typed as TransactionManager on purpose: the overload for a PlatformTransactionManager is the deprecated one
        TransactionManager transactions = new DataSourceTransactionManager(dataSource);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        SchemaFileApplier applier = (SchemaFileApplier) proxy.getProxy(TestSchemaServices.class.getClassLoader());
        return new SchemaMigrator(history, applier, new PathMatchingResourcePatternResolver(), properties, clock, sqlBuilder,
                encodings(dataSource, sqlBuilder));
    }

    public static SchemaVerifier verifier(DataSource dataSource, SchemaProperties properties) {
        return new SchemaVerifier(history(dataSource), new PathMatchingResourcePatternResolver(), properties);
    }

    public static UtcSessionCheck utcCheck(DataSource dataSource, Clock clock) {
        return new UtcSessionCheck(sessionClock(dataSource), clock);
    }

    public static GrantApplier grants(DataSource dataSource) {
        return new GrantApplier(dataSource);
    }
}
