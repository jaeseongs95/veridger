// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The repair of milestone names that {@code migrate} runs after the schema files ends, when it fails, with a named failure of the
 * CLI and never with an exception that reaches the operator as a stack trace: a refusal of the ledger as LEDGER_REFUSED with its
 * code (and, for a validation failure, the field and the reason), a database failure as DATABASE_FAILED.
 */
class SchemaMigrationRepairRefusalTest {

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

    static Stream<Arguments> failures() {
        return Stream.of(
                Arguments.of(ValidationException.invalid("milestone_name", ValidationReason.MUST_NOT_BE_BLANK),
                        ErrorCode.LEDGER_REFUSED, List.of("VALIDATION_FAILED: milestone_name MUST_NOT_BE_BLANK")),
                Arguments.of(new LookupException(LookupCode.NOT_FOUND, List.of("project", "p1")),
                        ErrorCode.LEDGER_REFUSED, List.of("NOT_FOUND")),
                Arguments.of(new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", "p1")),
                        ErrorCode.LEDGER_REFUSED, List.of("CONCURRENT_MODIFICATION")),
                Arguments.of(new DataAccessResourceFailureException("connection lost"), ErrorCode.DATABASE_FAILED,
                        List.of()));
    }

    @ParameterizedTest(name = "{1} for {0}")
    @MethodSource("failures")
    @DisplayName("a failure of the milestone name repair after the schema files ends migrate with a named failure (LEDGER_REFUSED with the code of a refusal of the ledger, DATABASE_FAILED for the database), not an unhandled exception")
    void repairFailureEndsWithANamedFailure(RuntimeException failure, ErrorCode expected,
            List<String> arguments) {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of());
        MilestoneNameRepairService repair = mock(MilestoneNameRepairService.class);
        when(repair.repair(any())).thenThrow(failure);
        MilestoneOrderBackfill backfill = mock(MilestoneOrderBackfill.class);
        TestCaseV17Backfill testCasesV17 = mock(TestCaseV17Backfill.class);
        SchemaMigration migration = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider((PendingDriverAudit) null), provider(repair), provider(backfill), provider(testCasesV17),
                mock(CliActor.class), new LedgerRefusals(), new RecordingOutput(), mock(CliMessages.class));

        FailureException failed = catchThrowableOfType(FailureException.class, migration::migrate);

        assertThat(failed).as("a named failure of the CLI").isNotNull();
        assertThat(failed.code()).isEqualTo(expected);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(failed.arguments()).containsExactlyElementsOf(arguments);
        verifyNoInteractions(backfill, testCasesV17);
    }

    @ParameterizedTest(name = "{1} for {0}")
    @MethodSource("failures")
    @DisplayName("MSO-14: a failure of the numbering of milestones after the name repair ends migrate with a named failure as the repair does (LEDGER_REFUSED with the code, DATABASE_FAILED for the database); without the backfill bean nothing is numbered")
    void backfillFailureEndsWithANamedFailure(RuntimeException failure, ErrorCode expected, List<String> arguments) {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of());
        MilestoneOrderBackfill backfill = mock(MilestoneOrderBackfill.class);
        doThrow(failure).when(backfill).backfill(any());
        TestCaseV17Backfill testCasesV17 = mock(TestCaseV17Backfill.class);
        SchemaMigration migration = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider((PendingDriverAudit) null), provider(mock(MilestoneNameRepairService.class)),
                provider(backfill), provider(testCasesV17), mock(CliActor.class), new LedgerRefusals(),
                new RecordingOutput(), mock(CliMessages.class));

        FailureException failed = catchThrowableOfType(FailureException.class, migration::migrate);

        assertThat(failed.code()).isEqualTo(expected);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(failed.arguments()).containsExactlyElementsOf(arguments);
        verifyNoInteractions(testCasesV17);

        SchemaMigration without = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider((PendingDriverAudit) null), provider((MilestoneNameRepairService) null),
                provider((MilestoneOrderBackfill) null), provider((TestCaseV17Backfill) null),
                mock(CliActor.class), new LedgerRefusals(), new RecordingOutput(), mock(CliMessages.class));
        without.migrate();
    }

    @ParameterizedTest(name = "{1} for {0}")
    @MethodSource("failures")
    @DisplayName("v17 test case backfill failure ends migrate with a named failure (LEDGER_REFUSED or DATABASE_FAILED)")
    void testCaseV17BackfillFailureEndsWithANamedFailure(RuntimeException failure, ErrorCode expected,
            List<String> arguments) {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of());
        TestCaseV17Backfill testCasesV17 = mock(TestCaseV17Backfill.class);
        when(testCasesV17.backfill(org.mockito.ArgumentMatchers.any())).thenThrow(failure);
        SchemaMigration migration = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider((PendingDriverAudit) null), provider(mock(MilestoneNameRepairService.class)),
                provider(mock(MilestoneOrderBackfill.class)), provider(testCasesV17), mock(CliActor.class),
                new LedgerRefusals(), new RecordingOutput(), mock(CliMessages.class));

        FailureException failed = catchThrowableOfType(FailureException.class, migration::migrate);

        assertThat(failed).as("a named failure of the CLI").isNotNull();
        assertThat(failed.code()).isEqualTo(expected);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(failed.arguments()).containsExactlyElementsOf(arguments);
    }
}
