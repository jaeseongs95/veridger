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
import org.veridger.cli.CliMessages;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.database.CliActor;
import org.veridger.cli.database.LedgerRefusals;
import org.veridger.cli.driver.PendingDriverAudit;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.database.repository.CriterionVersionLinkRepository.Decision;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaMigrator;

/**
 * The paths of {@link SchemaMigration#migrate(Decision)} around the schema files that a real database does not reach on demand: a
 * database failure of the migrator, a pending driver audit that fails, and a context without the name repair. Each ends as a named
 * failure of the CLI or goes on; the decision reaches the migrator as it was given.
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
        return new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)), provider(pending), provider(repair),
                mock(CliActor.class), new LedgerRefusals(), output, mock(CliMessages.class));
    }

    @Test
    @DisplayName("I0221-10: a database failure of the migrator ends migrate as DATABASE_FAILED with that failure as its cause and no hint")
    void aDatabaseFailureOfTheMigratorIsDatabaseFailed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("connection lost");
        when(migrator.migrate(Decision.DISCARD)).thenThrow(failure);
        RecordingOutput output = new RecordingOutput();

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, null, null, output).migrate(Decision.DISCARD));

        assertThat(failed.code()).isEqualTo(ErrorCode.DATABASE_FAILED);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("I0221-10: a pending driver audit that fails with a database error ends migrate as DATABASE_FAILED after the schema files")
    void aFailingDriverAuditIsDatabaseFailed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate(Decision.KEEP)).thenReturn(List.of(32, 33));
        PendingDriverAudit pending = mock(PendingDriverAudit.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("audit lost");
        when(pending.recordIfMissing()).thenThrow(failure);

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, pending, null, new RecordingOutput()).migrate(Decision.KEEP));

        assertThat(failed.code()).isEqualTo(ErrorCode.DATABASE_FAILED);
        assertThat(failed.getCause()).isSameAs(failure);
    }

    @Test
    @DisplayName("I0221-10: without a driver audit and without the name repair in the context, migrate hands the decision to the migrator and prints what it applied")
    void withoutTheOptionalStepsMigrateGoesOn() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate(Decision.KEEP)).thenReturn(List.of(32));
        RecordingOutput output = new RecordingOutput();

        migration(migrator, null, null, output).migrate(Decision.KEEP);

        verify(migrator).migrate(Decision.KEEP);
        assertThat(output.info()).isNotBlank();
        assertThat(output.warnings()).isEmpty();
    }
}
