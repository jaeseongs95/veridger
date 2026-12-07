// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/**
 * I0223-03: which tables {@link MigrationDataCheckRepository#lockTablesOf} locks, in which order, and that a product without a
 * write lock inside a transaction runs no statement (the lock itself on PostgreSQL is I0223-01).
 */
class MigrationDataCheckRepositoryTest {

    @Test
    @DisplayName("I0223-03: before V32 the five tables its checks read are locked in one fixed order; before V33 its three tables")
    void theTablesOfAFileAreLockedInOrder() {
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        when(sqlBuilder.generateWriteLock(anyString())).thenAnswer(call -> Optional.of("LOCK " + call.getArgument(0)));
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V32__unify_milestones.sql");
        repository.lockTablesOf("V33__milestone_project_keys.sql");

        InOrder order = inOrder(jdbc);
        for (String table : new String[] {"milestone_archive", "milestone_criterion", "project", "project_version",
                "project_version_item", "milestone", "milestone_criterion", "milestone_item"}) {
            order.verify(jdbc).sql("LOCK " + table);
        }
        order.verifyNoMoreInteractions();
    }

    @Test
    @DisplayName("I0223-03: a file without data checks locks nothing, and a product without a write lock runs no statement")
    void nothingIsLockedWithoutChecksOrWithoutALock() {
        JdbcClient jdbc = mock(JdbcClient.class);
        SqlBuilder sqlBuilder = mock(SqlBuilder.class);
        when(sqlBuilder.generateWriteLock(anyString())).thenReturn(Optional.empty());
        MigrationDataCheckRepository repository = new MigrationDataCheckRepository(jdbc, sqlBuilder);

        repository.lockTablesOf("V7__other.sql");
        repository.lockTablesOf("V32__unify_milestones.sql");

        verify(sqlBuilder).generateWriteLock("milestone_archive");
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
    @DisplayName("I0223-04: for every shipped schema file with data checks, each table that its checks read is locked before them (V32, V33 and V36)")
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
            when(sqlBuilder.generateWriteLock(anyString())).thenAnswer(call -> Optional.of("LOCK " + call.getArgument(0)));
            new MigrationDataCheckRepository(locks, sqlBuilder).lockTablesOf(file.fileName());
            List<String> locked = statements(locks).stream().map(lock -> lock.substring("LOCK ".length())).toList();
            assertThat(locked).as(file.fileName()).containsAll(read);
        }
        assertThat(checked).containsExactly("V32__unify_milestones.sql", "V33__milestone_project_keys.sql",
                "V36__milestone_order_and_criterion_keys.sql");
    }
}
