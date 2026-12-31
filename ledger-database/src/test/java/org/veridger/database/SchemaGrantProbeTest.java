// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The start check reads every table that the grant template gives the application account. An account that lost its grants on a
 * table an upgrade made again, or never got them on a table an upgrade added, is refused at start with the table named. A
 * connection lost during that read is the unreachable database it is.
 */
@VeridgerKind("UNIT")
class SchemaGrantProbeTest {

    /** A schema of no file whose history is present, the tables of the template present or not, and its reads answered by {@code read}. */
    private static final class History extends SchemaHistoryRepository {

        private final boolean tablesPresent;
        private final @Nullable RuntimeException read;
        private final @Nullable String refusedTable;
        private final List<String> probed = new ArrayList<>();
        private final List<List<String>> together = new ArrayList<>();

        /** Every table of the template is there; {@code read} refuses every read, null none. */
        History(@Nullable RuntimeException read) {
            this(true, read, null);
        }

        /** {@code refusedTable} null refuses every read with {@code read}; otherwise only the read of that table. */
        History(boolean tablesPresent, @Nullable RuntimeException read, @Nullable String refusedTable) {
            super(mock(JdbcClient.class), mock(DataSource.class));
            this.tablesPresent = tablesPresent;
            this.read = read;
            this.refusedTable = refusedTable;
        }

        @Override
        public Session session() {
            return new Session("app", "ledger");
        }

        @Override
        public boolean tableExists() {
            return true;
        }

        @Override
        public Set<String> tableNames() {
            return tablesPresent ? Set.copyOf(GrantTemplate.packaged().tables()) : Set.of("schema_history");
        }

        @Override
        public List<Row> rows() {
            return List.of();
        }

        @Override
        public boolean defaultCollationIsInexact() {
            return false;
        }

        @Override
        public List<String> nondeterministicColumns() {
            return List.of();
        }

        @Override
        public void probeRead(String table) {
            probed.add(table);
            if (read != null && (refusedTable == null || refusedTable.equals(table))) {
                throw read;
            }
        }

        @Override
        public void probeReads(List<String> tables) {
            together.add(tables);
            if (read != null && (refusedTable == null || tables.contains(refusedTable))) {
                throw read;
            }
        }
    }

    private static SchemaVerifier verifier(Path directory, History history) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(SchemaVerifier.class, history, new PathMatchingResourcePatternResolver(),
                    new SchemaProperties(directory.toUri().toString(), true, SchemaProperties.DEFAULT_NAME), GrantTemplate.packaged());
            context.refresh();
            return context.getBean(SchemaVerifier.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6502")
    @Test
    @DisplayName("MSO-24 / FUP-30: every table of the grant template is read at start, the history first and then the others in the order "
            + "of the template; a refused read is SCHEMA_TABLE_NOT_GRANTED naming that table with the refusal as cause, also for the "
            + "history and the tables 15.0.0 added (adr, verification_waiver); a lost connection is SCHEMA_DATABASE_UNREACHABLE; a schema "
            + "without the tables reads nothing; a table without a fixed read statement (a name that is not a table of the template) is "
            + "refused before any statement")
    void everyGrantedTableIsReadAtStart(@TempDir Path directory) {
        List<String> template = GrantTemplate.packaged().tables();
        assertThat(template).contains("milestone_item", "adr", "adr_link", "verification", "verification_target",
                "verification_item", "verification_evidence", "verification_retraction", "verification_waiver",
                "schema_history");

        History readable = new History(null);
        verifier(directory, readable).verify();
        List<String> others = template.stream().filter(table -> !"schema_history".equals(table)).toList();
        assertThat(readable.probed).as("the history alone").containsExactly("schema_history");
        assertThat(readable.together).as("every other table once, in one statement").containsExactly(others);

        PermissionDeniedDataAccessException denied = new PermissionDeniedDataAccessException("denied",
                new SQLException("permission denied"));
        for (String table : List.of("schema_history", "milestone_item", "adr", "verification_waiver")) {
            InfrastructureException notGranted = catchThrowableOfType(InfrastructureException.class,
                    verifier(directory, new History(true, denied, table))::verify);
            assertThat(notGranted.code()).as(table).isEqualTo(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED);
            assertThat(notGranted.args()).containsExactly(table);
            assertThat(notGranted.getCause()).isSameAs(denied);
        }

        CannotGetJdbcConnectionException lost = new CannotGetJdbcConnectionException("lost", new SQLException("gone"));
        InfrastructureException unreachable = catchThrowableOfType(InfrastructureException.class,
                verifier(directory, new History(lost))::verify);
        assertThat(unreachable.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
        assertThat(unreachable.getCause()).isSameAs(lost);

        History absent = new History(false, new DataAccessResourceFailureException("not read"), "milestone_item");
        verifier(directory, absent).verify();
        assertThat(absent.probed).containsExactly("schema_history");
        assertThat(absent.together).as("no statement without a table").isEmpty();

        SchemaHistoryRepository real;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcClient.class, () -> mock(JdbcClient.class));
            context.registerBean(DataSource.class, () -> mock(DataSource.class));
            context.register(SchemaHistoryRepository.class);
            context.refresh();
            real = context.getBean(SchemaHistoryRepository.class);
        }
        for (String unknown : List.of("Milestone Item", "no_such_table")) {
            assertThatThrownBy(() -> real.probeRead(unknown)).as(unknown)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7556")
    @Test
    @DisplayName("when the tables cannot be read together, they are read one by one up to the refused one, which is named; a connection "
            + "lost while they are read together is SCHEMA_DATABASE_UNREACHABLE and no table is read after it")
    void aRefusedReadOfAllTablesIsFollowedByOneReadPerTable(@TempDir Path directory) {
        List<String> others = GrantTemplate.packaged().tables().stream()
                .filter(table -> !"schema_history".equals(table)).toList();
        String last = others.getLast();
        History refused = new History(true,
                new PermissionDeniedDataAccessException("denied", new SQLException("permission denied")), last);
        InfrastructureException notGranted = catchThrowableOfType(InfrastructureException.class,
                verifier(directory, refused)::verify);
        assertThat(notGranted.args()).containsExactly(last);
        List<String> historyFirst = new ArrayList<>(List.of("schema_history"));
        historyFirst.addAll(others);
        assertThat(refused.probed).as("the history, then every other table in the order of the template")
                .containsExactlyElementsOf(historyFirst);

        CannotGetJdbcConnectionException gone = new CannotGetJdbcConnectionException("lost", new SQLException("gone"));
        History lost = new History(true, gone, last);
        InfrastructureException unreachable = catchThrowableOfType(InfrastructureException.class,
                verifier(directory, lost)::verify);
        assertThat(unreachable.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
        assertThat(unreachable.getCause()).isSameAs(gone);
        assertThat(lost.probed).containsExactly("schema_history");
    }
}
