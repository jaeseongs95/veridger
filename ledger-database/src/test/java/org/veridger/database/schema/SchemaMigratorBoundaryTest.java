// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.DatabaseEncodingRepository.EncodingProbe;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * Unit tests for {@link SchemaMigrator} covering connection loss, concurrent schema and table creation races,
 * latest-failed refusal, duplicate-key peer failure, pre-existing claim row handling, and transaction exceptions.
 */
@VeridgerKind("UNIT")
class SchemaMigratorBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final String V1_SQL = "CREATE TABLE t_unit (id INTEGER NOT NULL);\n";

    private static void writeV1(Path dir) throws IOException {
        Files.writeString(dir.resolve("V1__unit.sql"), V1_SQL, StandardCharsets.UTF_8);
    }

    private static DatabaseEncodingRepository mockUtf8Encodings() {
        DatabaseEncodingRepository encodings = mock(DatabaseEncodingRepository.class);
        when(encodings.encodingProbe()).thenReturn(
                new EncodingProbe(SqlBuilder.ENCODING_PROBE_CODE_POINTS, SqlBuilder.ENCODING_PROBE_TEXT));
        return encodings;
    }

    private static SchemaMigrator newMigrator(SchemaHistoryRepository repo, SchemaFileApplier applier, Path dir,
            SqlBuilder sqlBuilder, DatabaseEncodingRepository encodings) {
        return newMigrator(repo, applier, mock(SchemaPlacement.class), dir, sqlBuilder, encodings);
    }

    private static SchemaMigrator newMigrator(SchemaHistoryRepository repo, SchemaFileApplier applier,
            SchemaPlacement placement, Path dir, SqlBuilder sqlBuilder,
            DatabaseEncodingRepository encodings) {
        return new SchemaMigrator(repo, applier, placement, new PathMatchingResourcePatternResolver(),
                new SchemaProperties(dir.toUri().toString(), true, "ledger_s"), FIXED_CLOCK, sqlBuilder, encodings,
                mock(MigrationDataCheckRepository.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6531")
    @Test
    @DisplayName("a data check that refuses the file inside its attempt reaches the caller as SCHEMA_DATA_CONFLICT and records no attempt; a data check that fails with a database error is a failed attempt")
    void aDataCheckRefusalRecordsNoAttemptAndADataCheckErrorIsAFailedAttempt(@TempDir Path dir) throws IOException {
        writeV1(dir);
        InfrastructureException conflict = new InfrastructureException(InfrastructureCode.SCHEMA_DATA_CONFLICT,
                List.of("1", "V1__unit.sql", "some.check=2", "2"));
        SchemaHistoryRepository refusedRepo = mock(SchemaHistoryRepository.class);
        SchemaFileApplier refusing = mock(SchemaFileApplier.class);
        when(refusedRepo.tableExists()).thenReturn(true);
        when(refusedRepo.rows()).thenReturn(List.of());
        doThrow(conflict).when(refusing).apply(any(MigrationFile.class), eq(1), eq(T0));

        assertThatThrownBy(newMigrator(refusedRepo, refusing, dir, mock(SqlBuilder.class), mockUtf8Encodings())::migrate)
                .isSameAs(conflict);
        verify(refusing, never()).recordFailure(any(), anyInt(), any());

        SchemaHistoryRepository erroredRepo = mock(SchemaHistoryRepository.class);
        SchemaFileApplier erroring = mock(SchemaFileApplier.class);
        when(erroredRepo.tableExists()).thenReturn(true);
        when(erroredRepo.rows()).thenReturn(List.of());
        doThrow(new DataAccessResourceFailureException("check failed"))
                .when(erroring).apply(any(MigrationFile.class), eq(1), eq(T0));

        assertThatThrownBy(newMigrator(erroredRepo, erroring, dir, mock(SqlBuilder.class), mockUtf8Encodings())::migrate)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_MIGRATION_FAILED);
                    assertThat(e.args()).containsExactly("1", "V1__unit.sql");
                    assertThat(e.getCause()).hasMessageContaining("check failed");
                });
        verify(erroring).recordFailure(any(MigrationFile.class), eq(1), eq(T0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6532")
    @Test
    @DisplayName("translates connection acquisition failure to schema database unreachable")
    void translatesCannotGetJdbcConnectionToSchemaDatabaseUnreachable(@TempDir Path dir) throws IOException {
        writeV1(dir);
        SchemaHistoryRepository repo = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applier = mock(SchemaFileApplier.class);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        doThrow(new CannotGetJdbcConnectionException("db down")).when(sqlBuilder).requirePostgreSql();

        SchemaMigrator migrator = newMigrator(repo, applier, dir, sqlBuilder, mockUtf8Encodings());
        assertThatThrownBy(migrator::migrate)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
                    assertThat(e.getCause()).isInstanceOf(CannotGetJdbcConnectionException.class);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6533")
    @Test
    @DisplayName("ensure schema continues when peer created schema and rethrows when schema is still absent")
    void ensureSchemaHandlesConcurrentCreationAndRealFailure(@TempDir Path dir) throws IOException {
        writeV1(dir);
        SchemaHistoryRepository repoPeerCreated = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applier = mock(SchemaFileApplier.class);
        SchemaPlacement peerCreated = mock(SchemaPlacement.class);
        doThrow(new DataAccessResourceFailureException("already exists")).doNothing()
                .when(peerCreated).place(eq("ledger_s"), eq(Set.of("schema_history", "t_unit")), any());
        when(repoPeerCreated.schemaExists("ledger_s")).thenReturn(true);
        when(repoPeerCreated.tableExists()).thenReturn(true);
        when(repoPeerCreated.rows()).thenReturn(List.of());

        SchemaMigrator okMigrator = newMigrator(repoPeerCreated, applier, peerCreated, dir, mock(SqlBuilder.class),
                mockUtf8Encodings());
        assertThat(okMigrator.migrate()).containsExactly(1);
        verify(applier).apply(any(MigrationFile.class), eq(1), eq(T0));

        SchemaHistoryRepository repoMissing = mock(SchemaHistoryRepository.class);
        SchemaPlacement missing = mock(SchemaPlacement.class);
        doThrow(new DataAccessResourceFailureException("permission denied"))
                .when(missing).place(eq("ledger_s"), eq(Set.of("schema_history", "t_unit")), any());
        when(repoMissing.schemaExists("ledger_s")).thenReturn(false);

        SchemaMigrator failingMigrator = newMigrator(repoMissing, applier, missing, dir, mock(SqlBuilder.class),
                mockUtf8Encodings());
        assertThatThrownBy(failingMigrator::migrate)
                .isInstanceOf(DataAccessResourceFailureException.class)
                .hasMessageContaining("permission denied");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7590")
    @Test
    @DisplayName("when the second placement fails too although the schema exists, its failure is thrown with the first one attached, and no file is applied")
    void aPlacementThatFailsTwiceKeepsBothFailures(@TempDir Path dir) throws IOException {
        writeV1(dir);
        SchemaHistoryRepository repo = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applier = mock(SchemaFileApplier.class);
        SchemaPlacement placement = mock(SchemaPlacement.class);
        DataAccessResourceFailureException first = new DataAccessResourceFailureException("table exists");
        DataAccessResourceFailureException second = new DataAccessResourceFailureException("table still exists");
        doThrow(first).doThrow(second).when(placement).place(eq("ledger_s"), eq(Set.of("schema_history", "t_unit")), any());
        when(repo.schemaExists("ledger_s")).thenReturn(true);

        SchemaMigrator migrator = newMigrator(repo, applier, placement, dir, mock(SqlBuilder.class), mockUtf8Encodings());

        assertThatThrownBy(migrator::migrate).isSameAs(second).hasSuppressedException(first);
        verify(applier, never()).apply(any(), anyInt(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6534")
    @Test
    @DisplayName("ensure table continues when peer created history table and throws when still missing")
    void ensureTableHandlesConcurrentCreationAndFailure(@TempDir Path dir) throws IOException {
        writeV1(dir);
        SchemaHistoryRepository repoPeerCreated = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applier = mock(SchemaFileApplier.class);
        when(repoPeerCreated.tableExists()).thenReturn(false, true);
        doThrow(new DataAccessResourceFailureException("duplicate relation"))
                .when(applier).createHistory();
        when(repoPeerCreated.rows()).thenReturn(List.of());

        SchemaMigrator okMigrator = newMigrator(repoPeerCreated, applier, dir, mock(SqlBuilder.class),
                mockUtf8Encodings());
        assertThat(okMigrator.migrate()).containsExactly(1);

        SchemaHistoryRepository repoMissing = mock(SchemaHistoryRepository.class);
        SchemaFileApplier refusing = mock(SchemaFileApplier.class);
        when(repoMissing.tableExists()).thenReturn(false, false);
        doThrow(new DataAccessResourceFailureException("cannot create table"))
                .when(refusing).createHistory();

        SchemaMigrator failingMigrator = newMigrator(repoMissing, refusing, dir, mock(SqlBuilder.class),
                mockUtf8Encodings());
        assertThatThrownBy(failingMigrator::migrate)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_HISTORY_NOT_CREATED);
                    assertThat(e.getCause()).isInstanceOf(DataAccessResourceFailureException.class);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6535")
    @Test
    @DisplayName("refuses latest failed verdict when a later attempt failed after an earlier success")
    void refusesLatestFailedVerdict(@TempDir Path dir) throws IOException {
        writeV1(dir);
        Sha256 digest = Sha256.ofText(V1_SQL);
        SchemaHistoryRepository repo = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applier = mock(SchemaFileApplier.class);
        when(repo.tableExists()).thenReturn(true);
        when(repo.rows()).thenReturn(List.of(
                new Row(1, 1, "V1__unit.sql", digest, T0, Outcome.SUCCEEDED),
                new Row(1, 2, "V1__unit.sql", digest, T0.plusSeconds(5), Outcome.FAILED)));

        SchemaMigrator migrator = newMigrator(repo, applier, dir, mock(SqlBuilder.class), mockUtf8Encodings());
        assertThatThrownBy(migrator::migrate)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_RECORDED_FAILED);
                    assertThat(e.args()).containsExactly("1", "V1__unit.sql");
                });
        verify(applier, never()).apply(any(), anyInt(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6536")
    @Test
    @DisplayName("handles duplicate key without peer success, existing claim row, and transaction exception")
    void handlesDuplicateKeyWithoutPeerSuccessExistingClaimAndTransactionFailure(@TempDir Path dir) throws IOException {
        writeV1(dir);
        Sha256 digest = Sha256.ofText(V1_SQL);

        // Case 1: DuplicateKeyException where peer left a FAILED attempt row for the same attempt -> skips append
        SchemaHistoryRepository repoExistingClaim = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applierDup = mock(SchemaFileApplier.class);
        when(repoExistingClaim.tableExists()).thenReturn(true);
        when(repoExistingClaim.rows()).thenReturn(List.of())
                .thenReturn(List.of(new Row(1, 1, "V1__unit.sql", digest, T0, Outcome.FAILED)));
        doThrow(new DuplicateKeyException("pk_schema_history"))
                .when(applierDup).apply(any(MigrationFile.class), eq(1), eq(T0));

        SchemaMigrator dupMigrator = newMigrator(repoExistingClaim, applierDup, dir, mock(SqlBuilder.class),
                mockUtf8Encodings());
        assertThatThrownBy(dupMigrator::migrate)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_MIGRATION_FAILED);
                    assertThat(e.args()).containsExactly("1", "V1__unit.sql");
                });
        verify(applierDup, never()).recordFailure(any(), anyInt(), any());

        // Case 2: TransactionException during apply records a FAILED row and throws SCHEMA_MIGRATION_FAILED
        SchemaHistoryRepository repoTxFail = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applierTxFail = mock(SchemaFileApplier.class);
        when(repoTxFail.tableExists()).thenReturn(true);
        when(repoTxFail.rows()).thenReturn(List.of()).thenReturn(List.of());
        doThrow(new CannotCreateTransactionException("tx unavailable"))
                .when(applierTxFail).apply(any(MigrationFile.class), eq(1), eq(T0));

        SchemaMigrator txMigrator = newMigrator(repoTxFail, applierTxFail, dir, mock(SqlBuilder.class),
                mockUtf8Encodings());
        assertThatThrownBy(txMigrator::migrate)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_MIGRATION_FAILED);
                    assertThat(e.getCause()).isInstanceOf(CannotCreateTransactionException.class);
                });
        verify(applierTxFail).recordFailure(any(MigrationFile.class), eq(1), eq(T0));
    }
}
