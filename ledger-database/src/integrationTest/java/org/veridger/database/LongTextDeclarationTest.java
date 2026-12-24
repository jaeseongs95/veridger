// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
 * RUN-001, RUN-002: the declaration that the placeholder {@code ${long_text}} of the schema files stands for is {@link SqlBuilder}'s.
 * No database here. The declaration of the test PostgreSQL that holds 40000 characters is RUN-004, in {@code SchemaMigratorTest}.
 */
@VeridgerKind("INT")
class LongTextDeclarationTest {

    private static SqlBuilder reporting(String product) throws SQLException {
        return new SqlBuilder(ReportingDataSource.of(product).source());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9545")
    @DisplayName("RUN-001: the long text type of PostgreSQL is TEXT, never blank or a placeholder")
    @Test
    void run001_theDeclarationOfPostgreSql() {
        assertThat(SqlBuilder.LONG_TEXT_TYPE).isEqualTo("TEXT").doesNotContain("${");
        assertThat(SqlBuilder.LONG_TEXT_PLACEHOLDER).isEqualTo("${long_text}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9546")
    @DisplayName("RUN-002: the check that the migrator asks for first refuses a connection of another product and accepts PostgreSQL")
    @ParameterizedTest
    @ValueSource(strings = {"Apache Derby", "MySQL", "MariaDB", "Oracle", "Microsoft SQL Server", "DB2/LINUXX8664", "H2"})
    void run002_anotherProductIsRefused(String product) throws SQLException {
        assertThatCode(reporting("PostgreSQL")::requirePostgreSql).doesNotThrowAnyException();
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> reporting(product).requirePostgreSql());
        assertThat(refused).as(product).isNotNull();
        assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
    }
}
