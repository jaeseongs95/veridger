// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.simple.JdbcClient;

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
}
