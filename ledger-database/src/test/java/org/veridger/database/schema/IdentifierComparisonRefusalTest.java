// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/** What {@link IdentifierComparison#require} refuses from the two answers of the database (asked of PostgreSQL in IdentifierComparisonTest). */
@VeridgerKind("UNIT")
class IdentifierComparisonRefusalTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7585")
    @Test
    @DisplayName("an inexact default collation is refused before the columns are asked; nondeterministic columns are refused and all named; an exact database passes")
    void eachAnswerDecides() {
        SchemaHistoryRepository inexactDefault = mock(SchemaHistoryRepository.class);
        when(inexactDefault.defaultCollationIsInexact()).thenReturn(true);
        assertThatThrownBy(() -> IdentifierComparison.require(inexactDefault)).isInstanceOfSatisfying(InfrastructureException.class,
                e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE);
                    assertThat(e.args()).containsExactly("the default collation of the database");
                });
        verify(inexactDefault, never()).nondeterministicColumns();

        SchemaHistoryRepository columns = mock(SchemaHistoryRepository.class);
        when(columns.nondeterministicColumns()).thenReturn(List.of("issue.title", "project.code"));
        assertThatThrownBy(() -> IdentifierComparison.require(columns)).isInstanceOfSatisfying(InfrastructureException.class,
                e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE);
                    assertThat(e.args()).containsExactly("issue.title, project.code");
                });

        SchemaHistoryRepository exact = mock(SchemaHistoryRepository.class);
        when(exact.nondeterministicColumns()).thenReturn(List.of());
        assertThatCode(() -> IdentifierComparison.require(exact)).doesNotThrowAnyException();
    }
}
