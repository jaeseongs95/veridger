// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.sql.SQLException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.support.ReportingDataSource;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * RUN-023: the query that proves the encoding of the database is {@link SqlBuilder}'s, written out here character for character.
 * No database here. How the answer of a database is judged is {@code DatabaseEncodingTest}; the probe on the test PostgreSQL is
 * RUN-029 in {@code SchemaMigratorTest}.
 */
@VeridgerKind("INT")
class EncodingProbeQueryTest {

    private static SqlBuilder reporting(String product) throws SQLException {
        return new SqlBuilder(ReportingDataSource.of(product).source());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9537")
    @DisplayName("RUN-023: the probe casts both placeholders to a character type and counts code points, and holds no value")
    @Test
    void run023_theProbeOfPostgreSql() throws SQLException {
        String query = reporting("PostgreSQL").generateEncodingProbe();

        assertThat(query).isEqualTo("SELECT CHAR_LENGTH(CAST(? AS VARCHAR(40))), CAST(? AS VARCHAR(40))");
        assertThat(query.chars().filter(c -> c == '?').count()).isEqualTo(2);
        assertThat(query).doesNotContain(SqlBuilder.ENCODING_PROBE_TEXT).doesNotContain("'");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9538")
    @DisplayName("RUN-023: a connection of another product gets no probe: it is refused (DATABASE_PRODUCT_UNSUPPORTED)")
    @ParameterizedTest
    @ValueSource(strings = {"MySQL", "MariaDB", "Oracle", "Microsoft SQL Server", "DB2/LINUXX8664", "H2"})
    void run023_anotherProductIsRefused(String product) {
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> reporting(product).generateEncodingProbe());
        assertThat(refused).as(product).isNotNull();
        assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
        assertThat(refused.args()).containsExactly(product);
    }
}
