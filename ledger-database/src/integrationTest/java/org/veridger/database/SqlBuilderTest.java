// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.support.ReportingDataSource;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * SQB-002 to SQB-006: {@link SqlBuilder} without a real database, on a DataSource whose connection reports a given product name
 * (the connection to the real PostgreSQL is SqlBuilderConnectionTest). PostgreSQL is the one product the builder writes SQL for:
 * every statement is PostgreSQL's, and a connection of any other product gets none.
 */
@VeridgerKind("INT")
class SqlBuilderTest {

    private static final List<String> COLUMNS = List.of("project_id", "kind_code", "next_no");
    private static final List<String> KEY = List.of("project_id", "kind_code");
    private static final List<String> UPDATED = List.of("next_no");
    private static final String PLAIN_INSERT = "INSERT INTO test_case_seq (project_id, kind_code, next_no) "
            + "VALUES (:project_id, :kind_code, :next_no)";

    private static SqlBuilder postgres() throws SQLException {
        return new SqlBuilder(ReportingDataSource.of("PostgreSQL").source());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9815")
    @Test
    @DisplayName("SQB-002 the row limit of PostgreSQL, with a placeholder and never a value, and applyLimit after an ORDER BY")
    void theRowLimit() throws SQLException {
        SqlBuilder builder = postgres();
        assertThat(builder.generateLimit(":count")).isEqualTo("FETCH FIRST :count ROWS ONLY");
        assertThat(builder.generateLimit("?")).isEqualTo("FETCH FIRST ? ROWS ONLY");
        assertThat(builder.applyLimit("SELECT id FROM item ORDER BY id DESC", ":row_count"))
                .isEqualTo("SELECT id FROM item ORDER BY id DESC FETCH FIRST :row_count ROWS ONLY");
        assertThatThrownBy(() -> builder.applyLimit("SELECT id FROM item", "?")).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9816")
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "0", "-1", "1 ROWS ONLY; SELECT 2", ":Count", ":", "??", "count", "1234567890"})
    @DisplayName("the row limit is a parameter marker or a positive number; any other text is refused and never joined into the clause")
    void theRowLimitTakesNoOtherText(String parameter) throws SQLException {
        SqlBuilder builder = postgres();
        assertThatThrownBy(() -> builder.generateLimit(parameter)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a parameter marker or a positive number");
        assertThat(builder.generateLimit("50")).isEqualTo("FETCH FIRST 50 ROWS ONLY");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9817")
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM (SELECT id FROM item ORDER BY id) x",
            "SELECT id, ROW_NUMBER() OVER (ORDER BY id) FROM item",
            "SELECT id FROM item WHERE title = 'order by id'",
            "SELECT id FROM item WHERE title = 'it''s ORDER BY id' AND (id > 1)"})
    @DisplayName("applyLimit wants an ORDER BY of the query itself: one of a subquery, a window or a text literal does not order its rows")
    void anInnerOrderDoesNotOrderTheQuery(String statement) throws SQLException {
        SqlBuilder builder = postgres();
        assertThatThrownBy(() -> builder.applyLimit(statement, "?")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires an ORDER BY clause");
        assertThat(builder.applyLimit(statement + " ORDER BY id", "?"))
                .isEqualTo(statement + " ORDER BY id FETCH FIRST ? ROWS ONLY");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0503")
    @Test
    @DisplayName("SQB-002 the product is read from the connection once; later calls do not ask the database again")
    void theProductIsResolvedOnce() throws SQLException {
        ReportingDataSource database = ReportingDataSource.of("PostgreSQL");
        SqlBuilder builder = new SqlBuilder(database.source());
        for (int i = 0; i < 3; i++) {
            assertThat(builder.generateLimit("?")).isEqualTo("FETCH FIRST ? ROWS ONLY");
        }
        verify(database.metaData(), times(1)).getDatabaseProductName();
    }

    /** Every statement of the builder, each asked once of a builder. */
    static Stream<Consumer<SqlBuilder>> statements() {
        return Stream.of(builder -> builder.generateLimit("?"),
                SqlBuilder::requirePostgreSql,
                SqlBuilder::generateEncodingProbe,
                builder -> builder.generateInsertUnlessKey("test_case_seq", COLUMNS, KEY),
                builder -> builder.generateUpsert("test_case_seq", COLUMNS, KEY, UPDATED),
                builder -> builder.generateUpsert("test_ms_summary",
                        List.of("project_id", "milestone_id", "member_count", "version"),
                        List.of("project_id", "milestone_id"), List.of("member_count"), "version"),
                builder -> builder.applyLimit("SELECT 1 FROM t ORDER BY 1", "?"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9818")
    @ParameterizedTest
    @ValueSource(strings = {"Apache Derby", "MySQL", "MariaDB", "Oracle", "Microsoft SQL Server", "DB2/LINUXX8664", "H2"})
    @DisplayName("SQB-002 a connection of another product than PostgreSQL gets no statement: each is refused, and the refusal is not remembered")
    void anotherProductIsRefusedEachTime(String product) throws SQLException {
        ReportingDataSource database = ReportingDataSource.of(product);
        SqlBuilder builder = new SqlBuilder(database.source());
        List<Consumer<SqlBuilder>> all = statements().toList();
        for (Consumer<SqlBuilder> statement : all) {
            assertThatThrownBy(() -> statement.accept(builder)).as(product).isInstanceOfSatisfying(InfrastructureException.class,
                    refused -> {
                        assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
                        assertThat(refused.args()).containsExactly(product);
                    });
        }
        verify(database.metaData(), times(all.size())).getDatabaseProductName();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0504")
    @Test
    @DisplayName("SQB-003 requireSame accepts a PostgreSQL URL whose connection reports PostgreSQL, and refuses a connection of another product with both named")
    void requireSameComparesTheConfiguredAndTheConnectedProduct() {
        assertThatCode(() -> SqlBuilder.requireSame("jdbc:postgresql://localhost/db", "PostgreSQL")).doesNotThrowAnyException();
        assertThatThrownBy(() -> SqlBuilder.requireSame("jdbc:postgresql://localhost/db", "MySQL"))
                .isInstanceOfSatisfying(InfrastructureException.class, mismatch -> {
                    assertThat(mismatch.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_MISMATCH);
                    assertThat(mismatch.args()).containsExactly("POSTGRESQL", "MySQL");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9819")
    @ParameterizedTest
    @ValueSource(strings = {"jdbc:mysql://localhost/db", "jdbc:mariadb://localhost/db", "jdbc:oracle:thin:@localhost:1521/db",
            "jdbc:db2://localhost/db", "jdbc:sqlserver://localhost", "jdbc:h2:mem:x", "jdbc:derby:memory:x;create=true"})
    @DisplayName("SQB-004 a URL of another product than PostgreSQL is refused without a connection, whatever the connection reports")
    void aUrlOfAnotherProductIsRefused(String url) {
        for (String product : new String[] {"PostgreSQL", "MySQL"}) {
            assertThatThrownBy(() -> SqlBuilder.requireSame(url, product)).as(url)
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9820")
    @Test
    @DisplayName("SQB-004 a refused URL is named without its password, and an absent product name is a business failure, not a NullPointerException")
    void aRefusalShowsNoPassword() {
        assertThatThrownBy(() -> SqlBuilder.requirePostgreSqlUrl("jdbc:nothing://localhost/db?user=a&password=top-secret"))
                .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
                    assertThat(refused.args().getFirst()).doesNotContain("top-secret").contains("***");
                });
        assertThatThrownBy(() -> SqlBuilder.requirePostgreSqlProduct(null)).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED));
        assertThatCode(() -> SqlBuilder.requirePostgreSqlUrl("jdbc:postgresql://localhost/db")).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9821")
    @Test
    @DisplayName("the keyed writes: the insert that skips a taken key (ON CONFLICT DO NOTHING) and the upsert (ON CONFLICT DO UPDATE), every value a named parameter")
    void theKeyedWrites() throws SQLException {
        SqlBuilder builder = postgres();
        assertThat(builder.generateInsertUnlessKey("test_case_seq", COLUMNS, KEY).sql())
                .isEqualTo(PLAIN_INSERT + " ON CONFLICT (project_id, kind_code) DO NOTHING");
        assertThat(builder.generateUpsert("test_case_seq", COLUMNS, KEY, UPDATED))
                .isEqualTo(PLAIN_INSERT + " ON CONFLICT (project_id, kind_code) DO UPDATE SET next_no = EXCLUDED.next_no");
        assertThat(builder.generateUpsert("test_ms_summary",
                List.of("project_id", "milestone_id", "member_count", "version"),
                List.of("project_id", "milestone_id"), List.of("member_count"), "version"))
                .isEqualTo("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, version) "
                        + "VALUES (:project_id, :milestone_id, :member_count, :version) "
                        + "ON CONFLICT (project_id, milestone_id) DO UPDATE SET "
                        + "member_count = EXCLUDED.member_count, version = test_ms_summary.version + 1");
        assertThatThrownBy(() -> builder.generateUpsert("test_ms_summary",
                List.of("project_id", "milestone_id", "member_count", "version"),
                List.of("project_id", "milestone_id"), List.of("member_count"), "member_count"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.generateUpsert("test_ms_summary",
                List.of("project_id", "milestone_id", "member_count", "version"),
                List.of("project_id", "milestone_id"), List.of("member_count"), "project_id"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.generateUpsert("test_ms_summary",
                List.of("project_id", "milestone_id", "member_count", "version"),
                List.of("project_id", "milestone_id"), List.of("member_count"), "other"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.generateUpsert("test_ms_summary",
                List.of("project_id", "milestone_id", "member_count", "version"),
                List.of("project_id", "milestone_id"), List.of("member_count"), "BadName"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9822")
    @Test
    @DisplayName("the outcome of the insert unless the key is taken: one affected row is an insert and none a skip")
    void theOutcomeOfTheSkip() throws SQLException {
        SqlBuilder.InsertUnlessKey insert = postgres().generateInsertUnlessKey("test_case_seq", COLUMNS, KEY);
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
        when(jdbc.sql(anyString())).thenReturn(statement);
        UnaryOperator<JdbcClient.StatementSpec> bound = spec -> spec.param("next_no", 1L);
        when(statement.param("next_no", 1L)).thenReturn(statement);

        when(statement.update()).thenReturn(1, 0);
        assertThat(insert.insert(jdbc, bound)).isTrue();
        assertThat(insert.insert(jdbc, bound)).isFalse();
        verify(jdbc, times(2)).sql(insert.sql());
        verify(statement, times(2)).param("next_no", 1L);
    }

    /** Names a keyed write refuses: the upsert always, the insert unless the key is taken too where {@code skipRefused}. */
    private record Refused(String why, String table, List<String> columns, List<String> key, List<String> updated,
            boolean skipRefused) {
        @Override
        public String toString() {
            return why;
        }
    }

    static Stream<Refused> refusedNames() {
        return Stream.of(
                new Refused("a statement in the table name", "test_case_seq; DROP TABLE x", COLUMNS, KEY, UPDATED, true),
                new Refused("upper case", "Test_Case_Seq", COLUMNS, KEY, UPDATED, true),
                new Refused("a space", "test_case_seq", List.of("project_id", "kind code", "next_no"), KEY, UPDATED, true),
                new Refused("a parameter marker", "test_case_seq", List.of("project_id", "kind_code", ":next_no"), KEY, UPDATED,
                        true),
                new Refused("a quote", "test_case_seq", List.of("project_id", "kind_code", "next_no\""), KEY, UPDATED, true),
                new Refused("a leading digit", "test_case_seq", List.of("project_id", "kind_code", "1next"), KEY, UPDATED, true),
                new Refused("a column twice", "test_case_seq", List.of("project_id", "kind_code", "project_id"), KEY, UPDATED,
                        true),
                new Refused("no column", "test_case_seq", List.of(), List.of(), UPDATED, true),
                new Refused("no key", "test_case_seq", COLUMNS, List.of(), UPDATED, true),
                new Refused("a key outside the columns", "test_case_seq", COLUMNS, List.of("project_id", "other"), UPDATED, true),
                new Refused("nothing to update", "test_case_seq", COLUMNS, KEY, List.of(), false),
                new Refused("an update of the key", "test_case_seq", COLUMNS, KEY, List.of("kind_code"), false),
                new Refused("an update outside the columns", "test_case_seq", COLUMNS, KEY, List.of("other"), false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9823")
    @ParameterizedTest
    @MethodSource("refusedNames")
    @DisplayName("a keyed write is refused before any text is made for a name that is not a lowercase identifier, a column given twice, a key that is empty or not a part of the columns, and updated columns that are empty, unknown or a part of the key")
    void theNamesOfAKeyedWriteAreChecked(Refused refused) throws SQLException {
        SqlBuilder builder = postgres();
        assertThatThrownBy(() -> builder.generateUpsert(refused.table(), refused.columns(), refused.key(), refused.updated()))
                .isInstanceOf(IllegalArgumentException.class);
        if (refused.skipRefused()) {
            assertThatThrownBy(() -> builder.generateInsertUnlessKey(refused.table(), refused.columns(), refused.key()))
                    .isInstanceOf(IllegalArgumentException.class);
        } else {
            assertThatCode(() -> builder.generateInsertUnlessKey(refused.table(), refused.columns(), refused.key()))
                    .as("the insert has no updated columns").doesNotThrowAnyException();
        }
    }
}
