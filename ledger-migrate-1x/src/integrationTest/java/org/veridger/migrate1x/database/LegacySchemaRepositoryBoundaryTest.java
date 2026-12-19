// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.migrate1x.database.LegacyObject.Kind;
import org.veridger.migrate1x.fixture.LegacyFixtures;
import org.veridger.migrate1x.fixture.LegacyLedger;

/**
 * Boundary and branch tests for {@link LegacySchemaRepository} covering procedures, standalone sequences,
 * absent schemas, constructor validation, cluster role skip reasons, session locks/roles, role drops,
 * and blank driver identifier quotes.
 */
class LegacySchemaRepositoryBoundaryTest {

    @Test
    @DisplayName("inventories and drops procedures and standalone sequences, handles absent schema and properties constructor")
    void inventoriesAndDropsProceduresSequencesAbsentSchemaAndPropertiesCtor() {
        try (LegacyLedger legacy = LegacyFixtures.withDatabaseObjects(LegacyFixtures.rich())) {
            JdbcClient jdbc = JdbcClient.create(legacy.admin());
            jdbc.sql("CREATE PROCEDURE " + legacy.schema() + ".p_noop(p_val integer) LANGUAGE SQL AS $$ SELECT p_val $$")
                    .update();
            jdbc.sql("CREATE SEQUENCE " + legacy.schema() + ".seq_standalone START 1").update();

            LegacySourceProperties props = new LegacySourceProperties("jdbc:postgresql://localhost/ledger",
                    "owner", "pw", legacy.schema(), List.of("absent_role_1"));
            LegacySchemaRepository repo = new LegacySchemaRepository(jdbc, legacy.admin(), props);
            assertThat(repo.schema()).isEqualTo(legacy.schema());

            assertThatThrownBy(() -> new LegacySchemaRepository(jdbc, legacy.admin(), "s".repeat(31), List.of()))
                    .isInstanceOf(IllegalArgumentException.class);

            LegacyInventory inventory = repo.inventory(Set.of());
            assertThat(inventory.objects()).extracting(LegacyObject::line)
                    .contains("PROCEDURE p_noop(IN p_val integer)", "SEQUENCE seq_standalone");

            repo.drop(inventory.objects());

            // After drop, schema no longer exists: inventory returns empty objects and empty notOwned
            LegacyInventory afterDrop = repo.inventory(Set.of());
            assertThat(afterDrop.objects()).isEmpty();
            assertThat(afterDrop.notOwned()).isEmpty();
            assertThat(afterDrop.skippedRoles()).isEmpty();
        }
    }

    @Test
    @DisplayName("evaluates all role skip reasons, active role sessions, droppable roles, and blank identifier quotes")
    void evaluatesAllRoleSkipReasonsSessionsAndRoleDropStatements() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.getIdentifierQuoteString()).thenReturn(" ");

        List<String> executedDrops = new ArrayList<>();
        JdbcClient mockJdbc = stubRoleAndDropJdbc(executedDrops, false, true);

        List<String> roles = List.of("r_running", "r_protected", "r_members", "r_owner_elsewhere", "r_droppable");
        LegacySchemaRepository repo = new LegacySchemaRepository(mockJdbc, dataSource, "legacy_s", roles);

        LegacyInventory inv = repo.inventory(Set.of("r_protected"));
        assertThat(inv.skippedRoles()).containsExactlyInAnyOrder(
                new LegacyRoleSkip("r_running", LegacyRoleSkip.Reason.RUNNING_ACCOUNT),
                new LegacyRoleSkip("r_protected", LegacyRoleSkip.Reason.LEDGER_2_ACCOUNT),
                new LegacyRoleSkip("r_members", LegacyRoleSkip.Reason.OTHER_MEMBERS),
                new LegacyRoleSkip("r_owner_elsewhere", LegacyRoleSkip.Reason.OWNS_OTHER_OBJECTS));
        assertThat(inv.objects()).containsExactly(new LegacyObject.Named(Kind.ROLE, "r_droppable"));
        assertThat(inv.sessions()).containsExactly("pid 42 as r_droppable");

        // Drop the droppable role with blank identifier quote string (unquoted path)
        repo.drop(inv.objects());
        assertThat(executedDrops).containsExactly(
                "REVOKE ALL ON DATABASE ledger_db FROM r_droppable",
                "DROP ROLE r_droppable");

        // Quoted path with double quote and NO_PRIVILEGE when neither rolsuper nor rolcreaterole
        when(metaData.getIdentifierQuoteString()).thenReturn("\"");
        List<String> quotedDrops = new ArrayList<>();
        JdbcClient noPrivJdbc = stubRoleAndDropJdbc(quotedDrops, false, false);
        LegacySchemaRepository noPrivRepo = new LegacySchemaRepository(noPrivJdbc, dataSource, "legacy_s",
                List.of("r_droppable"));
        LegacyInventory noPrivInv = noPrivRepo.inventory(Set.of());
        assertThat(noPrivInv.skippedRoles()).containsExactly(
                new LegacyRoleSkip("r_droppable", LegacyRoleSkip.Reason.NO_PRIVILEGE));

        noPrivRepo.drop(List.of(new LegacyObject.Named(Kind.ROLE, "r_droppable")));
        assertThat(quotedDrops).containsExactly(
                "REVOKE ALL ON DATABASE \"ledger_db\" FROM \"r_droppable\"",
                "DROP ROLE \"r_droppable\"");

        // rolsuper == true allows dropping role without rolcreaterole
        List<String> superDrops = new ArrayList<>();
        JdbcClient superJdbc = stubRoleAndDropJdbc(superDrops, true, false);
        LegacySchemaRepository superRepo = new LegacySchemaRepository(superJdbc, dataSource, "legacy_s",
                List.of("r_droppable"));
        assertThat(superRepo.inventory(Set.of()).objects())
                .containsExactly(new LegacyObject.Named(Kind.ROLE, "r_droppable"));
    }

    private static JdbcClient stubRoleAndDropJdbc(List<String> executedUpdates, boolean rolSuper,
            boolean rolCreateRole) {
        JdbcClient jdbc = mock(JdbcClient.class);
        when(jdbc.sql(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return mockStatementSpec(sql, executedUpdates, rolSuper, rolCreateRole);
        });
        return jdbc;
    }

    /** The row of pg_roles for the role: whether it is a superuser and whether it may create roles. */
    private static ResultSet roleRow(boolean rolSuper, boolean rolCreateRole) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getBoolean("rolsuper")).thenReturn(rolSuper);
        when(row.getBoolean("rolcreaterole")).thenReturn(rolCreateRole);
        return row;
    }

    /** The row of pg_stat_activity: one session of the droppable role. */
    private static ResultSet sessionRow() throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("pid")).thenReturn(42L);
        when(row.getString("rolname")).thenReturn("r_droppable");
        return row;
    }

    private static JdbcClient.StatementSpec mockStatementSpec(String sql, List<String> executedUpdates,
            boolean rolSuper, boolean rolCreateRole) {
        JdbcClient.StatementSpec stmt = mock(JdbcClient.StatementSpec.class);
        AtomicReference<@Nullable String> roleParam = new AtomicReference<>();
        AtomicReference<List<String>> rolesParam = new AtomicReference<>(List.of());

        when(stmt.param(anyString(), any())).thenAnswer(inv -> {
            String name = inv.getArgument(0);
            Object val = inv.getArgument(1);
            if ("role".equals(name) && val instanceof String text) {
                roleParam.set(text);
            } else if ("roles".equals(name) && val instanceof Collection<?> collection) {
                List<String> copy = new ArrayList<>();
                for (Object item : collection) {
                    copy.add(String.valueOf(item));
                }
                rolesParam.set(copy);
            }
            return stmt;
        });
        when(stmt.params(anyMap())).thenAnswer(inv -> {
            Map<?, ?> map = inv.getArgument(0);
            Object role = map.get("role");
            if (role instanceof String text) {
                roleParam.set(text);
            }
            return stmt;
        });
        when(stmt.update()).thenAnswer(_ -> {
            executedUpdates.add(sql);
            return 1;
        });
        when(stmt.query(Long.class)).thenAnswer(_ -> {
            long value = computeCount(sql, roleParam.get());
            JdbcClient.MappedQuerySpec<Long> query = mock();
            when(query.single()).thenReturn(value);
            return query;
        });
        when(stmt.query(String.class)).thenAnswer(_ -> {
            JdbcClient.MappedQuerySpec<String> query = mock();
            if ("SELECT CURRENT_USER".equals(sql)) {
                when(query.single()).thenReturn("r_running");
            } else if (sql.contains("current_database()")) {
                when(query.single()).thenReturn("ledger_db");
            } else if (sql.contains("pg_catalog.pg_roles WHERE rolname IN")) {
                List<String> matchedRoles = List.copyOf(rolesParam.get());
                when(query.list()).thenReturn(matchedRoles);
            } else {
                when(query.list()).thenReturn(List.of());
            }
            return query;
        });
        when(stmt.query(org.mockito.ArgumentMatchers.<RowMapper<Object>>any())).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(0);
            JdbcClient.MappedQuerySpec<Object> query = mock();
            if (sql.contains("rolsuper, rolcreaterole")) {
                try (ResultSet row = roleRow(rolSuper, rolCreateRole)) {
                    Object mapped = mapper.mapRow(row, 0);
                    when(query.single()).thenReturn(mapped);
                }
            } else if (sql.contains("pg_stat_activity")) {
                try (ResultSet row = sessionRow()) {
                    List<Object> mapped = List.of(mapper.mapRow(row, 0));
                    when(query.list()).thenReturn(mapped);
                }
            } else {
                when(query.list()).thenReturn(List.of());
            }
            return query;
        });
        return stmt;
    }

    private static long computeCount(String sql, @Nullable String roleParam) {
        if (sql.contains("information_schema.schemata")) {
            return 0L;
        }
        if (sql.contains("pg_auth_members") && "r_members".equals(roleParam)) {
            return 1L;
        }
        if (sql.contains("pg_namespace n ON n.oid = c.relnamespace") && "r_owner_elsewhere".equals(roleParam)) {
            return 1L;
        }
        return 0L;
    }
}
