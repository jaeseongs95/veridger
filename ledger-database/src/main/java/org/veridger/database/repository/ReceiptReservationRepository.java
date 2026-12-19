// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Receipt;

/**
 * Inserts the reservation of a receipt, in the transaction of the write, unless the author already has a receipt under the
 * operation key. A reservation of the same pair by a transaction still in flight is waited for: when that one commits the
 * insert is skipped, when it rolls back the insert is made. The caller learns which from the answer, and the transaction stays
 * usable either way, so it can read the receipt that won (see {@link SqlBuilder#generateSkipDuplicateKey()}).
 */
@Repository
public class ReceiptReservationRepository {

    private static final String INSERT = "INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, "
            + "login, created_at) VALUES (:key, :operation, :digest, :author, :login, :createdAt)";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public ReceiptReservationRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    /**
     * Inserts {@code receipt} (a reservation, without a response). True when it was inserted; false when the author already had
     * a receipt under the operation key, committed before or by a transaction that this one waited for.
     */
    public boolean reserve(Receipt receipt) {
        Optional<String> skip = sql.generateSkipDuplicateKey();
        if (skip.isPresent()) {
            return insert(INSERT + " " + skip.orElseThrow(), receipt) == 1;
        }
        try {
            insert(INSERT, receipt);
            return true;
        } catch (DuplicateKeyException taken) {
            return false;
        }
    }

    private int insert(String statement, Receipt receipt) {
        return jdbc.sql(statement)
                .param("key", receipt.operationKey().toString())
                .param("operation", receipt.operation().name())
                .param("digest", receipt.payloadSha256().hex())
                .param("author", receipt.authorId().value())
                .param("login", receipt.login())
                .param("createdAt", UtcTime.toDb(receipt.createdAt()))
                .update();
    }
}
