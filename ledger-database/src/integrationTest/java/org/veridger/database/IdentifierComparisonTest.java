// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.schema.IdentifierComparison;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.TestSql;

/** A database whose text columns ignore case or accents is refused when it is connected: identifiers must compare exactly. */
@VeridgerKind("INT")
@DatabaseTest
class IdentifierComparisonTest {

    private LedgerTestContext ctx;
    private JdbcClient jdbc;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        jdbc = TestSql.client(ctx.pool());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9544")
    @Test
    @DisplayName("an exact (deterministic) collation passes; a case- or accent-insensitive collation of the columns is refused by the "
            + "check, by the verifier of the startup guard and by the migrator")
    void anInsensitiveCollationIsRefused() {
        SchemaHistoryRepository history = TestSchemaServices.history(ctx.pool());
        SchemaProperties properties = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, ctx.schemaName());
        SchemaVerifier verifier = TestSchemaServices.verifier(ctx.pool(), properties);
        IdentifierComparison.require(history);
        verifier.verify();

        // PostgreSQL: a nondeterministic ICU collation at strength 1 ignores case and accents, as a _ci/_ai collation of another
        // database does; it is set on the column that the check asks, and taken back after
        jdbc.sql("CREATE COLLATION ledger_test_ci (provider = icu, locale = 'und-u-ks-level1', deterministic = false)").update();
        try {
            jdbc.sql("ALTER TABLE schema_history ALTER COLUMN script TYPE VARCHAR(255) COLLATE ledger_test_ci").update();
            assertThatThrownBy(() -> IdentifierComparison.require(history)).isInstanceOfSatisfying(InfrastructureException.class,
                    e -> assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE));
            assertThatThrownBy(verifier::verify).isInstanceOfSatisfying(InfrastructureException.class,
                    e -> assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE));
            assertThatThrownBy(() -> TestSchemaServices.migrator(ctx.pool(), properties, ctx.clock()).migrate())
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE));
        } finally {
            jdbc.sql("ALTER TABLE schema_history ALTER COLUMN script TYPE VARCHAR(255) COLLATE \"default\"").update();
            jdbc.sql("DROP COLLATION ledger_test_ci").update();
        }
        IdentifierComparison.require(history);
        verifier.verify();
    }
}
