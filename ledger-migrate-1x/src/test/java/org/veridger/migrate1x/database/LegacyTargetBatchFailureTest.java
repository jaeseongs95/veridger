// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SqlBuilder;

/**
 * How a failed batch of the copy is named ({@link LegacyTargetRepository#insertAll}): the table and the first and last row of the
 * batch always, the refused row when the update counts of the driver tell it (JDBC, {@code Statement.executeBatch}).
 */
class LegacyTargetBatchFailureTest {

    private static final int OK = 1;
    private static final int FAILED = Statement.EXECUTE_FAILED;

    private static DataIntegrityViolationException failure(int[] counts) {
        BatchUpdateException batch = new BatchUpdateException("refused", "23514", 0, counts,
                new SQLException("the row is refused", "23514"));
        return new DataIntegrityViolationException("PreparedStatementCallback", batch);
    }

    private static List<LegacyRow> history(int rows) {
        List<LegacyRow> list = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            Map<String, @Nullable Object> values = new LinkedHashMap<>();
            for (LegacyColumn column : LegacyTable.HISTORY.targetColumns()) {
                values.put(column.name(), null);
            }
            values.put("id", 100L + i);
            list.add(new LegacyRow(values));
        }
        return list;
    }

    private static LegacyRowWriteException insertFailing(int[] counts, int rows) {
        JdbcTemplate template = mock(JdbcTemplate.class);
        when(template.batchUpdate(eq(LegacyTable.HISTORY.targetInsert()), anyCollection(), anyInt(),
                ArgumentMatchers.<ParameterizedPreparedStatementSetter<Object>>any())).thenThrow(failure(counts));
        LegacyTargetRepository target = new LegacyTargetRepository(mock(JdbcClient.class), template, mock(DataSource.class),
                mock(SqlBuilder.class));
        List<LegacyRow> batch = history(rows);
        Throwable thrown = catchThrowable(() -> target.insertAll(LegacyTable.HISTORY, batch));
        assertThat(thrown).isInstanceOf(LegacyRowWriteException.class);
        return (LegacyRowWriteException) thrown;
    }

    @Test
    @DisplayName("the counts name the row: fewer counts than rows (the driver stopped at the failed row) and exactly one "
            + "EXECUTE_FAILED (it went on); the table and the first and last row of the batch are named as well")
    void theCountsNameTheRow() {
        LegacyRowWriteException stopped = insertFailing(new int[] {OK, OK}, 5);
        assertThat(stopped.table()).isEqualTo(LegacyTable.HISTORY);
        assertThat(stopped.key()).containsExactly("id=102");
        assertThat(stopped.first()).containsExactly("id=100");
        assertThat(stopped.last()).containsExactly("id=104");
        assertThat(stopped).hasMessage("the row id=102 of the batch of history from id=100 to id=104 could not be written")
                .hasCauseInstanceOf(DataIntegrityViolationException.class);

        assertThat(insertFailing(new int[] {OK, OK, OK, FAILED, OK}, 5).key()).containsExactly("id=103");
    }

    @Test
    @DisplayName("the counts do not name the row when every row is marked failed (PostgreSQL in a transaction) or more than one "
            + "is: only the batch is named, and the cause keeps the database error")
    void theCountsDoNotNameTheRow() {
        LegacyRowWriteException aborted = insertFailing(new int[] {FAILED, FAILED, FAILED}, 3);
        assertThat(aborted.key()).isEmpty();
        assertThat(aborted).hasMessage("a row of the batch of history from id=100 to id=102 could not be written "
                + "(the database error names it)").hasRootCauseMessage("the row is refused");

        assertThat(insertFailing(new int[] {OK, FAILED, FAILED}, 3).key()).isEmpty();
    }

    @Test
    @DisplayName("a failure without a BatchUpdateException in its causes names the batch only; no count at all names the first row")
    void noBatchException() {
        assertThat(LegacyTargetRepository.failedIndex(new DataIntegrityViolationException("refused"), 3)).isEqualTo(-1);
        assertThat(LegacyTargetRepository.failedIndex(failure(new int[] {OK}), 3)).isEqualTo(1);
        assertThat(insertFailing(new int[] {}, 2).key()).as("the first row failed").containsExactly("id=100");
    }
}
