// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.time.Clock;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.HistoryMilestoneFillRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestTagFillRepository;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaGuard;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaPlacement;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;
import org.veridger.testplatform.database.SchemaServices;

/**
 * The schema services of the product over a data source a test hands in, for the tests that run the migration by hand and do not
 * start the context of an application. {@link SchemaServices} assembles them by a small container, so a file and its history row
 * are one transaction here too. The data source decides the schema ({@link TestDatabase#scoped}); nothing here picks one.
 *
 * <p>A test of the wiring itself uses a context ({@code SchemaWiringTest}); this class is for the tests of what the services do.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestSchemaServices {

    public static SchemaHistoryRepository history(DataSource dataSource) {
        return SchemaServices.service(SchemaHistoryRepository.class, dataSource);
    }

    /** The encoding probes of the dialect that the {@code sqlBuilder} reports, over the data source. */
    public static DatabaseEncodingRepository encodings(DataSource dataSource, SqlBuilder sqlBuilder) {
        return SchemaServices.service(DatabaseEncodingRepository.class, dataSource, sqlBuilder);
    }

    public static SessionClockRepository sessionClock(DataSource dataSource) {
        return SchemaServices.service(SessionClockRepository.class, dataSource);
    }

    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock) {
        return SchemaServices.migrator(dataSource, properties, clock);
    }

    /** The same with the {@link SqlBuilder} a test hands in (one that reports another product than the database it runs on). */
    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock,
            SqlBuilder sqlBuilder) {
        return SchemaServices.service(SchemaMigrator.class, dataSource, properties, clock, sqlBuilder);
    }

    /** The same with the history a test hands in (one that decides when two runners go on). */
    public static SchemaMigrator migrator(DataSource dataSource, SchemaProperties properties, Clock clock, SqlBuilder sqlBuilder,
            SchemaHistoryRepository history) {
        return SchemaServices.service(SchemaMigrator.class, dataSource, properties, clock, sqlBuilder, history);
    }

    /** The schema placement service over the data source, called through Spring's transaction proxy. */
    public static SchemaPlacement placement(DataSource dataSource) {
        return SchemaServices.service(SchemaPlacement.class, dataSource);
    }

    public static SchemaVerifier verifier(DataSource dataSource, SchemaProperties properties) {
        return SchemaServices.service(SchemaVerifier.class, dataSource, properties);
    }

    /**
     * The start check of the application over the data source, made as at a start: a refusal stops the container, which throws
     * it wrapped in a {@code BeanCreationException}.
     */
    public static SchemaGuard guard(DataSource dataSource, SchemaProperties properties, Clock clock) {
        return SchemaServices.service(SchemaGuard.class, dataSource, properties, clock);
    }

    /** Whether the account can use the schema, asked over the data source, which is the connections of that account. */
    public static ApplicationAccountAccess accountAccess(@Nullable String account, DataSource dataSource,
            SchemaProperties properties) {
        return SchemaServices.accountAccess(account, dataSource, properties);
    }

    /** The step after the schema file that made the table of the milestones of the history rows. */
    public static HistoryMilestoneFillRepository historyMilestoneFill(DataSource dataSource) {
        return SchemaServices.service(HistoryMilestoneFillRepository.class, dataSource);
    }

    /** The step of the schema file that made the tables of the tags of the test cases. */
    public static TestTagFillRepository testTagFill(DataSource dataSource) {
        return SchemaServices.service(TestTagFillRepository.class, dataSource);
    }

    public static UtcSessionCheck utcCheck(DataSource dataSource, Clock clock) {
        return SchemaServices.service(UtcSessionCheck.class, dataSource, clock);
    }

    public static GrantApplier grants(DataSource dataSource) {
        return SchemaServices.service(GrantApplier.class, dataSource);
    }
}
