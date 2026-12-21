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
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/** Which tables {@link MigrationDataCheckRepository#lockTablesOf} locks and in which order, and the checks of each file. */
@ExtendWith(OutputCaptureExtension.class)
@Isolated("captures System.out and System.err of the JVM")
class MigrationDataCheckRepositoryTest {

    @Test
    @DisplayName("before V32 the five tables its checks read are locked in one fixed order; before V33 its three tables")
    void theTablesOfAFileAreLockedInOrder() {
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V32__unify_milestones.sql");
        repository.lockTablesOf("V33__milestone_project_keys.sql");

        InOrder order = inOrder(sqlBuilder);
        for (SqlBuilder.LockTable table : new SqlBuilder.LockTable[] {SqlBuilder.LockTable.MILESTONE_ARCHIVE,
                SqlBuilder.LockTable.MILESTONE_CRITERION, SqlBuilder.LockTable.PROJECT,
                SqlBuilder.LockTable.PROJECT_VERSION, SqlBuilder.LockTable.PROJECT_VERSION_ITEM,
                SqlBuilder.LockTable.MILESTONE, SqlBuilder.LockTable.MILESTONE_CRITERION,
                SqlBuilder.LockTable.MILESTONE_ITEM}) {
            order.verify(sqlBuilder).lockTable(eq(jdbc), eq(table));
        }
        order.verifyNoMoreInteractions();
    }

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

    @Test
    @DisplayName("for every shipped schema file with data checks, each table that its checks read is locked before them (V32, V33, V36 and V56)")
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
        assertThat(checked).containsExactly("V32__unify_milestones.sql", "V33__milestone_project_keys.sql",
                "V36__milestone_order_and_criterion_keys.sql", "V56__test_case_catalog_v17.sql",
                "V59__test_case_alias_project_keys.sql");
    }

    @Test
    @DisplayName("before V56 every unpublished plan revision (HELD or STAGING, the two states that are no decision) is counted "
            + "and named in a warning, and none is when there is none")
    void theUnpublishedRevisionsThatV56DropsAreCountedAndSaid(CapturedOutput output) {
        String unpublished = "SELECT COUNT(*) FROM test_plan_rev WHERE state IN ('HELD', 'STAGING')";
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec counted = mock(JdbcClient.StatementSpec.class, RETURNS_DEEP_STUBS);
        JdbcClient.StatementSpec other = mock(JdbcClient.StatementSpec.class, RETURNS_DEEP_STUBS);
        when(counted.query(Long.class).single()).thenReturn(3L);
        when(other.query(Long.class).single()).thenReturn(0L);
        when(jdbc.sql(anyString())).thenAnswer(call -> unpublished.equals(call.getArgument(0)) ? counted : other);
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, mock(SqlBuilder.class));

        assertThat(repository.conflictsBefore("V56__test_case_catalog_v17.sql")).isEmpty();
        assertThat(output.getAll()).contains("3 unpublished (HELD or STAGING) pre-v17 test_plan_rev row(s)");
        verify(jdbc).sql(unpublished);

        JdbcClient none = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        when(none.sql(anyString()).query(Long.class).single()).thenReturn(0L);
        int before = output.getAll().length();
        new MigrationDataCheckRepository(none, mock(SqlBuilder.class)).conflictsBefore("V56__test_case_catalog_v17.sql");
        assertThat(output.getAll().substring(before)).doesNotContain("unpublished");
    }
}
