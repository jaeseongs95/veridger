// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessResourceFailureException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneNameRepairService;
import org.veridger.application.admin.MilestoneOrderBackfill;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliActor;
import org.veridger.servertool.database.LedgerRefusals;

/**
 * The repair of milestone names that {@code migrate} runs after the schema files ends, when it fails, with a named failure of the
 * CLI and never with an exception that reaches the operator as a stack trace: a refusal of the ledger as LEDGER_REFUSED with its
 * code (and, for a validation failure, the field and the reason), a database failure as DATABASE_FAILED.
 */
@VeridgerKind("UNIT")
class SchemaMigrationRepairRefusalTest {

    private static <T> ObjectProvider<T> provider(@Nullable T bean) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(@Nullable Object... args) {
                return Objects.requireNonNull(bean);
            }

            @Override
            public T getObject() {
                return Objects.requireNonNull(bean);
            }

            @Override
            public @Nullable T getIfAvailable() {
                return bean;
            }

            @Override
            public @Nullable T getIfUnique() {
                return bean;
            }
        };
    }

    static Stream<Arguments> failures() {
        return Stream.of(
                Arguments.of(ValidationException.invalid("milestone_name", ValidationReason.MUST_NOT_BE_BLANK),
                        ServerErrorCode.LEDGER_REFUSED, List.of("VALIDATION_FAILED: milestone_name MUST_NOT_BE_BLANK")),
                Arguments.of(new LookupException(LookupCode.NOT_FOUND, List.of("project", "p1")),
                        ServerErrorCode.LEDGER_REFUSED, List.of("NOT_FOUND")),
                Arguments.of(new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("project", "p1")),
                        ServerErrorCode.LEDGER_REFUSED, List.of("CONCURRENT_MODIFICATION")),
                Arguments.of(new DataAccessResourceFailureException("connection lost"), ServerErrorCode.DATABASE_FAILED,
                        List.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6384")
    @ParameterizedTest(name = "{1} for {0}")
    @MethodSource("failures")
    @DisplayName("a failure of the milestone name repair after the schema files ends migrate with a named failure (LEDGER_REFUSED with the code of a refusal of the ledger, DATABASE_FAILED for the database), not an unhandled exception")
    void repairFailureEndsWithANamedFailure(RuntimeException failure, ErrorKey expected,
            List<String> arguments) {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of());
        MilestoneNameRepairService repair = mock(MilestoneNameRepairService.class);
        when(repair.repair(any())).thenThrow(failure);
        MilestoneOrderBackfill backfill = mock(MilestoneOrderBackfill.class);
        SchemaMigration migration = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider(null), provider(repair), provider(backfill),
                mock(CliActor.class), new LedgerRefusals(), new RecordingOutput(), mock(CliMessages.class));

        FailureException failed = catchThrowableOfType(FailureException.class, migration::migrate);

        assertThat(failed).as("a named failure of the CLI").isNotNull();
        assertThat(failed.code()).isEqualTo(expected);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(failed.arguments()).containsExactlyElementsOf(arguments);
        verifyNoInteractions(backfill);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6385")
    @ParameterizedTest(name = "{1} for {0}")
    @MethodSource("failures")
    @DisplayName("MSO-14: a failure of the numbering of milestones after the name repair ends migrate with a named failure as the repair does (LEDGER_REFUSED with the code, DATABASE_FAILED for the database); without the backfill bean nothing is numbered")
    void backfillFailureEndsWithANamedFailure(RuntimeException failure, ErrorKey expected, List<String> arguments) {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of());
        MilestoneOrderBackfill backfill = mock(MilestoneOrderBackfill.class);
        doThrow(failure).when(backfill).backfill(any());
        SchemaMigration migration = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider(null), provider(mock(MilestoneNameRepairService.class)),
                provider(backfill), mock(CliActor.class), new LedgerRefusals(),
                new RecordingOutput(), mock(CliMessages.class));

        FailureException failed = catchThrowableOfType(FailureException.class, migration::migrate);

        assertThat(failed.code()).isEqualTo(expected);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(failed.arguments()).containsExactlyElementsOf(arguments);

        SchemaMigration without = new SchemaMigration(provider(migrator), provider(mock(GrantApplier.class)),
                provider(null), provider(null),
                provider(null),
                mock(CliActor.class), new LedgerRefusals(), new RecordingOutput(), mock(CliMessages.class));
        without.migrate();
    }
}
