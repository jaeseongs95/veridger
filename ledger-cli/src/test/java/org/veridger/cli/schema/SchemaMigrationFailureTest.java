// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessResourceFailureException;
import org.veridger.application.admin.MilestoneNameRepairService;
import org.veridger.application.admin.MilestoneOrderBackfill;
import org.veridger.application.admin.TestCaseV17Backfill;
import org.veridger.cli.CliMessages;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.database.CliActor;
import org.veridger.cli.database.LedgerRefusals;
import org.veridger.cli.driver.PendingDriverAudit;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaMigrator;

/**
 * The paths of {@link SchemaMigration#migrate()} around the schema files that a real database does not reach on demand: a
 * database failure of the migrator, a pending driver audit that fails, and a context without the name repair and the milestone
 * order. Each ends as a named failure of the CLI or goes on.
 */
class SchemaMigrationFailureTest {

    private static <T> ObjectProvider<T> provider(T bean) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) {
                return bean;
            }

            @Override
            public T getObject() {
                return bean;
            }

            @Override
            public T getIfAvailable() {
                return bean;
            }

            @Override
            public T getIfUnique() {
                return bean;
            }
        };
    }

    private static SchemaMigration migration(SchemaMigrator migrator, PendingDriverAudit pending,
            MilestoneNameRepairService repair, RecordingOutput output) {
        return migration(migrator, pending, repair, null, null, output, mock(CliMessages.class));
    }

    private static SchemaMigration migration(SchemaMigrator migrator, PendingDriverAudit pending,
            MilestoneNameRepairService repair, MilestoneOrderBackfill milestoneOrder,
            TestCaseV17Backfill testCasesV17, RecordingOutput output, CliMessages messages) {
        return new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)), provider(pending),
                provider(repair), provider(milestoneOrder), provider(testCasesV17), mock(CliActor.class),
                new LedgerRefusals(), output, messages);
    }

    @Test
    @DisplayName("a database failure of the migrator ends migrate as DATABASE_FAILED with that failure as its cause and no warning")
    void aDatabaseFailureOfTheMigratorIsDatabaseFailed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("connection lost");
        when(migrator.migrate()).thenThrow(failure);
        RecordingOutput output = new RecordingOutput();

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, null, null, output).migrate());

        assertThat(failed.code()).isEqualTo(ErrorCode.DATABASE_FAILED);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("a pending driver audit that fails with a database error ends migrate as DATABASE_FAILED after the schema files")
    void aFailingDriverAuditIsDatabaseFailed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of(32, 33));
        PendingDriverAudit pending = mock(PendingDriverAudit.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("audit lost");
        when(pending.recordIfMissing()).thenThrow(failure);

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, pending, null, new RecordingOutput()).migrate());

        assertThat(failed.code()).isEqualTo(ErrorCode.DATABASE_FAILED);
        assertThat(failed.getCause()).isSameAs(failure);
    }

    @Test
    @DisplayName("without a driver audit, the name repair and the milestone order in the context, migrate runs the migrator and prints what it applied")
    void withoutTheOptionalStepsMigrateGoesOn() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of(32));
        RecordingOutput output = new RecordingOutput();

        migration(migrator, null, null, output).migrate();

        verify(migrator).migrate();
        assertThat(output.info()).isNotBlank();
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("v17 test case backfill runs after milestone numbering and logs each renumbered project")
    void v17TestCaseBackfillRunsAndLogsEachRenumberedProject() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of(56));
        MilestoneOrderBackfill milestoneOrder = mock(MilestoneOrderBackfill.class);
        when(milestoneOrder.backfill()).thenReturn(List.of());
        TestCaseV17Backfill testCasesV17 = mock(TestCaseV17Backfill.class);
        when(testCasesV17.backfill()).thenReturn(List.of(
                new TestCaseV17Backfill.Renumbered("DEMO", "DEMO", 4)));
        CliMessages messages = mock(CliMessages.class);
        when(messages.get("migrate.applied", "56")).thenReturn("applied 56");
        when(messages.get("migrate.test-cases-backfilled", "DEMO", "DEMO", "4"))
                .thenReturn("Renumbered 4 pre-v17 test case(s) of project DEMO (DEMO)");
        RecordingOutput output = new RecordingOutput();

        migration(migrator, null, null, milestoneOrder, testCasesV17, output, messages).migrate();

        verify(migrator).migrate();
        verify(milestoneOrder).backfill();
        verify(testCasesV17).backfill();
        assertThat(output.info()).contains("Renumbered 4 pre-v17 test case(s) of project DEMO (DEMO)");
        assertThat(output.warnings()).isEmpty();
    }
}
