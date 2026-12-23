// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.database.schema.SchemaProperties;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * INS-007 to INS-010: the grant template of the application account read as text (GRANT statements and nothing else, every table
 * in the current schema, never the right to change the history), the account name (the one value that enters the SQL) and
 * the application of the template through {@link GrantApplier} on the application account of the tests
 * ({@code ledger.test.app-user}) in a schema of its own. That the account runs every path of the applications and cannot
 * change the history is {@code DmlAccountTest}.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class GrantTemplateTest {

    private static final Pattern STATEMENT = Pattern.compile(
            "GRANT ((?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN)(?:, (?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN))*) ON ([a-z_]+) "
                    + "TO \\$\\{dml_account}");

    private static String template() {
        try {
            return new ClassPathResource(GrantApplier.TEMPLATE, GrantTemplateTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The statements of the template without its comment lines, one string each. */
    private static List<String> statements() {
        List<String> kept = new ArrayList<>();
        for (String line : template().split("\\R")) {
            if (!line.strip().startsWith("--")) {
                kept.add(line);
            }
        }
        List<String> statements = new ArrayList<>();
        for (String statement : String.join("\n", kept).split(";")) {
            if (!statement.isBlank()) {
                statements.add(statement.strip());
            }
        }
        return statements;
    }

    /** The rights the template gives, per table. */
    private static Map<String, Set<String>> rights() {
        Map<String, Set<String>> rights = new LinkedHashMap<>();
        for (String statement : statements()) {
            Matcher matcher = STATEMENT.matcher(statement);
            assertThat(matcher.matches()).as(statement).isTrue();
            rights.computeIfAbsent(matcher.group(2), _ -> new TreeSet<>())
                    .addAll(Arrays.asList(matcher.group(1).split(", ")));
        }
        return rights;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0290")
    @Test
    @DisplayName("INS-007 the template holds only GRANT statements of SELECT, INSERT, UPDATE, DELETE and MAINTAIN on tables to the placeholder account")
    void ins007_theTemplateHoldsOnlyPlainGrants() {
        assertThat(statements()).isNotEmpty().allSatisfy(
                statement -> assertThat(STATEMENT.matcher(statement).matches()).as(statement).isTrue());
        // ${dml_account} is the only placeholder
        assertThat(template().replace("${dml_account}", "")).doesNotContain("${");
        assertThat(template().toUpperCase(Locale.ROOT)).doesNotContain("PUBLIC", "GRANT OPTION", "TRUNCATE", "REFERENCES",
                "TRIGGER", "ALL PRIVILEGES");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0289")
    @Test
    @DisplayName("INS-008 every table in the current schema is granted by the template, it names no other table, nobody can update or delete the history, and MAINTAIN is given only on the tables whose statistics a large sync refreshes")
    void ins008_everyTableIsConsciouslyGranted() {
        Map<String, Set<String>> rights = rights();

        assertThat(rights.keySet()).containsExactlyInAnyOrderElementsOf(SchemaCatalogTest.TABLES);
        assertThat(rights.get("history")).doesNotContain("UPDATE", "DELETE");
        assertThat(rights.get("schema_history")).containsExactly("SELECT");
        assertThat(rights.entrySet().stream().filter(right -> right.getValue().contains("MAINTAIN")).map(Map.Entry::getKey))
                .containsExactlyInAnyOrder("test_case", "test_case_milestone", "test_case_state");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0288")
    @ParameterizedTest
    @ValueSource(strings = { "", "a'b", "a b", "a;b", "a-b", "a.b", "1abc", "a\"b", "a\nb", "ünicode",
            "abcdefghijklmnopqrstuvwxyz01234" })
    @DisplayName("INS-009 a text that is not a plain account name is refused before any statement runs")
    void ins009_anInvalidAccountNameIsRefused(String name) {
        assertThat(GrantApplier.isAccountName(name)).isFalse();
        // the data source is never touched: a refusal comes before the template is read
        DataSource untouched = untouchedDataSource();
        GrantApplier applier = new GrantApplier(untouched, new SchemaPlacementRepository(JdbcClient.create(untouched)));
        assertThatThrownBy(() -> applier.apply(name)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(name.isEmpty() ? "\0" : name);
    }

    /** A data source that fails the test on every use: what a refusal before any statement must leave alone. */
    private static DataSource untouchedDataSource() {
        return (DataSource) Proxy.newProxyInstance(GrantTemplateTest.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (_, method, _) -> {
                    throw new AssertionError("the data source was used: " + method.getName());
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0292")
    @ParameterizedTest
    @ValueSource(strings = { "public", "PUBLIC", "Public", "current_user", "CURRENT_USER", "Session_User", "session_user",
            "current_role", "CURRENT_ROLE" })
    @DisplayName("the words that name no account but a group of them (PUBLIC, CURRENT_USER, SESSION_USER, CURRENT_ROLE, in any case) are not account names: a GRANT ... TO public would give every role the DML rights; refused before any statement runs")
    void aReservedGranteeIsNotAnAccountName(String name) {
        assertThat(GrantApplier.isAccountName(name)).isFalse();
        DataSource untouched = untouchedDataSource();
        GrantApplier applier = new GrantApplier(untouched, new SchemaPlacementRepository(JdbcClient.create(untouched)));
        assertThatThrownBy(() -> applier.apply(name)).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0294")
    @ParameterizedTest
    @ValueSource(strings = { "publicity", "public_app", "current_users", "my_public", "session_user_x" })
    @DisplayName("a name that only contains such a word is still an account name")
    void aNameContainingTheWordIsAnAccountName(String name) {
        assertThat(GrantApplier.isAccountName(name)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0291")
    @ParameterizedTest
    @ValueSource(strings = { "a", "APP_ACCOUNT", "ledger_app", "A1_b2", "abcdefghijklmnopqrstuvwxyz0123" })
    @DisplayName("INS-009 a plain identifier is an account name")
    void ins009_aPlainIdentifierIsAnAccountName(String name) {
        assertThat(GrantApplier.isAccountName(name)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0287")
    @Test
    @DisplayName("INS-009 a missing name is not an account name")
    void ins009_nullIsNotAnAccountName() {
        assertThat(GrantApplier.isAccountName(null)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0293")
    @Test
    @DisplayName("INS-010 applying the template a second time changes nothing; an account that does not exist is an InfrastructureException SCHEMA_GRANT_FAILED with its cause and no SQL in it")
    void ins010_theGrantsCanBeAppliedAgain(Databases databases) throws SQLException {
        // the owner account cannot create a login: the account is the application account of the tests, and everything it
        // may do exists only in the schema of this test (it goes with the drop of the schema)
        TestDatabase database = databases.database();
        TestSchema schema = databases.newSchema();
        SchemaProperties named = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                schema.name());
        TestSchemaServices.migrator(schema.dataSource(), named, Clock.systemUTC()).migrate();
        String account = database.settings().appUser();
        schema.allowUsage(account);
        GrantApplier applier = TestSchemaServices.grants(schema.dataSource());

        applier.apply(account);
        applier.apply(account);

        DataSource app = TestDatabase.scoped(database.appPool(), schema.name());
        try (Connection c = app.getConnection(); Statement s = c.createStatement()) {
            s.execute("SELECT COUNT(*) FROM issue");
        }
        assertThatThrownBy(() -> applier.apply("NO_SUCH_ACCOUNT"))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_GRANT_FAILED);
                    assertThat(e.args()).as("no SQL and no account in the failure").isEmpty();
                }).hasCauseInstanceOf(org.springframework.dao.DataAccessException.class);
    }
}
