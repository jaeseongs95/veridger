// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Fills in the response of a reserved receipt, once, before the transaction of the write commits. */
@Repository
public class ReceiptCompletionRepository {

    /** One receipt to complete as part of a batch flush. */
    public record FinishedReceipt(ActorId author, OperationKey operationKey, JsonDocument response) {
    }

    private static final String FINISH_POSITIONAL = "UPDATE request_receipt SET response = ? WHERE author_id = ? "
            + "AND operation_key = ? AND response IS NULL";

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;

    public ReceiptCompletionRepository(JdbcClient jdbc, JdbcTemplate batchJdbc) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
    }

    /** True when the receipt of the author and key existed without a response and now has one. */
    public boolean finish(ActorId author, OperationKey operationKey, JsonDocument response) {
        return jdbc.sql("UPDATE request_receipt SET response = :response WHERE author_id = :author "
                + "AND operation_key = :key AND response IS NULL")
                .param("response", response.text())
                .param("author", author.value())
                .param("key", operationKey.toString())
                .update() == 1;
    }

    /**
     * Completes reserved receipts in one JDBC batch update and returns the first key whose receipt was missing or already
     * finished ({@code null} when every receipt updated exactly one row). The PostgreSQL driver reports the update count of
     * each row; any other count ({@code Statement.SUCCESS_NO_INFO} included) or a count list of another length is a failure.
     */
    public @Nullable OperationKey finishAll(List<FinishedReceipt> items) {
        if (items.isEmpty()) {
            return null;
        }
        int[] counts = batchJdbc.batchUpdate(FINISH_POSITIONAL, items, items.size(), (ps, item) -> {
            ps.setString(1, item.response().text());
            ps.setString(2, item.author().value());
            ps.setString(3, item.operationKey().toString());
        })[0];
        if (counts.length != items.size()) {
            return items.getFirst().operationKey();
        }
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] != 1) {
                return items.get(i).operationKey();
            }
        }
        return null;
    }
}
