// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.time.Clock;
import java.time.Instant;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.HistoryMilestoneFillRepository;
import org.veridger.database.repository.HistoryMilestoneRepository;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestTagFillRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaFileApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaPlacement;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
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
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestSchemaServices {

    public static SchemaHistoryRepository history(DataSource dataSource) {
        return new SchemaHistoryRepository(JdbcClient.create(dataSource), dataSource);
    }

    /**
     * Adds the mark that a completed {@code migrate} of 14.2.2 leaves on a database at V35, as that release writes it: one row of
     * {@code schema_history} with version 35, the attempt after the highest one of V35, the script {@code release-line:14.2.2},
     * the digest of the shipped V35 file and the outcome SUCCEEDED. A database made by the shipped files up to V35 and this mark
     * is the database that 14.2.2 leaves; this release only reads the mark ({@code UpgradePath}).
     */
    public static void markAs1422(DataSource dataSource, Instant at) {
        SchemaHistoryRepository history = history(dataSource);
        int attempt = history.rows().stream().filter(row -> row.version() == 35).mapToInt(Row::attempt).max().orElse(0) + 1;
        MigrationFile v35 = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)
                .stream().filter(file -> file.version() == 35).findFirst().orElseThrow();
        // the script as the contract of 14.2.2 fixes it, written out here and not taken from the code that reads it
        history.append(new Row(35, attempt, "release-line:14.2.2", v35.digest(), at, Outcome.SUCCEEDED));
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
        return migrator(dataSource, properties, clock, sqlBuilder, history(dataSource));
    }

    /** The same with the history a test hands in (one that decides when two runners go on). */
    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock, SqlBuilder sqlBuilder,
            SchemaHistoryRepository history) {
        ProxyFactory proxy = new ProxyFactory(new SchemaFileApplier(dataSource, history,
                new MigrationDataCheckRepository(JdbcClient.create(dataSource), sqlBuilder), historyMilestoneFill(dataSource),
                testTagFill(dataSource)));
        proxy.setProxyTargetClass(true);
        // typed as TransactionManager on purpose: the overload for a PlatformTransactionManager is the deprecated one
        TransactionManager transactions = new DataSourceTransactionManager(dataSource);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        SchemaFileApplier applier = (SchemaFileApplier) proxy.getProxy(TestSchemaServices.class.getClassLoader());
        return new SchemaMigrator(history, applier, placement(dataSource), new PathMatchingResourcePatternResolver(), properties,
                clock, sqlBuilder, encodings(dataSource, sqlBuilder));
    }

    /** The schema placement service over the data source, called through Spring's transaction interceptor. */
    public static SchemaPlacement placement(DataSource dataSource) {
        ProxyFactory proxy = new ProxyFactory(new SchemaPlacement(new SchemaPlacementRepository(JdbcClient.create(dataSource))));
        proxy.setProxyTargetClass(true);
        TransactionManager transactions = new DataSourceTransactionManager(dataSource);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return (SchemaPlacement) proxy.getProxy(TestSchemaServices.class.getClassLoader());
    }

    public static SchemaVerifier verifier(DataSource dataSource, SchemaProperties properties) {
        return new SchemaVerifier(history(dataSource), new PathMatchingResourcePatternResolver(), properties);
    }

    /** The step after the schema file that made the table of the milestones of the history rows. */
    public static HistoryMilestoneFillRepository historyMilestoneFill(DataSource dataSource) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        return new HistoryMilestoneFillRepository(jdbc, new HistoryMilestoneRepository(jdbc, new JdbcTemplate(dataSource)));
    }

    /** The step of the schema file that made the tables of the tags of the test cases. */
    public static TestTagFillRepository testTagFill(DataSource dataSource) {
        return new TestTagFillRepository(JdbcClient.create(dataSource), new JdbcTemplate(dataSource));
    }

    public static UtcSessionCheck utcCheck(DataSource dataSource, Clock clock) {
        return new UtcSessionCheck(sessionClock(dataSource), clock);
    }

    public static GrantApplier grants(DataSource dataSource) {
        ProxyFactory proxy = new ProxyFactory(
                new GrantApplier(dataSource, new SchemaPlacementRepository(JdbcClient.create(dataSource))));
        proxy.setProxyTargetClass(true);
        TransactionManager transactions = new DataSourceTransactionManager(dataSource);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return (GrantApplier) proxy.getProxy(TestSchemaServices.class.getClassLoader());
    }
}
