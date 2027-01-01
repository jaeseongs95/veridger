// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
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
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.support.SchemaCopy;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.StoredRows;

/**
 * INS-007 to INS-010: the grant template of the application account read as text (GRANT statements and nothing else, every table
 * in the current schema, never the right to change the history), the account name (the one value that enters the SQL) and
 * the application of the template through {@link GrantApplier} on the application account of the tests
 * ({@code ledger.test.app-user}) in a schema of its own. That the account runs every path of the applications and cannot
 * change the history is {@code DmlAccountTest}.
 */
@VeridgerKind("INT")
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class GrantTemplateTest {

    private static final Pattern STATEMENT = Pattern.compile(
            "GRANT ((?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN)(?:, (?:SELECT|INSERT|UPDATE|DELETE|MAINTAIN))*) ON ([a-z_]+) "
                    + "TO \\$\\{dml_account}");

    private static String template() {
        try {
            return new ClassPathResource(GrantTemplate.LOCATION, GrantTemplateTest.class.getClassLoader())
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
    static Map<String, Set<String>> rights() {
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
    @DisplayName("INS-007 the template holds only GRANT statements of SELECT, INSERT, UPDATE, DELETE and MAINTAIN on tables to the "
            + "placeholder account")
    void ins007_theTemplateHoldsOnlyPlainGrants() {
        assertThat(statements()).isNotEmpty().allSatisfy(
                statement -> assertThat(STATEMENT.matcher(statement).matches()).as(statement).isTrue());
        // ${dml_account} is the only placeholder
        assertThat(template().replace("${dml_account}", "")).doesNotContain("${");
        assertThat(template().toUpperCase(Locale.ROOT)).doesNotContain("PUBLIC", "GRANT OPTION", "TRUNCATE", "REFERENCES",
                "TRIGGER", "ALL PRIVILEGES");
    }

    /** What the application account may do on each table, by its rights. A migration that adds a table adds it here too. */
    private static final Map<Set<String>, Set<String>> TABLES_BY_RIGHTS = Map.ofEntries(
            // written by the owner account only
            Map.entry(Set.of("SELECT"),
                    Set.of("schema_history")),
            // written once: a record is never changed nor removed
            Map.entry(Set.of("SELECT", "INSERT"),
                    Set.of("attachment", "attachment_file", "attachment_location", "attachment_storage", "code_namespace",
                    "driver_audit_key", "history", "history_milestone", "issue_case", "owner_audit", "owner_passkey",
                    "owner_passkey_revocation", "owner_passkey_user", "project_rules_rev", "project_rules_rev_set",
                    "review_guidelines", "test_case_alias", "test_completion_waiver", "test_waiver_milestone", "test_run_coverage",
                            "test_run_shard", "verification", "verification_evidence",
                    "verification_item", "verification_retraction", "verification_target", "verification_waiver",
                    "work_rule_ack", "work_rule_rev", "work_rule_rev_item", "work_rule_ver", "work_rule_ver_phase",
                    "work_rule_waiver")),
            // a fixed set of rows, made by the migration
            Map.entry(Set.of("SELECT", "UPDATE"),
                    Set.of("admin_session_policy", "code_revision", "default_project", "id_counter", "oauth_setting",
                    "oauth_token_policy", "upload_quota_gate", "work_rule_lock")),
            // changed, never removed
            Map.entry(Set.of("SELECT", "INSERT", "UPDATE"),
                    Set.of("adr", "common_code", "deliverable", "host_key", "issue", "ledger_session", "milestone",
                    "oauth_key_request", "oauth_signing_key", "owner_passkey_code",
                    "owner_passkey_counter", "project", "project_attr_def", "project_rules_head", "request_receipt",
                    "purpose", "session_grant", "session_key", "session_token", "spec", "task", "test_case", "test_case_seq",
                    "test_ci_token", "test_ingest", "test_ms_summary", "test_oidc_trust", "test_result", "test_run",
                    "test_tag", "work_rule", "work_rule_proposal", "work_rule_set")),
            // links and parts: replaced, never changed
            Map.entry(Set.of("SELECT", "INSERT", "DELETE"),
                    Set.of("adr_link", "grant_preset_scope", "issue_relation", "issue_rule_link", "issue_spec",
                    "issue_task", "milestone_item", "project_attr", "spec_task", "test_case_tag",
                    "test_ingest_file", "test_oidc_jti", "test_result_part", "test_scope_member",
                    "test_item_drop", "test_item_demand")),
            // working state and what the retention removes; the drops and requests of a case move to its new number
            Map.entry(Set.of("SELECT", "INSERT", "UPDATE", "DELETE"),
                    Set.of("admin_session_family", "admin_session_token", "grant_preset", "oauth_auth_code", "oauth_client",
                    "oauth_pending_consent", "oauth_refresh_token", "oauth_token_family", "test_case_milestone",
                    "test_case_state", "test_case_test", "test_ci_exchange", "test_job", "test_link", "upload_staging", "work_rule_draft",
                    "work_rule_set_project", "test_scope_drop", "test_case_demand")));

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0289")
    @Test
    @DisplayName("INS-008 every table in the current schema is granted by the template with the rights that it is designed for, it names "
            + "no other table, and MAINTAIN is given only on the tables whose statistics a large sync refreshes")
    void ins008_everyTableIsConsciouslyGranted() {
        Map<String, Set<String>> rights = rights();
        assertThat(rights.keySet()).containsExactlyInAnyOrderElementsOf(SchemaCatalogTest.TABLES);
        assertThat(rights.entrySet().stream().filter(right -> right.getValue().contains("MAINTAIN")).map(Map.Entry::getKey))
                .containsExactlyInAnyOrder("test_case", "test_case_milestone", "test_case_state");

        rights.values().forEach(right -> right.remove("MAINTAIN"));
        assertThat(rights.entrySet().stream().collect(Collectors.groupingBy(Map.Entry::getValue,
                Collectors.mapping(Map.Entry::getKey, Collectors.toSet())))).isEqualTo(TABLES_BY_RIGHTS);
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
        GrantApplier applier = applierWithoutTransactions(untouched);
        assertThatThrownBy(() -> applier.apply(name)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(name.isEmpty() ? "\0" : name);
    }

    /**
     * The applier as a container assembles it, without the transaction proxy: a refusal comes before any statement, and the
     * proxy would ask the data source for a connection first.
     */
    private static GrantApplier applierWithoutTransactions(DataSource dataSource) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> dataSource);
            context.registerBean(JdbcClient.class, () -> JdbcClient.create(dataSource));
            context.registerBean(GrantTemplate.class, GrantTemplate::packaged);
            context.register(SchemaPlacementRepository.class, GrantApplier.class);
            context.refresh();
            return context.getBean(GrantApplier.class);
        }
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
    @DisplayName("the words that name no account but a group of them (PUBLIC, CURRENT_USER, SESSION_USER, CURRENT_ROLE, in any case) are "
            + "not account names: a GRANT ... TO public would give every role the DML rights; refused before any statement runs")
    void aReservedGranteeIsNotAnAccountName(String name) {
        assertThat(GrantApplier.isAccountName(name)).isFalse();
        DataSource untouched = untouchedDataSource();
        GrantApplier applier = applierWithoutTransactions(untouched);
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
    @DisplayName("INS-010 an account that does not exist is an InfrastructureException SCHEMA_GRANT_FAILED with its cause and no SQL in it")
    void ins010_anAccountThatDoesNotExistIsRefused() {
        try (SchemaCopy schema = SchemaCopy.latest()) {
            GrantApplier applier = TestSchemaServices.grants(schema.dataSource());

            assertThatThrownBy(() -> applier.apply("NO_SUCH_ACCOUNT"))
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_GRANT_FAILED);
                        assertThat(e.args()).as("no SQL and no account in the failure").isEmpty();
                    }).hasCauseInstanceOf(org.springframework.dao.DataAccessException.class);
        }
    }
}
