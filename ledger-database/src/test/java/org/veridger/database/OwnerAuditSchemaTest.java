// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;

/**
 * SCH-039: the schema made from the V files, read as one: the table {@code owner_audit} with its six columns, its set of
 * operations (a value outside it is refused with SQLState class 23), its UTC {@code TIMESTAMP} column, the counter row, and the
 * grant of the application account (SELECT and INSERT, no UPDATE, no DELETE). The parts are asserted in more depth in
 * {@code SchemaCatalogTest} (the checks), {@code DmlAccountTest} (what the account can do) and {@code TimeZoneTest} (UTC).
 */
@DatabaseTest
class OwnerAuditSchemaTest {

    private static final Pattern STATEMENT = Pattern.compile(
            "GRANT ((?:SELECT|INSERT|UPDATE|DELETE)(?:, (?:SELECT|INSERT|UPDATE|DELETE))*) ON ([a-z_]+) TO \\$\\{dml_account\\}");

    private LedgerTestContext ctx;
    private JdbcClient jdbc;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        jdbc = JdbcClient.create(ctx.pool());
    }

    private record ColumnInfo(String name, int type) {
    }

    private List<ColumnInfo> ownerAuditColumns() {
        return new JdbcTemplate(ctx.pool()).execute((ConnectionCallback<List<ColumnInfo>>) c -> {
            List<ColumnInfo> columns = new ArrayList<>();
            try (ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), c.getSchema(), "owner_audit", null)) {
                while (rs.next()) {
                    columns.add(new ColumnInfo(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                            rs.getInt("DATA_TYPE")));
                }
            }
            return columns;
        });
    }

    private static String template() {
        try {
            return new ClassPathResource(GrantApplier.TEMPLATE, OwnerAuditSchemaTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The rights the template gives on one table. */
    private static Set<String> rightsOn(String table) {
        Set<String> rights = new TreeSet<>();
        StringBuilder withoutComments = new StringBuilder();
        for (String line : template().split("\\R")) {
            if (!line.strip().startsWith("--")) {
                withoutComments.append(line).append('\n');
            }
        }
        for (String statement : withoutComments.toString().split(";")) {
            Matcher matcher = STATEMENT.matcher(statement.strip());
            if (matcher.matches() && table.equals(matcher.group(2))) {
                rights.addAll(List.of(matcher.group(1).split(", ")));
            }
        }
        return rights;
    }

    @Test
    @DisplayName("SCH-039: the table owner_audit exists with the columns id, occurred_at, actor, operation, subject and detail, and occurred_at is a TIMESTAMP (without a zone: the value is UTC by SCH-018/019)")
    void sch039_theTableAndItsColumns() {
        List<ColumnInfo> columns = ownerAuditColumns();

        assertThat(columns).extracting(ColumnInfo::name)
                .containsExactlyInAnyOrder("id", "occurred_at", "actor", "operation", "subject", "detail");
        assertThat(columns).filteredOn(column -> "occurred_at".equals(column.name())).extracting(ColumnInfo::type)
                .containsExactly(Types.TIMESTAMP);
        jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject, detail) VALUES (939001, "
                + "TIMESTAMP '2026-11-05 10:00:00', 'owner', 'GRANT_ISSUED', 'claude:a|p', 'detail text')").update();
        assertThat(jdbc.sql("SELECT occurred_at FROM owner_audit WHERE id = 939001").query(LocalDateTime.class).single())
                .isEqualTo(LocalDateTime.parse("2026-11-05T10:00:00"));
    }

    @Test
    @DisplayName("SCH-039: an operation outside the owner operations is refused with SQLState class 23, the owner operations (IMPORT among them) are accepted, and the counter row OWNER_AUDIT exists")
    void sch039_theOperationsAreASetAndTheCounterExists() {
        Throwable refused = catchThrowable(() -> jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, "
                + "subject) VALUES (939002, TIMESTAMP '2026-11-05 10:00:00', 'owner', 'NOT_AN_OPERATION', 'x')")
                .update());
        assertThat(refused).as("the insert is refused").isNotNull();
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(refused);
        assertThat(cause).isInstanceOf(SQLException.class);
        assertThat(((SQLException) cause).getSQLState()).startsWith("23");

        jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) VALUES (939003, "
                + "TIMESTAMP '2026-11-05 10:00:00', 'owner', 'IMPORT', 'legacy')").update();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE id IN (939002, 939003)").query(Long.class).single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM id_counter WHERE name = 'OWNER_AUDIT'").query(Long.class).single())
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("SCH-039: the grant template gives the application account SELECT and INSERT on owner_audit and nothing else (no UPDATE, no DELETE)")
    void sch039_theTemplateGrantsSelectAndInsertOnly() {
        assertThat(rightsOn("owner_audit")).containsExactly("INSERT", "SELECT");
    }
}
