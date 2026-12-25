// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.support.ReportingDataSource;

/**
 * RUN-023: the query that proves the encoding of the database is {@link SqlBuilder}'s, written out here character for character.
 * No database here. How the answer of a database is judged is {@code DatabaseEncodingTest}; the probe on the test PostgreSQL is
 * RUN-029 in {@code SchemaMigratorTest}.
 */
@VeridgerKind("INT")
class EncodingProbeQueryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9537")
    @DisplayName("RUN-023: the probe casts both placeholders to a character type and counts code points, and holds no value")
    @Test
    void run023_theProbeOfPostgreSql() throws SQLException {
        String query = new SqlBuilder(ReportingDataSource.of("PostgreSQL").source()).generateEncodingProbe();

        assertThat(query).isEqualTo("SELECT CHAR_LENGTH(CAST(? AS VARCHAR(40))), CAST(? AS VARCHAR(40))");
    }
}
