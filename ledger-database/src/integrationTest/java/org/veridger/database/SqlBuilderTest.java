// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.SqlBuilder.Database;
import org.veridger.database.support.ReportingDataSource;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * SQB-002 .. SQB-006: the dialect of {@link SqlBuilder} without a real database. The pure parts (the clause of each product,
 * the check of a URL against a product, the products a URL or a name stands for) call the static methods; the parts that
 * resolve the product from a connection use a DataSource whose connection reports a given product name, which is exactly what
 * is varied here (the connection to the real PostgreSQL is SqlBuilderConnectionTest).
 */
class SqlBuilderTest {

    /** A product, the name its driver reports and the row limit it gets. */
    private record Dialect(Database database, String productName, String limit) {
    }

    static Stream<Dialect> dialects() {
        return Stream.of(new Dialect(Database.H2, "H2", "FETCH FIRST :count ROWS ONLY"),
                new Dialect(Database.POSTGRESQL, "PostgreSQL", "FETCH FIRST :count ROWS ONLY"),
                new Dialect(Database.ORACLE, "Oracle", "FETCH FIRST :count ROWS ONLY"),
                new Dialect(Database.DB2, "DB2/LINUXX8664", "FETCH FIRST :count ROWS ONLY"),
                new Dialect(Database.SQLSERVER, "Microsoft SQL Server", "OFFSET 0 ROWS FETCH NEXT :count ROWS ONLY"),
                new Dialect(Database.MARIADB, "MariaDB", "OFFSET 0 ROWS FETCH NEXT :count ROWS ONLY"),
                new Dialect(Database.MYSQL, "MySQL", "LIMIT :count"));
    }

    @ParameterizedTest
    @MethodSource("dialects")
    @DisplayName("SQB-002 the row limit of each of the seven products, with a placeholder and never a value")
    void rendersTheRowLimitOfEachProduct(Dialect dialect) {
        assertThat(SqlBuilder.generateLimit(dialect.database(), ":count")).isEqualTo(dialect.limit());
        assertThat(SqlBuilder.generateLimit(dialect.database(), "?")).isEqualTo(dialect.limit().replace(":count", "?"));
    }

    @ParameterizedTest
    @MethodSource("dialects")
    @DisplayName("SQB-002 the builder takes the product from the name the connection reports, and every product has a clause")
    void theBuilderResolvesTheProductFromTheConnection(Dialect dialect) throws SQLException {
        SqlBuilder builder = new SqlBuilder(ReportingDataSource.of(dialect.productName()).source());
        assertThat(builder.generateLimit(":count")).isEqualTo(dialect.limit());
        assertThat(builder.applyLimit("SELECT id FROM item ORDER BY id", ":count"))
                .isEqualTo("SELECT id FROM item ORDER BY id " + dialect.limit());
        assertThat(SqlBuilder.ofProductName(dialect.productName())).isEqualTo(dialect.database());
    }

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

    @Test
    @DisplayName("SQB-002 a product with no SQL is refused each time, no refusal is remembered as a product")
    void anUnsupportedProductIsRefusedAndNotCached() throws SQLException {
        ReportingDataSource database = ReportingDataSource.of("Apache Derby");
        SqlBuilder builder = new SqlBuilder(database.source());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> builder.generateLimit("?")).isInstanceOfSatisfying(InfrastructureException.class,
                    refused -> {
                        assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
                        assertThat(refused.args()).containsExactly("Apache Derby");
                    });
        }
        verify(database.metaData(), times(2)).getDatabaseProductName();
    }

    @Test
    @DisplayName("SQB-003 requireSame accepts the same product and refuses another one with both products named")
    void requireSameComparesTheConfiguredAndTheConnectedProduct() {
        assertThatCode(() -> SqlBuilder.requireSame("jdbc:postgresql://localhost/db", "PostgreSQL"))
                .doesNotThrowAnyException();
        assertThatCode(() -> SqlBuilder.requireSame("jdbc:mysql://localhost/db", "MySQL")).doesNotThrowAnyException();
        // a URL of one product whose connection reports another one (the product-name path: no real MySQL is needed)
        assertThatThrownBy(() -> SqlBuilder.requireSame("jdbc:mysql://localhost/db", "PostgreSQL"))
                .isInstanceOfSatisfying(InfrastructureException.class, mismatch -> {
                    assertThat(mismatch.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_MISMATCH);
                    assertThat(mismatch.args()).containsExactly("MYSQL", "POSTGRESQL");
                });
        // MariaDB and MySQL are two products: their row limits differ
        assertThatThrownBy(() -> SqlBuilder.requireSame("jdbc:mariadb://localhost/db", "MySQL"))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        mismatch -> assertThat(mismatch.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_MISMATCH));
    }

    @Test
    @DisplayName("SQB-004 a URL names its product without a connection")
    void aJdbcUrlNamesItsProduct() {
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:postgresql://localhost/db")).isEqualTo(Database.POSTGRESQL);
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:oracle:thin:@localhost:1521/db")).isEqualTo(Database.ORACLE);
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:db2://localhost/db")).isEqualTo(Database.DB2);
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:sqlserver://localhost")).isEqualTo(Database.SQLSERVER);
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:mariadb://localhost/db")).isEqualTo(Database.MARIADB);
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:mysql://localhost/db")).isEqualTo(Database.MYSQL);
        assertThat(SqlBuilder.ofJdbcUrl("jdbc:h2:mem:x")).isEqualTo(Database.H2);
    }

    @Test
    @DisplayName("SQB-004 a URL or a product name that no dialect is written for is refused, and a URL password is not shown")
    void anUnsupportedProductIsRefused() {
        assertThatThrownBy(() -> SqlBuilder.ofJdbcUrl("jdbc:derby:memory:x;create=true"))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED));
        assertThatThrownBy(() -> SqlBuilder.ofJdbcUrl("jdbc:nothing://localhost/db?user=a&password=top-secret"))
                .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
                    assertThat(refused.args().getFirst()).doesNotContain("top-secret").contains("***");
                });
        assertThatThrownBy(() -> SqlBuilder.ofProductName("Some Other Database"))
                .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);
                    assertThat(refused.args()).containsExactly("Some Other Database");
                });
        // a name that is absent is refused with a business failure, not a NullPointerException
        assertThatThrownBy(() -> SqlBuilder.ofProductName(null)).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED));
    }

    @ParameterizedTest
    @EnumSource(Database.class)
    @DisplayName("SQB-004 every product the builder knows has a row-limit clause (a new product cannot be added without one)")
    void everyProductHasAClause(Database database) {
        assertThat(SqlBuilder.generateLimit(database, "?")).contains("?");
    }

    @Test
    @DisplayName("SQB-005 applyLimit appends the row-limit clause of the resolved product after an ORDER BY statement")
    void applyLimitAppendsTheRowLimitClause() throws SQLException {
        SqlBuilder builder = new SqlBuilder(ReportingDataSource.of("PostgreSQL").source());
        assertThat(builder.applyLimit("SELECT id FROM item ORDER BY id DESC", ":row_count"))
                .isEqualTo("SELECT id FROM item ORDER BY id DESC FETCH FIRST :row_count ROWS ONLY");
    }

    @Test
    @DisplayName("SQB-006 applyLimit on a product with no SQL fails with DATABASE_PRODUCT_UNSUPPORTED")
    void applyLimitResolvesTheProduct() throws SQLException {
        SqlBuilder builder = new SqlBuilder(ReportingDataSource.of("Apache Derby").source());
        assertThatThrownBy(() -> builder.applyLimit("SELECT 1 FROM t ORDER BY 1", "?"))
                .isInstanceOf(InfrastructureException.class);
    }

    @Test
    @DisplayName("the write lock of a table: LOCK TABLE in EXCLUSIVE mode on PostgreSQL, Oracle and Db2, none on the products that have no such statement inside a transaction; the builder takes it for the product of the connection")
    void theWriteLockOfEachProduct() throws SQLException {
        for (Database database : List.of(Database.POSTGRESQL, Database.ORACLE, Database.DB2)) {
            assertThat(SqlBuilder.generateWriteLock(database, "project_version")).as(database.name())
                    .contains("LOCK TABLE project_version IN EXCLUSIVE MODE");
        }
        for (Database database : List.of(Database.SQLSERVER, Database.MARIADB, Database.MYSQL, Database.H2)) {
            assertThat(SqlBuilder.generateWriteLock(database, "project_version")).as(database.name()).isEmpty();
        }
        assertThat(new SqlBuilder(ReportingDataSource.of("PostgreSQL").source()).generateWriteLock("milestone"))
                .contains("LOCK TABLE milestone IN EXCLUSIVE MODE");
        assertThat(new SqlBuilder(ReportingDataSource.of("MySQL").source()).generateWriteLock("milestone")).isEmpty();
    }

    private static final List<String> COLUMNS = List.of("project_id", "kind_code", "next_no");
    private static final List<String> KEY = List.of("project_id", "kind_code");
    private static final List<String> UPDATED = List.of("next_no");
    private static final String PLAIN_INSERT = "INSERT INTO test_case_seq (project_id, kind_code, next_no) "
            + "VALUES (:project_id, :kind_code, :next_no)";
    private static final String MERGE_MATCH = "test_case_seq.project_id = :project_id AND test_case_seq.kind_code = :kind_code";
    private static final String MERGE_INSERT = " WHEN NOT MATCHED THEN INSERT (project_id, kind_code, next_no) "
            + "VALUES (:project_id, :kind_code, :next_no)";

    /** A product, the insert that skips a taken key and whether a duplicate-key failure of it means skipped, and its upsert. */
    private record KeyedWrite(Database database, String skip, boolean duplicateMeansSkipped, String upsert) {
    }

    static Stream<KeyedWrite> keyedWrites() {
        return Stream.of(
                new KeyedWrite(Database.POSTGRESQL, PLAIN_INSERT + " ON CONFLICT (project_id, kind_code) DO NOTHING", false,
                        PLAIN_INSERT + " ON CONFLICT (project_id, kind_code) DO UPDATE SET next_no = EXCLUDED.next_no"),
                new KeyedWrite(Database.MYSQL, PLAIN_INSERT, true,
                        PLAIN_INSERT + " AS incoming ON DUPLICATE KEY UPDATE next_no = incoming.next_no"),
                new KeyedWrite(Database.MARIADB, PLAIN_INSERT, true,
                        PLAIN_INSERT + " ON DUPLICATE KEY UPDATE next_no = VALUES(next_no)"),
                new KeyedWrite(Database.SQLSERVER,
                        "MERGE INTO test_case_seq WITH (HOLDLOCK) USING (SELECT 1 AS one) AS source ON " + MERGE_MATCH
                                + MERGE_INSERT + ";", true,
                        "MERGE INTO test_case_seq WITH (HOLDLOCK) USING (SELECT 1 AS one) AS source ON " + MERGE_MATCH
                                + " WHEN MATCHED THEN UPDATE SET next_no = :next_no" + MERGE_INSERT + ";"),
                new KeyedWrite(Database.ORACLE, PLAIN_INSERT, true,
                        "MERGE INTO test_case_seq USING DUAL ON (" + MERGE_MATCH + ") WHEN MATCHED THEN UPDATE SET "
                                + "next_no = :next_no" + MERGE_INSERT),
                new KeyedWrite(Database.DB2, PLAIN_INSERT, true,
                        "MERGE INTO test_case_seq USING SYSIBM.SYSDUMMY1 ON " + MERGE_MATCH + " WHEN MATCHED THEN UPDATE SET "
                                + "next_no = :next_no" + MERGE_INSERT),
                new KeyedWrite(Database.H2, PLAIN_INSERT, true,
                        "MERGE INTO test_case_seq USING (SELECT 1 AS one) AS source ON " + MERGE_MATCH
                                + " WHEN MATCHED THEN UPDATE SET next_no = :next_no" + MERGE_INSERT));
    }

    @ParameterizedTest
    @MethodSource("keyedWrites")
    @DisplayName("the keyed writes of each of the seven products: the insert that skips a taken key (ON CONFLICT DO NOTHING on PostgreSQL, MERGE WITH (HOLDLOCK) on SQL Server, the plain insert whose duplicate-key failure is the skip elsewhere) and the upsert, every value a named parameter")
    void theKeyedWritesOfEachProduct(KeyedWrite expected) {
        SqlBuilder.InsertUnlessKey skip = SqlBuilder.generateInsertUnlessKey(expected.database(), "test_case_seq", COLUMNS, KEY);

        assertThat(skip.sql()).isEqualTo(expected.skip());
        assertThat(skip.duplicateMeansSkipped()).isEqualTo(expected.duplicateMeansSkipped());
        assertThat(SqlBuilder.generateUpsert(expected.database(), "test_case_seq", COLUMNS, KEY, UPDATED))
                .isEqualTo(expected.upsert());
    }

    @Test
    @DisplayName("every product has a keyed write and the builder takes it for the product of the connection")
    void theKeyedWritesFollowTheConnection() throws SQLException {
        assertThat(keyedWrites().map(KeyedWrite::database)).containsExactlyInAnyOrder(Database.values());
        assertThat(new SqlBuilder(ReportingDataSource.of("PostgreSQL").source()).generateInsertUnlessKey("test_case_seq", COLUMNS, KEY)
                .sql()).endsWith("ON CONFLICT (project_id, kind_code) DO NOTHING");
        assertThat(new SqlBuilder(ReportingDataSource.of("MySQL").source()).generateUpsert("test_case_seq", COLUMNS, KEY, UPDATED))
                .endsWith("ON DUPLICATE KEY UPDATE next_no = incoming.next_no");
    }

    @Test
    @DisplayName("the outcome of the insert unless the key is taken: one affected row is an insert and none a skip; a duplicate-key failure is a skip only where the product says so, on PostgreSQL it is not caught")
    void theOutcomeOfTheSkipIsReadByProduct() {
        SqlBuilder.InsertUnlessKey postgres = SqlBuilder.generateInsertUnlessKey(Database.POSTGRESQL, "test_case_seq", COLUMNS,
                KEY);
        SqlBuilder.InsertUnlessKey oracle = SqlBuilder.generateInsertUnlessKey(Database.ORACLE, "test_case_seq", COLUMNS, KEY);
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
        when(jdbc.sql(anyString())).thenReturn(statement);
        UnaryOperator<JdbcClient.StatementSpec> bound = spec -> spec.param("next_no", 1L);
        when(statement.param("next_no", 1L)).thenReturn(statement);

        when(statement.update()).thenReturn(1, 0);
        assertThat(postgres.insert(jdbc, bound)).isTrue();
        assertThat(postgres.insert(jdbc, bound)).isFalse();
        when(statement.update()).thenReturn(1).thenThrow(new DuplicateKeyException("taken"));
        assertThat(oracle.insert(jdbc, bound)).isTrue();
        assertThat(oracle.insert(jdbc, bound)).isFalse();
        doThrow(new DuplicateKeyException("not expected on PostgreSQL")).when(statement).update();
        assertThatThrownBy(() -> postgres.insert(jdbc, bound)).isInstanceOf(DuplicateKeyException.class);
        verify(jdbc, times(3)).sql(postgres.sql());
        verify(jdbc, times(2)).sql(oracle.sql());
        verify(statement, times(5)).param("next_no", 1L);
    }

    /** Names a keyed write refuses: the upsert always, the insert unless the key is taken too where {@code skipRefused}. */
    private record Refused(String why, String table, List<String> columns, List<String> key, List<String> updated,
            boolean skipRefused) {
        @Override
        public @NonNull String toString() {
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

    @ParameterizedTest
    @MethodSource("refusedNames")
    @DisplayName("a keyed write is refused before any text is made for a name that is not a lowercase identifier, a column given twice, a key that is empty or not a part of the columns, and updated columns that are empty, unknown or a part of the key")
    void theNamesOfAKeyedWriteAreChecked(Refused refused) {
        for (Database database : Database.values()) {
            assertThatThrownBy(() -> SqlBuilder.generateUpsert(database, refused.table(), refused.columns(), refused.key(),
                    refused.updated())).as(database.name()).isInstanceOf(IllegalArgumentException.class);
            if (refused.skipRefused()) {
                assertThatThrownBy(() -> SqlBuilder.generateInsertUnlessKey(database, refused.table(), refused.columns(),
                        refused.key())).as(database.name()).isInstanceOf(IllegalArgumentException.class);
            } else {
                assertThatCode(() -> SqlBuilder.generateInsertUnlessKey(database, refused.table(), refused.columns(),
                        refused.key())).as(database.name() + ": the insert has no updated columns").doesNotThrowAnyException();
            }
        }
    }
}
