// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;

/**
 * Which statement {@link ReceiptReservationRepository#reserve} runs for a product and how it reads the outcome: on PostgreSQL
 * the insert skips a duplicate key and the affected rows decide; on the products where a duplicate-key failure ends only the
 * statement, the plain insert runs and the failure means the key was taken. The waiting for a reservation in flight is the
 * database's own and is run on PostgreSQL by the receipt tests of the application.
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
    @DisplayName("with the skip clause (PostgreSQL) the insert carries it and one affected row is a reservation, none is a key that another call holds; every column of the reservation is bound")
    void theSkipClauseDecidesByTheAffectedRows() {
        when(sqlBuilder.generateSkipDuplicateKey()).thenReturn(Optional.of("ON CONFLICT DO NOTHING"));
        when(statement.update()).thenReturn(1, 0);

        assertThat(repository.reserve(RESERVATION)).isTrue();
        assertThat(repository.reserve(RESERVATION)).isFalse();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).sql(sql.capture());
        assertThat(sql.getAllValues()).allSatisfy(text -> assertThat(text)
                .startsWith("INSERT INTO request_receipt (operation_key, operation, payload_sha256, author_id, login, "
                        + "created_at) VALUES (")
                .endsWith(") ON CONFLICT DO NOTHING")
                .doesNotContain("response"));
        verify(statement, times(2)).param("key", "op-key-1");
        verify(statement, times(2)).param("operation", "SAVE");
        verify(statement, times(2)).param("digest", Sha256.ofText("payload").hex());
        verify(statement, times(2)).param("author", "claude:reserve");
        verify(statement, times(2)).param("login", Channel.AUTHOR.login());
        verify(statement, times(2)).param("createdAt", LocalDateTime.parse("2026-12-19T09:30:00.123456"));
    }

    @Test
    @DisplayName("without the skip clause (a product whose failed statement leaves the transaction usable) the plain insert runs: a row is a reservation, the duplicate-key failure is a key that another call holds")
    void withoutTheClauseTheDuplicateKeyFailureDecides() {
        when(sqlBuilder.generateSkipDuplicateKey()).thenReturn(Optional.empty());
        when(statement.update()).thenReturn(1).thenThrow(new DuplicateKeyException("taken"));

        assertThat(repository.reserve(RESERVATION)).isTrue();
        assertThat(repository.reserve(RESERVATION)).isFalse();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).sql(sql.capture());
        assertThat(sql.getAllValues()).allSatisfy(text -> assertThat(text).endsWith(":createdAt)"));
    }
}
