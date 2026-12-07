// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.MigrationDataCheckRepository.Conflict;
import org.veridger.database.repository.CriterionVersionLinkRepository;
import org.veridger.database.repository.CriterionVersionLinkRepository.Decision;
import org.veridger.database.repository.ProjectVersionIdRepair;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * MCR-02: the order inside one attempt of {@link SchemaFileApplier}. The claim comes first and the data checks of the file come
 * right after it, before any statement of the file; a check that refuses the file stops the attempt there.
 */
class SchemaFileApplierTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final String FILE = "V7__moves_rows.sql";
    private static final String SQL = "CREATE TABLE t_moved (id INTEGER NOT NULL);\n";

    private static MigrationFile file(Path dir) throws IOException {
        Files.writeString(dir.resolve(FILE), SQL, StandardCharsets.UTF_8);
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), dir.toUri().toString()).getFirst();
    }

    @Test
    @DisplayName("MCR-02 / I0223-02: the data checks run after the claim of the attempt, the lock of the tables they read, the settlement of the operator's decision on criterion version links and the repair of the version ids; a refusing check throws SCHEMA_DATA_CONFLICT with the version, the file, the checks and the row count before any statement of the file runs")
    void theDataChecksRunAfterTheClaimAndARefusalStopsBeforeTheFile(@TempDir Path dir) throws IOException {
        MigrationFile file = file(dir);
        DataSource dataSource = mock(DataSource.class);
        SchemaHistoryRepository history = mock(SchemaHistoryRepository.class);
        MigrationDataCheckRepository checks = mock(MigrationDataCheckRepository.class);
        ProjectVersionIdRepair repair = mock(ProjectVersionIdRepair.class);
        CriterionVersionLinkRepository legacy = mock(CriterionVersionLinkRepository.class);
        when(checks.conflictsBefore(FILE)).thenReturn(List.of(new Conflict("a.check", 2), new Conflict("b.check", 3)));

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> new SchemaFileApplier(dataSource, history, checks, repair, legacy).apply(file, 1, T0, "TEXT",
                        Decision.DISCARD));

        assertThat(refused).as("the attempt is refused").isNotNull();
        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        assertThat(refused.args()).containsExactly("7", FILE, "a.check=2, b.check=3", "5");
        InOrder order = inOrder(history, checks, repair, legacy);
        order.verify(history).append(new Row(7, 1, FILE, file.digest(), T0, Outcome.FAILED));
        order.verify(checks).lockTablesOf(FILE);
        order.verify(legacy).settleBefore(FILE, Decision.DISCARD, T0);
        order.verify(repair).repairBefore(FILE);
        order.verify(checks).conflictsBefore(FILE);
        verifyNoInteractions(dataSource);
        verify(history, never()).succeed(anyInt(), anyInt());
    }

    @Test
    @DisplayName("MCR-02: a data check that fails with a database error stops the attempt after the claim and before any statement of the file")
    void aDataCheckThatFailsStopsTheAttemptBeforeTheFile(@TempDir Path dir) throws IOException {
        MigrationFile file = file(dir);
        DataSource dataSource = mock(DataSource.class);
        SchemaHistoryRepository history = mock(SchemaHistoryRepository.class);
        MigrationDataCheckRepository checks = mock(MigrationDataCheckRepository.class);
        ProjectVersionIdRepair repair = mock(ProjectVersionIdRepair.class);
        CriterionVersionLinkRepository legacy = mock(CriterionVersionLinkRepository.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("check failed");
        when(checks.conflictsBefore(FILE)).thenThrow(failure);

        Throwable thrown = catchThrowableOfType(DataAccessResourceFailureException.class,
                () -> new SchemaFileApplier(dataSource, history, checks, repair, legacy).apply(file, 1, T0, "TEXT",
                        Decision.DISCARD));

        assertThat(thrown).isSameAs(failure);
        InOrder order = inOrder(history, checks, repair, legacy);
        order.verify(history).append(new Row(7, 1, FILE, file.digest(), T0, Outcome.FAILED));
        order.verify(checks).lockTablesOf(FILE);
        order.verify(legacy).settleBefore(FILE, Decision.DISCARD, T0);
        order.verify(repair).repairBefore(FILE);
        order.verify(checks).conflictsBefore(FILE);
        verifyNoInteractions(dataSource);
        verify(history, never()).succeed(anyInt(), anyInt());
    }

    private static MigrationFile fileOf(Path dir, int version) throws IOException {
        String name = "V" + version + "__step.sql";
        Files.writeString(dir.resolve(name), "CREATE TABLE t" + version + " (id INTEGER NOT NULL);\n", StandardCharsets.UTF_8);
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), dir.toUri().toString()).stream()
                .filter(f -> f.version() == version).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("RLM-07: the mark is added after the attempts of the last version, with its digest, only when the files end at that version, every file is intact and the history has no mark; a history where a file is not intact is not marked")
    void theReleaseLineIsMarkedOnlyOnACompleteUnmarkedHistory(@TempDir Path dir) throws IOException {
        MigrationFile last = fileOf(dir, ReleaseLine.VERSION);
        Row applied = new Row(ReleaseLine.VERSION, 1, last.fileName(), last.digest(), T0, Outcome.SUCCEEDED);
        SchemaHistoryRepository history = mock(SchemaHistoryRepository.class);
        SchemaFileApplier applier = new SchemaFileApplier(mock(DataSource.class), history,
                mock(MigrationDataCheckRepository.class), mock(ProjectVersionIdRepair.class),
                mock(CriterionVersionLinkRepository.class));

        assertThat(applier.markReleaseLine(List.of(fileOf(dir, 34)), T0)).as("files that end before the release").isFalse();
        verifyNoInteractions(history);

        when(history.rows()).thenReturn(List.of(applied));
        assertThat(applier.markReleaseLine(List.of(last), T0)).isTrue();
        verify(history).append(new Row(ReleaseLine.VERSION, 2, ReleaseLine.SCRIPT, last.digest(), T0, Outcome.SUCCEEDED));

        Row mark = new Row(ReleaseLine.VERSION, 2, ReleaseLine.SCRIPT, last.digest(), T0, Outcome.SUCCEEDED);
        when(history.rows()).thenReturn(List.of(applied, mark));
        assertThat(applier.markReleaseLine(List.of(last), T0)).as("marked already").isFalse();

        when(history.rows()).thenReturn(List.of());
        assertThat(catchThrowableOfType(IllegalStateException.class, () -> applier.markReleaseLine(List.of(last), T0)))
                .hasMessageContaining("V35");
        verify(history, times(1)).append(any());
    }
}
