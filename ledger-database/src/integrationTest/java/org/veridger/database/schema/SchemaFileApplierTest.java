// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.HistoryMilestoneFillRepository;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.MigrationDataCheckRepository.Conflict;
import org.veridger.database.repository.MigrationDataCheckRepository.Refusal;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.TestTagFillRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * MCR-02: the order inside one attempt of {@link SchemaFileApplier}. The claim comes first and the data checks of the file come
 * right after it, before any statement of the file; a check that refuses the file stops the attempt there.
 */
@VeridgerKind("INT")
class SchemaFileApplierTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final String FILE = "V7__moves_rows.sql";
    private static final String SQL = "CREATE TABLE t_moved (id INTEGER NOT NULL);\n";

    private static MigrationFile file(Path dir) throws IOException {
        Files.writeString(dir.resolve(FILE), SQL, StandardCharsets.UTF_8);
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), dir.toUri().toString()).getFirst();
    }

    /** The attempt claimed its row, locked the tables of the file and asked the checks, in that order, and went no further. */
    private static void assertStoppedAtTheChecks(MigrationFile file, DataSource dataSource, SchemaHistoryRepository history,
            MigrationDataCheckRepository checks) {
        InOrder order = inOrder(history, checks);
        order.verify(history).append(new Row(7, 1, FILE, file.digest(), T0, Outcome.FAILED));
        order.verify(checks).lockTablesOf(FILE);
        order.verify(checks).conflictsBefore(FILE);
        verifyNoInteractions(dataSource);
        verify(history, never()).succeed(anyInt(), anyInt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0211")
    @Test
    @DisplayName("MCR-02 / the data checks run after the claim of the attempt and the lock of the tables they read; a refusing check throws SCHEMA_DATA_CONFLICT with the version, the file, the checks and the row count before any statement of the file runs")
    void theDataChecksRunAfterTheClaimAndARefusalStopsBeforeTheFile(@TempDir Path dir) throws IOException {
        MigrationFile file = file(dir);
        DataSource dataSource = mock(DataSource.class);
        SchemaHistoryRepository history = mock(SchemaHistoryRepository.class);
        MigrationDataCheckRepository checks = mock(MigrationDataCheckRepository.class);
        when(checks.conflictsBefore(FILE)).thenReturn(List.of(new Conflict("a.check", 2, Refusal.ROWS_LOST),
                new Conflict("b.check", 3, Refusal.ROWS_LOST)));
        HistoryMilestoneFillRepository after = mock(HistoryMilestoneFillRepository.class);
        TestTagFillRepository tags = mock(TestTagFillRepository.class);

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> new SchemaFileApplier(dataSource, history, checks, after, tags).apply(file, 1, T0));

        assertThat(refused).as("the attempt is refused").isNotNull();
        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        assertThat(refused.args()).containsExactly("7", FILE, "a.check=2, b.check=3", "5");
        assertStoppedAtTheChecks(file, dataSource, history, checks);
        verifyNoInteractions(after, tags);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0212")
    @Test
    @DisplayName("MCR-02: a data check that fails with a database error stops the attempt after the claim and before any statement of the file")
    void aDataCheckThatFailsStopsTheAttemptBeforeTheFile(@TempDir Path dir) throws IOException {
        MigrationFile file = file(dir);
        DataSource dataSource = mock(DataSource.class);
        SchemaHistoryRepository history = mock(SchemaHistoryRepository.class);
        MigrationDataCheckRepository checks = mock(MigrationDataCheckRepository.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("check failed");
        when(checks.conflictsBefore(FILE)).thenThrow(failure);
        HistoryMilestoneFillRepository after = mock(HistoryMilestoneFillRepository.class);
        TestTagFillRepository tags = mock(TestTagFillRepository.class);

        Throwable thrown = catchThrowableOfType(DataAccessResourceFailureException.class,
                () -> new SchemaFileApplier(dataSource, history, checks, after, tags).apply(file, 1, T0));

        assertThat(thrown).isSameAs(failure);
        assertStoppedAtTheChecks(file, dataSource, history, checks);
        verifyNoInteractions(after, tags);
    }
}
