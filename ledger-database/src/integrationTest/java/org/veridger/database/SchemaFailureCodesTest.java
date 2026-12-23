// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SessionClockRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaFileApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestSchemaServices;

/**
 * SCH-033: every failure of the migrator, the verifier and the UTC check is an {@link InfrastructureException} with the code of
 * the domain module, the documented arguments and, where the database or a file failed, its cause. The codes that no other case
 * provokes are made here (one throw each, with a stand-in for the part that fails); the codes that the cases of SchemaMigratorTest,
 * SchemaHistoryTest, DatabaseEncodingTest, GrantTemplateTest, JvmZoneTest and TimeZoneTest provoke are not made again, the list of
 * the codes is checked as a whole. No test here reads a message wording.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class SchemaFailureCodesTest {

    private static final String VALID_FILE = "CREATE TABLE schema_failure_codes (id INTEGER);\n";

    private static String locationOf(Path directory) {
        return directory.toUri().toString();
    }

    private static void writeValid(Path directory, String name) throws IOException {
        Files.writeString(directory.resolve(name), VALID_FILE);
    }

    private static InfrastructureException failureOf(Runnable call) {
        return catchThrowableOfType(InfrastructureException.class, call::run);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0299")
    @Test
    @DisplayName("SCH-033: a file with a name that is no version, two files of one version and a gap in the versions are SCHEMA_FILE_NAME_INVALID, SCHEMA_VERSION_DUPLICATE and SCHEMA_VERSION_GAP with the file name, the version and the two versions as arguments")
    void theFilesOfTheSchemaAreRefusedWithTheirCodes(@TempDir Path directory) throws IOException {
        Path badName = Files.createDirectory(directory.resolve("bad-name"));
        writeValid(badName, "V1x.sql");
        InfrastructureException invalid = failureOf(
                () -> MigrationFile.load(new PathMatchingResourcePatternResolver(), locationOf(badName)));
        assertThat(invalid.code()).isEqualTo(InfrastructureCode.SCHEMA_FILE_NAME_INVALID);
        assertThat(invalid.args()).containsExactly("V1x.sql");

        Path duplicate = Files.createDirectory(directory.resolve("duplicate"));
        writeValid(duplicate, "V1__first.sql");
        writeValid(duplicate, "V1__second.sql");
        InfrastructureException twice = failureOf(
                () -> MigrationFile.load(new PathMatchingResourcePatternResolver(), locationOf(duplicate)));
        assertThat(twice.code()).isEqualTo(InfrastructureCode.SCHEMA_VERSION_DUPLICATE);
        assertThat(twice.args()).containsExactly("1");

        Path gap = Files.createDirectory(directory.resolve("gap"));
        writeValid(gap, "V1__first.sql");
        writeValid(gap, "V3__third.sql");
        List<MigrationFile> files = MigrationFile.load(new PathMatchingResourcePatternResolver(), locationOf(gap));
        InfrastructureException missing = failureOf(() -> MigrationFile.requireContiguous(files));
        assertThat(missing.code()).isEqualTo(InfrastructureCode.SCHEMA_VERSION_GAP);
        assertThat(missing.args()).containsExactly("2", "3");
    }

    /** A resolver whose folder cannot be read, as an unreadable location of the files is. */
    @NullMarked
    private static final class UnreadableFolder extends PathMatchingResourcePatternResolver {

        private final IOException problem = new IOException("the folder cannot be read");

        @Override
        public Resource[] getResources(String locationPattern) throws IOException {
            throw problem;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0296")
    @Test
    @DisplayName("SCH-033: a location whose files cannot be read is SCHEMA_FILES_UNREADABLE with the location as its argument and the read failure as its cause")
    void aLocationThatCannotBeReadIsRefusedWithItsCause(@TempDir Path directory) {
        UnreadableFolder resolver = new UnreadableFolder();
        String location = locationOf(directory);

        InfrastructureException failure = failureOf(() -> MigrationFile.load(resolver, location));

        assertThat(failure.code()).isEqualTo(InfrastructureCode.SCHEMA_FILES_UNREADABLE);
        assertThat(failure.args()).containsExactly(location);
        assertThat(failure.getCause()).isSameAs(resolver.problem);
    }

    /** A history whose database cannot be connected to. */
    private static final class UnreachableHistory extends SchemaHistoryRepository {

        private final CannotGetJdbcConnectionException problem = new CannotGetJdbcConnectionException(
                "no connection", new SQLException("refused"));

        UnreachableHistory() {
            super(mock(JdbcClient.class), mock(DataSource.class));
        }

        @Override
        public Session session() {
            throw problem;
        }

        @Override
        public boolean tableExists() {
            throw problem;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0298")
    @Test
    @DisplayName("SCH-033: a database that cannot be connected to is SCHEMA_DATABASE_UNREACHABLE with no argument and the connection failure as its cause, for the verifier and for the session zone check")
    void aDatabaseThatCannotBeReachedIsRefusedWithItsCause(@TempDir Path directory) throws IOException {
        writeValid(directory, "V1__first.sql");
        UnreachableHistory history = new UnreachableHistory();
        SchemaVerifier verifier = new SchemaVerifier(history, new PathMatchingResourcePatternResolver(),
                new SchemaProperties(locationOf(directory), true, SchemaProperties.DEFAULT_NAME));

        InfrastructureException verified = failureOf(verifier::verify);

        assertThat(verified.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
        assertThat(verified.args()).isEmpty();
        assertThat(verified.getCause()).isSameAs(history.problem);

        CannotGetJdbcConnectionException connection = new CannotGetJdbcConnectionException("no connection",
                new SQLException("refused"));
        SessionClockRepository unreachableClock = new SessionClockRepository(mock(JdbcClient.class)) {
            @Override
            public Optional<java.time.LocalDateTime> sessionTimestamp() {
                throw connection;
            }
        };
        InfrastructureException checked = failureOf(new UtcSessionCheck(unreachableClock, Clock.systemUTC())::verifySessionZone);
        assertThat(checked.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
        assertThat(checked.args()).isEmpty();
        assertThat(checked.getCause()).isSameAs(connection);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0300")
    @Test
    @DisplayName("SCH-033: a session whose clock gives no value is SESSION_CLOCK_UNREADABLE with no argument")
    void aSessionClockWithoutAValueIsRefused() {
        SessionClockRepository silentClock = new SessionClockRepository(mock(JdbcClient.class)) {
            @Override
            public Optional<java.time.LocalDateTime> sessionTimestamp() {
                return Optional.empty();
            }
        };

        InfrastructureException failure = failureOf(new UtcSessionCheck(silentClock, Clock.systemUTC())::verifySessionZone);

        assertThat(failure.code()).isEqualTo(InfrastructureCode.SESSION_CLOCK_UNREADABLE);
        assertThat(failure.args()).isEmpty();
    }

    /** A history that is not there and cannot be created, as a database does that refuses the table for another reason. */
    private static final class UncreatableHistory extends SchemaHistoryRepository {

        private final DataAccessResourceFailureException problem = new DataAccessResourceFailureException(
                "the table cannot be created");

        UncreatableHistory(DataSource dataSource) {
            super(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource), dataSource);
        }

        @Override
        public boolean tableExists() {
            return false;
        }

        @Override
        public void createTable() {
            throw problem;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0295")
    @Test
    @DisplayName("SCH-033: a history table that cannot be created and is not there afterwards is SCHEMA_HISTORY_NOT_CREATED with no argument and the failure of the creation as its cause")
    void aHistoryTableThatCannotBeCreatedIsRefusedWithItsCause(Databases databases, @TempDir Path directory)
            throws IOException {
        writeValid(directory, "V1__first.sql");
        DataSource dataSource = databases.newDataSource();
        SqlBuilder sqlBuilder = new SqlBuilder(dataSource);
        UncreatableHistory history = new UncreatableHistory(dataSource);
        SchemaMigrator migrator = new SchemaMigrator(history, new SchemaFileApplier(dataSource, history,
                new MigrationDataCheckRepository(JdbcClient.create(dataSource), sqlBuilder),
                TestSchemaServices.historyMilestoneFill(dataSource), TestSchemaServices.testTagFill(dataSource)),
                TestSchemaServices.placement(dataSource), new PathMatchingResourcePatternResolver(),
                new SchemaProperties(locationOf(directory), true, SchemaProperties.DEFAULT_NAME), Clock.systemUTC(),
                sqlBuilder, TestSchemaServices.encodings(dataSource, sqlBuilder));

        InfrastructureException failure = failureOf(migrator::migrate);

        assertThat(failure.code()).isEqualTo(InfrastructureCode.SCHEMA_HISTORY_NOT_CREATED);
        assertThat(failure.args()).isEmpty();
        assertThat(failure.getCause()).isSameAs(history.problem);
    }

    private static List<String> messageKeys(String resource) throws IOException {
        Properties bundle = new Properties();
        try (InputStream in = InfrastructureCode.class.getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            bundle.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return bundle.stringPropertyNames().stream().sorted().toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0297")
    @Test
    @DisplayName("SCH-033: the codes of the migrator, the verifier, the grant applier and the UTC check are the SCHEMA codes and the two zone codes and the clock code of the domain module, and every one has its message in both languages")
    void everyCodeOfTheSchemaFailuresHasItsMessageInBothLanguages() throws IOException {
        List<InfrastructureCode> codes = new ArrayList<>();
        for (InfrastructureCode code : InfrastructureCode.values()) {
            if (code.name().startsWith("SCHEMA_")) {
                codes.add(code);
            }
        }
        codes.addAll(List.of(InfrastructureCode.JVM_ZONE_NOT_UTC, InfrastructureCode.SESSION_ZONE_NOT_UTC,
                InfrastructureCode.SESSION_CLOCK_UNREADABLE));
        assertThat(codes).extracting(InfrastructureCode::name).contains("SCHEMA_FILE_NAME_INVALID",
                "SCHEMA_VERSION_DUPLICATE", "SCHEMA_VERSION_GAP", "SCHEMA_FILES_UNREADABLE",
                "SCHEMA_DATABASE_UNREACHABLE", "SCHEMA_HISTORY_MISSING", "SCHEMA_HISTORY_NOT_CREATED",
                "SCHEMA_APPLIED_FILE_MISSING", "SCHEMA_DIGEST_MISMATCH", "SCHEMA_RECORDED_FAILED",
                "SCHEMA_OUT_OF_ORDER", "SCHEMA_PENDING", "SCHEMA_MIGRATION_FAILED", "SCHEMA_ENCODING_NOT_UTF8",
                "SCHEMA_GRANT_FAILED");
        assertThat(codes).as("SCHEMA_MIGRATION_INTERRUPTED is gone (nobody waits any more, RUN-012)")
                .extracting(InfrastructureCode::name).doesNotContain("SCHEMA_MIGRATION_INTERRUPTED");
        for (String bundle : List.of("/messages/ledger-errors.properties", "/messages/ledger-errors_ko.properties")) {
            assertThat(messageKeys(bundle)).as(bundle).containsAll(codes.stream().map(InfrastructureCode::messageKey)
                    .toList());
        }
    }
}
