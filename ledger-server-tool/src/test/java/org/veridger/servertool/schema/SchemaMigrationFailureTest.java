// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliActor;
import org.veridger.servertool.database.LedgerRefusals;
import org.veridger.servertool.driver.PendingDriverAudit;

/**
 * The paths of {@link SchemaMigration#migrate()} around the schema files that a real database does not reach on demand: a
 * database failure of the migrator, a pending driver audit that fails, and a context without the name repair and the milestone
 * order. Each ends as a named failure of the CLI or goes on.
 */
@VeridgerKind("UNIT")
@ExtendWith(EnglishMessages.class)
class SchemaMigrationFailureTest {

    /** The containers of this test, open until it ends: the migration asks them for its steps when it runs. */
    private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

    @AfterEach
    void closeTheContexts() {
        contexts.forEach(AnnotationConfigApplicationContext::close);
    }

    /** The migration as a container assembles it over the doubles of a test; a step without a double is not there. */
    private SchemaMigration assembled(@Nullable Object... doubles) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        contexts.add(context);
        for (int index = 0; index < doubles.length; index++) {
            if (doubles[index] != null) {
                context.getBeanFactory().registerSingleton("double" + index, doubles[index]);
            }
        }
        context.register(LedgerRefusals.class, SchemaMigration.class);
        context.refresh();
        return context.getBean(SchemaMigration.class);
    }

    private SchemaMigration migration(SchemaMigrator migrator, @Nullable PendingDriverAudit pending,
            RecordingOutput output) {
        return assembled(migrator, mock(GrantApplier.class), pending, mock(CliActor.class), output, realMessages());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6381")
    @Test
    @DisplayName("a database failure of the migrator ends migrate as DATABASE_FAILED with that failure as its cause and no warning")
    void aDatabaseFailureOfTheMigratorIsDatabaseFailed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("connection lost");
        when(migrator.migrate()).thenThrow(failure);
        RecordingOutput output = new RecordingOutput();

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, null, output).migrate());

        assertThat(failed.code()).isEqualTo(ServerErrorCode.DATABASE_FAILED);
        assertThat(failed.getCause()).isSameAs(failure);
        assertThat(output.warnings()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6382")
    @Test
    @DisplayName("a pending driver audit that fails with a database error ends migrate as DATABASE_FAILED after the schema files")
    void aFailingDriverAuditIsDatabaseFailed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of(32, 33));
        PendingDriverAudit pending = mock(PendingDriverAudit.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("audit lost");
        when(pending.recordIfMissing()).thenThrow(failure);

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, pending, new RecordingOutput()).migrate());

        assertThat(failed.code()).isEqualTo(ServerErrorCode.DATABASE_FAILED);
        assertThat(failed.getCause()).isSameAs(failure);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6383")
    @Test
    @DisplayName("without a driver audit, the name repair and the milestone order in the context, migrate runs the migrator and prints what it applied")
    void withoutTheOptionalStepsMigrateGoesOn() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(List.of(32));
        RecordingOutput output = new RecordingOutput();

        migration(migrator, null, output).migrate();

        verify(migrator).migrate();
        assertThat(output.info()).contains("Applied 1 schema version(s): V32.");
        assertThat(output.warnings()).isEmpty();
    }

    private static CliMessages realMessages() {
        return CliMessages.of(List.of("server-messages"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7532")
    @Test
    @DisplayName("an upgrade to the previous release that stopped part way ends migrate as UPGRADE_UNFINISHED, which names the cases that are left and the release that finishes them")
    void anUnfinishedUpgradeIsNamed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        InfrastructureException refused = new InfrastructureException(InfrastructureCode.SCHEMA_UPGRADE_UNFINISHED,
                List.of("3", "17.0.2"));
        when(migrator.migrate()).thenThrow(refused);

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, null, new RecordingOutput()).migrate());

        assertThat(failed.code()).isEqualTo(ServerErrorCode.UPGRADE_UNFINISHED);
        assertThat(failed.arguments()).containsExactly("3", "17.0.2");
        assertThat(failed.getCause()).isSameAs(refused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8384")
    @Test
    @DisplayName("attribute names that a schema file of this release is to add end migrate as ATTRIBUTE_NAMES_TAKEN, which names them")
    void takenAttributeNamesAreNamed() {
        SchemaMigrator migrator = mock(SchemaMigrator.class);
        InfrastructureException refused = new InfrastructureException(InfrastructureCode.SCHEMA_ATTRIBUTE_NAME_TAKEN,
                List.of("coverage_gate"));
        when(migrator.migrate()).thenThrow(refused);

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> migration(migrator, null, new RecordingOutput()).migrate());

        assertThat(failed.code()).isEqualTo(ServerErrorCode.ATTRIBUTE_NAMES_TAKEN);
        assertThat(failed.arguments()).containsExactly("coverage_gate");
        assertThat(failed.getCause()).isSameAs(refused);
    }
}
