// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Rows and table rights read as text, for the tests that compare a database before and after an upgrade. */
public final class QueryRows {

    private QueryRows() {
    }

    /** Each row of {@code query} as its column values in order, joined with {@code separator}. */
    public static List<String> rows(JdbcClient.StatementSpec query, String separator) {
        return query.query((rs, _) -> {
            List<String> values = new ArrayList<>();
            for (int column = 1; column <= rs.getMetaData().getColumnCount(); column++) {
                values.add(rs.getString(column));
            }
            return String.join(separator, values);
        }).list();
    }

    /** Each row of {@code query} as {@code column=value} pairs in column order, joined with commas. */
    public static List<String> namedRows(JdbcClient.StatementSpec query) {
        return query.query((rs, _) -> {
            ResultSetMetaData meta = rs.getMetaData();
            List<String> values = new ArrayList<>();
            for (int column = 1; column <= meta.getColumnCount(); column++) {
                values.add(meta.getColumnName(column) + "=" + rs.getString(column));
            }
            return String.join(",", values);
        }).list();
    }

    /** Runs {@code migration} and asserts that the table rights of {@code account} in {@code schema} are still {@code before}. */
    public static void assertGrantsNothing(Runnable migration, JdbcClient owner, String schema, String account,
            Map<String, TreeSet<String>> before) {
        migration.run();
        assertThat(rights(owner, schema, account)).as("the migration grants nothing").isEqualTo(before);
    }

    /** The table rights of {@code account} in {@code schema}, per table, as sorted privilege names. */
    public static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        Map<String, TreeSet<String>> rights = new TreeMap<>();
        owner.sql("SELECT table_name, privilege_type FROM information_schema.role_table_grants "
                + "WHERE table_schema = :schema AND grantee = :account")
                .param("schema", schema).param("account", account)
                .query((rs, _) -> rights.computeIfAbsent(rs.getString(1), _ -> new TreeSet<>())
                        .add(rs.getString(2)))
                .list();
        return rights;
    }
}
