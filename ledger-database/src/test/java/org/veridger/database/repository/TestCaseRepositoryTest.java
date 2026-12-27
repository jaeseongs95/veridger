// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Statement;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.TestCaseState;

/** How {@link TestCaseRepository#updateCases} sends many updates and reads what the driver answers. */
@VeridgerKind("UNIT")
class TestCaseRepositoryTest {

    private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");

    private final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
    private final NamedParameterJdbcOperations named = mock(NamedParameterJdbcOperations.class);
    private final TestCaseRepository repository =
            new TestCaseRepository(jdbc, mock(JdbcTemplate.class), named, mock(SqlBuilder.class));

    private static TestCaseRepository.Case updated(int number, long version) {
        return new TestCaseRepository.Case("P-TC-UNIT-" + number, "p", "UNIT", number, number, "title", null, "purpose", null,
                null, null, null, null, null, null, null, null, "key" + number, null, null, null, TestCaseState.ACTIVE, version,
                "user:owner", AT, "user:owner", AT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d21-6")
    @Test
    @DisplayName("many updates go in batches of a thousand, and those that changed no row are answered")
    void updatesGoInBatches() {
        when(named.batchUpdate(anyString(), any(SqlParameterSource[].class))).thenAnswer(call -> {
            int[] rows = new int[((SqlParameterSource[]) call.getArgument(1)).length];
            Arrays.fill(rows, 1);
            rows[rows.length - 1] = 0;
            return rows;
        });
        List<TestCaseRepository.Case> cases = IntStream.rangeClosed(1, 1001).mapToObj(i -> updated(i, 1)).toList();

        assertThat(repository.updateCases(cases)).containsExactly(cases.get(999), cases.get(1000));
        verify(named, times(2)).batchUpdate(anyString(), any(SqlParameterSource[].class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d21-7")
    @Test
    @DisplayName("an update that the driver counts no rows of is answered only when the stored row is not the one written")
    void anUncountedUpdateIsReadBack() {
        TestCaseRepository.Case stored = updated(1, 2);
        TestCaseRepository.Case missed = updated(2, 2);
        when(named.batchUpdate(anyString(), any(SqlParameterSource[].class)))
                .thenReturn(new int[] {Statement.SUCCESS_NO_INFO, Statement.SUCCESS_NO_INFO});
        when(jdbc.sql(anyString()).param(eq("ids"), any()).query(ArgumentMatchers.<RowMapper<Object>>any()).list())
                .thenReturn(List.of(stored, updated(2, 1)));

        assertThat(repository.updateCases(List.of(stored, missed))).containsExactly(missed);
    }
}
