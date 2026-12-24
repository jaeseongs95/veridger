// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/** Which tables {@link MigrationDataCheckRepository#lockTablesOf} locks and in which order, and the checks of each file. */
@VeridgerKind("UNIT")
class MigrationDataCheckRepositoryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6525")
    @Test
    @DisplayName("before V59 the two tables its checks read are locked in one fixed order")
    void theTablesOfAFileAreLockedInOrder() {
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V59__test_case_alias_project_keys.sql");

        InOrder order = inOrder(sqlBuilder);
        for (SqlBuilder.LockTable table : new SqlBuilder.LockTable[] {SqlBuilder.LockTable.TEST_CASE,
                SqlBuilder.LockTable.TEST_CASE_ALIAS}) {
            order.verify(sqlBuilder).lockTable(eq(jdbc), eq(table));
        }
        order.verifyNoMoreInteractions();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7574")
    @Test
    @DisplayName("before V61 the selectors and the members it converts are locked, although it has no data check")
    void theTablesThatV61ConvertsAreLocked() {
        JdbcClient jdbc = mock(JdbcClient.class);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V61__test_case_numbers.sql");

        InOrder order = inOrder(sqlBuilder);
        order.verify(sqlBuilder).lockTable(jdbc, SqlBuilder.LockTable.TEST_SELECTOR);
        order.verify(sqlBuilder).lockTable(jdbc, SqlBuilder.LockTable.TEST_SCOPE_MEMBER);
        order.verifyNoMoreInteractions();
        assertThat(repository.conflictsBefore("V61__test_case_numbers.sql")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7575")
    @Test
    @DisplayName("before V62 the links of the milestones are locked and the history last, although it has no data check")
    void theTablesThatV62ReadsAreLocked() {
        JdbcClient jdbc = mock(JdbcClient.class);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V62__history_milestones.sql");

        InOrder order = inOrder(sqlBuilder);
        for (SqlBuilder.LockTable table : new SqlBuilder.LockTable[] {SqlBuilder.LockTable.MILESTONE,
                SqlBuilder.LockTable.MILESTONE_CRITERION, SqlBuilder.LockTable.MILESTONE_ITEM,
                SqlBuilder.LockTable.TEST_CASE_MILESTONE, SqlBuilder.LockTable.HISTORY}) {
            order.verify(sqlBuilder).lockTable(jdbc, table);
        }
        order.verifyNoMoreInteractions();
        assertThat(repository.conflictsBefore("V62__history_milestones.sql")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7576")
    @Test
    @DisplayName("a file without data checks locks nothing")
    void nothingIsLockedWithoutChecks() {
        JdbcClient jdbc = mock(JdbcClient.class);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V7__other.sql");

        verifyNoInteractions(sqlBuilder);
        verifyNoInteractions(jdbc);
    }

    /** The tables a query reads: the names after {@code FROM} and {@code JOIN}. */
    private static final Pattern READ_TABLE = Pattern.compile("\\b(?:FROM|JOIN)\\s+([a-z_]+)");

    private static Set<String> statements(JdbcClient jdbc) {
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(0)).sql(sql.capture());
        return new LinkedHashSet<>(sql.getAllValues());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6526")
    @Test
    @DisplayName("for every shipped schema file with data checks, each table that its checks read is locked before them (V59, V64)")
    void everyTableThatTheChecksOfAFileReadIsLocked() {
        Set<String> checked = new LinkedHashSet<>();
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)) {
            JdbcClient checks = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
            when(checks.sql(anyString()).query(Long.class).single()).thenReturn(0L);
            new MigrationDataCheckRepository(checks, mock(SqlBuilder.class)).conflictsBefore(file.fileName());
            Set<String> read = new LinkedHashSet<>();
            for (String sql : statements(checks)) {
                Matcher table = READ_TABLE.matcher(sql);
                while (table.find()) {
                    read.add(table.group(1));
                }
            }
            if (read.isEmpty()) {
                continue;
            }
            checked.add(file.fileName());
            JdbcClient locks = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
            SqlBuilder sqlBuilder = mock(SqlBuilder.class);
            new MigrationDataCheckRepository(locks, sqlBuilder).lockTablesOf(file.fileName());
            ArgumentCaptor<SqlBuilder.LockTable> lockedTables = ArgumentCaptor.forClass(SqlBuilder.LockTable.class);
            verify(sqlBuilder, atLeast(0)).lockTable(eq(locks), lockedTables.capture());
            List<String> locked = lockedTables.getAllValues().stream().map(SqlBuilder.LockTable::tableName).toList();
            assertThat(locked).as(file.fileName()).containsAll(read);
        }
        assertThat(checked).containsExactly("V59__test_case_alias_project_keys.sql", "V64__test_tags.sql");
    }
}
