// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The planner statistics of a table after a large write of one transaction. The planner of PostgreSQL chooses a plan by the
 * statistics of the table, and the rows a transaction has just written are in none: after the first sync of a large suite,
 * the reads of the same transaction took the rows of the new project for a handful and read the whole project again for each
 * chunk of ids. {@code ANALYZE} in the transaction samples its own new rows too, so the reads after it plan by the table as it
 * is. Its lock lets every row write of other transactions go on and only waits for another analysis of the same table.
 */
final class PlannerStatistics {

    /** Tables whose planner statistics are refreshed after a bulk write in one transaction. */
    enum Table {
        TEST_CASE("ANALYZE test_case"),
        TEST_CASE_MILESTONE("ANALYZE test_case_milestone"),
        TEST_CASE_STATE("ANALYZE test_case_state");

        private final String analyzeSql;

        Table(String analyzeSql) {
            this.analyzeSql = analyzeSql;
        }
    }

    /** The fewest rows of one write that refresh the statistics: more than one chunk of a read by ids. */
    static final int LARGE_WRITE = 1000;

    private PlannerStatistics() {
    }

    /** Refreshes the statistics of {@code table} when the write of {@code rows} rows is large. */
    static void refreshAfter(JdbcClient jdbc, Table table, long rows) {
        if (rows >= LARGE_WRITE) {
            jdbc.sql(table.analyzeSql).update();
        }
    }
}
