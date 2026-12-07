// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The start check reads the tables an upgrade made again, so that an account that lost its grants on them is refused at start
 * with the table named, and a connection lost during that read is the unreachable database it is.
 */
class SchemaGrantProbeTest {

    /** A schema of no file whose history is present, the rebuilt table present or not, and its read answered by {@code read}. */
    private static final class History extends SchemaHistoryRepository {

        private final boolean rebuiltTablePresent;
        private final RuntimeException read;
        private final List<String> probed = new ArrayList<>();

        History(boolean rebuiltTablePresent, RuntimeException read) {
            super(null, null);
            this.rebuiltTablePresent = rebuiltTablePresent;
            this.read = read;
        }

        @Override
        public boolean tableExists() {
            return true;
        }

        @Override
        public boolean tableExists(String table) {
            return rebuiltTablePresent;
        }

        @Override
        public List<Row> rows() {
            return List.of();
        }

        @Override
        public void probeRead(String table) {
            probed.add(table);
            if (read != null) {
                throw read;
            }
        }
    }

    private static SchemaVerifier verifier(Path directory, History history) {
        return new SchemaVerifier(history, new PathMatchingResourcePatternResolver(),
                new SchemaProperties(directory.toUri().toString(), true, null));
    }

    @Test
    @DisplayName("MSO-24: a refused read of the rebuilt table is SCHEMA_TABLE_NOT_GRANTED naming it with the refusal as cause; a lost connection is SCHEMA_DATABASE_UNREACHABLE; a readable table passes; a schema without the table reads nothing; a table name that is not a plain lower case name is refused before any statement")
    void theRebuiltTablesAreReadAtStart(@TempDir Path directory) {
        PermissionDeniedDataAccessException denied = new PermissionDeniedDataAccessException("denied",
                new SQLException("permission denied"));
        History refused = new History(true, denied);
        InfrastructureException notGranted = catchThrowableOfType(InfrastructureException.class,
                verifier(directory, refused)::verify);
        assertThat(notGranted.code()).isEqualTo(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED);
        assertThat(notGranted.args()).containsExactly("milestone_criterion");
        assertThat(notGranted.getCause()).isSameAs(denied);

        CannotGetJdbcConnectionException lost = new CannotGetJdbcConnectionException("lost", new SQLException("gone"));
        InfrastructureException unreachable = catchThrowableOfType(InfrastructureException.class,
                verifier(directory, new History(true, lost))::verify);
        assertThat(unreachable.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
        assertThat(unreachable.getCause()).isSameAs(lost);

        History readable = new History(true, null);
        verifier(directory, readable).verify();
        assertThat(readable.probed).containsExactly("milestone_criterion");
        History absent = new History(false, new DataAccessResourceFailureException("not read"));
        verifier(directory, absent).verify();
        assertThat(absent.probed).isEmpty();

        assertThatThrownBy(() -> new SchemaHistoryRepository(null, null).probeRead("Milestone Criterion"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
