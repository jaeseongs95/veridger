// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;

/**
 * OPK-013: the part of the schema of the operation key that {@code SchemaCatalogTest} does not look at: the index of
 * {@code history} is named {@code ix_history_operation_key} and covers {@code operation_key} only, no index and no column of
 * the old name {@code request_id} is left in either table, and {@code request_receipt} keeps its table name.
 */
@DatabaseTest
class OperationKeyIndexTest {

    private LedgerTestContext ctx;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
    }

    private record IndexColumn(String index, String column) {
    }

    private List<IndexColumn> indexColumns(String table) {
        return new JdbcTemplate(ctx.pool()).execute((ConnectionCallback<List<IndexColumn>>) c -> {
            List<IndexColumn> found = new ArrayList<>();
            try (ResultSet rs = c.getMetaData().getIndexInfo(c.getCatalog(), c.getSchema(), table, false, false)) {
                while (rs.next()) {
                    String name = rs.getString("INDEX_NAME");
                    String column = rs.getString("COLUMN_NAME");
                    if (name != null && column != null) {
                        found.add(new IndexColumn(name.toLowerCase(Locale.ROOT), column.toLowerCase(Locale.ROOT)));
                    }
                }
            }
            return found;
        });
    }

    @Test
    @DisplayName("OPK-013: the index of history on the operation key is ix_history_operation_key, over operation_key alone, and no index of either table is named or built on request_id")
    void opk013_theIndexIsNamedAfterTheOperationKey() {
        List<IndexColumn> history = indexColumns("history");

        assertThat(history).contains(new IndexColumn("ix_history_operation_key", "operation_key"));
        assertThat(history.stream().filter(index -> "ix_history_operation_key".equals(index.index())))
                .as("one column").hasSize(1);
        for (String table : List.of("history", "request_receipt")) {
            assertThat(indexColumns(table)).as("indexes of %s", table)
                    .noneMatch(index -> index.index().contains("request_id") || "request_id".equals(index.column()));
        }
    }

    @Test
    @DisplayName("OPK-013: the receipt table is still called request_receipt and its primary key pk_request_receipt covers author_id and operation_key")
    void opk013_theReceiptTableKeepsItsName() {
        List<IndexColumn> receipt = indexColumns("request_receipt");

        assertThat(receipt).contains(new IndexColumn("pk_request_receipt", "author_id"),
                new IndexColumn("pk_request_receipt", "operation_key"));
        assertThat(receipt.stream().filter(index -> "pk_request_receipt".equals(index.index())).map(IndexColumn::column))
                .containsExactlyInAnyOrder("author_id", "operation_key");
    }
}
