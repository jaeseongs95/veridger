// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SqlBuilder.Database;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;

/**
 * Which statement {@link ReceiptReservationRepository#reserve} runs for a product and how it reads the outcome: the insert
 * unless the key is taken of {@link SqlBuilder}, for {@code request_receipt} and its key {@code (author_id, operation_key)}. On
 * PostgreSQL the insert skips a taken key and the affected rows decide; on a product where a duplicate-key failure ends only the
 * statement (Oracle here), the plain insert runs and the failure means the key was taken. The waiting for a reservation in
 * flight is the database's own and is run on PostgreSQL by the receipt tests of the application.
 */
class ReceiptReservationRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-19T09:30:00.123456789Z");
    private static final Receipt RESERVATION = Receipt.reserve(OperationKey.parse("op-key-1"), ReceiptOperation.SAVE,
            Sha256.ofText("payload"), AuthorId.of("claude:reserve"), Channel.AUTHOR, NOW);

    private JdbcClient jdbc;
    private JdbcClient.StatementSpec statement;
    private SqlBuilder sqlBuilder;
    private ReceiptReservationRepository repository;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcClient.class);
        statement = mock(JdbcClient.StatementSpec.class);
        sqlBuilder = mock(SqlBuilder.class);
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.param(anyString(), any())).thenReturn(statement);
        repository = new ReceiptReservationRepository(jdbc, sqlBuilder);
    }

    @Test
    @DisplayName("on PostgreSQL the insert skips a taken key of the pair (author, operation key) and one affected row is a reservation, none is a key that another call holds; every column of the reservation is bound")
    void onPostgreSqlTheAffectedRowsDecide() {
        product(Database.POSTGRESQL);
        when(statement.update()).thenReturn(1, 0);

        assertThat(repository.reserve(RESERVATION)).isTrue();
        assertThat(repository.reserve(RESERVATION)).isFalse();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).sql(sql.capture());
        assertThat(sql.getAllValues()).allSatisfy(text -> assertThat(text)
                .isEqualTo("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, "
                        + "created_at) VALUES (:operation_key, :operation, :payload_sha256, :author_id, :login, :created_at) "
                        + "ON CONFLICT (author_id, operation_key) DO NOTHING"));
        verify(statement, times(2)).param("operation_key", "op-key-1");
        verify(statement, times(2)).param("operation", "SAVE");
        verify(statement, times(2)).param("payload_sha256", Sha256.ofText("payload").hex());
        verify(statement, times(2)).param("author_id", "claude:reserve");
        verify(statement, times(2)).param("login", Channel.AUTHOR.login());
        verify(statement, times(2)).param("created_at", LocalDateTime.parse("2026-12-19T09:30:00.123456"));
    }

    @Test
    @DisplayName("on a product whose failed statement leaves the transaction usable (Oracle) the plain insert runs: a row is a reservation, the duplicate-key failure is a key that another call holds")
    void elsewhereTheDuplicateKeyFailureDecides() {
        product(Database.ORACLE);
        when(statement.update()).thenReturn(1).thenThrow(new DuplicateKeyException("taken"));

        assertThat(repository.reserve(RESERVATION)).isTrue();
        assertThat(repository.reserve(RESERVATION)).isFalse();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).sql(sql.capture());
        assertThat(sql.getAllValues()).allSatisfy(text -> assertThat(text).endsWith(":created_at)"));
    }

    /** The builder answers the keyed write of {@code database}, the text that the product of the connection would get. */
    private void product(Database database) {
        when(sqlBuilder.generateInsertUnlessKey(anyString(), anyList(), anyList())).thenAnswer(call -> SqlBuilder
                .generateInsertUnlessKey(database, call.getArgument(0), call.getArgument(1), call.getArgument(2)));
    }
}
