// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One migrated ledger for the tests of a class, one test after the other: every test starts from the rows that the ledger had at
 * first, and {@link #reset()} after each test puts them back. A table that was empty is emptied again, and the tables that a new
 * project also writes to ({@link #SHARED_WITH_PROJECTS}) get their first rows again; any other row that a test left changed fails
 * that test, so no test can hand its rows to the next one unseen. A test that has to change rows the ledger had
 * at first takes a database of its own ({@link TestLedgerDatabase#migrated()}).
 */
public final class SharedLedger implements AutoCloseable {

    /** Counters that only grow, whatever the commands do. No test of a shared ledger reads them. */
    private static final Set<String> COUNTERS = Set.of("code_revision", "id_counter", "work_rule_lock");

    /**
     * The tables with rows of their own that go, or gain a row, with the projects: the codes in use, the rule set of all projects
     * and the default project. Each comes after the tables that it refers to.
     */
    private static final List<String> SHARED_WITH_PROJECTS = List.of("code_namespace", "work_rule_set", "default_project");

    private final TestLedgerDatabase database;
    private final String digests;
    private final Map<String, String> first;
    /** The first rows of {@link #SHARED_WITH_PROJECTS}, as a JSON array for each table. */
    private final Map<String, String> firstRows = new TreeMap<>();

    /** Shares the ledger with the rows it has now, which every test starts with; it is closed with this. */
    public SharedLedger(TestLedgerDatabase database) {
        this.database = database;
        List<String> tables = database.jdbc().sql("SELECT table_name FROM information_schema.tables WHERE table_schema = :schema "
                + "AND table_type = 'BASE TABLE' ORDER BY table_name").param("schema", database.schemaName())
                .query((row, _) -> row.getString(1)).list().stream().filter(table -> !COUNTERS.contains(table)).toList();
        this.digests = tables.stream().map(("SELECT '%1$s' AS name, COALESCE(md5(string_agg(one_row::text, ',' ORDER BY one_row::text)), '') "
                + "AS digest FROM %1$s one_row")::formatted).collect(Collectors.joining(" UNION ALL "));
        this.first = digests();
        SHARED_WITH_PROJECTS.forEach(table -> firstRows.put(table, database.jdbc()
                .sql("SELECT COALESCE(json_agg(one_row), '[]')::text FROM %s one_row".formatted(table)).query(String.class).single()));
    }

    /** The connections of the owner account. */
    public DataSource dataSource() {
        return database.dataSource();
    }

    /** The statements of the test on the ledger, as the owner account. */
    public JdbcClient jdbc() {
        return database.jdbc();
    }

    /** Every table with a digest of its rows, which is empty for a table without a row. */
    private Map<String, String> digests() {
        Map<String, String> found = new TreeMap<>();
        database.jdbc().sql(digests).query(row -> {
            found.put(row.getString("name"), row.getString("digest"));
        });
        return found;
    }

    /** Puts the rows of the start back, after a test. */
    public void reset() {
        Map<String, String> now = digests();
        List<String> filled = new ArrayList<>(first.keySet());
        filled.removeIf(table -> !first.getOrDefault(table, "").isEmpty() || now.getOrDefault(table, "").isEmpty());
        if (!filled.isEmpty()) {
            filled.addAll(SHARED_WITH_PROJECTS);
            database.jdbc().sql("TRUNCATE " + String.join(", ", filled) + " CASCADE").update();
            SHARED_WITH_PROJECTS.forEach(table -> database.jdbc()
                    .sql("INSERT INTO %1$s SELECT * FROM json_populate_recordset(NULL::%1$s, :rows::json)".formatted(table))
                    .param("rows", firstRows.get(table)).update());
        }
        assertThat(digests()).as("the rows that the ledger had at first").isEqualTo(first);
    }

    @Override
    public void close() {
        database.close();
    }
}
