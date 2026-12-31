// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The grant template read as the one list of the tables of the application account: what the grant step applies is what the
 * start check reads. Then the start check of a configured schema that the account of the connection may not use.
 */
@VeridgerKind("UNIT")
class GrantTemplateTablesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6528")
    @Test
    @DisplayName("FUP-33: the tables of the packaged template are those its statements grant, each once, in the order of the template; "
            + "the text for an account replaces the placeholder and nothing else")
    void thePackagedTemplateListsItsTables() {
        GrantTemplate packaged = GrantTemplate.packaged();
        assertThat(packaged.tables()).doesNotHaveDuplicates().startsWith("project", "milestone")
                .endsWith("schema_history").contains("adr", "verification_waiver");
        assertThat(packaged.textFor("app_account")).contains("GRANT SELECT ON schema_history TO app_account;")
                .doesNotContain(GrantTemplate.PLACEHOLDER);

        GrantTemplate twice = GrantTemplate.of("""
                -- a comment; with a semicolon and ${dml_account}
                GRANT SELECT ON b_table TO ${dml_account};
                GRANT SELECT, INSERT ON a_table TO ${dml_account};

                GRANT DELETE ON b_table TO ${dml_account};
                """);
        assertThat(twice.tables()).containsExactly("b_table", "a_table");
        assertThat(twice.tables()).isUnmodifiable();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7584")
    @Test
    @DisplayName("a grant of MAINTAIN is a plain grant of the template, alone or with the other rights; a right the template has no use "
            + "for is not")
    void maintainIsAPlainGrant() {
        assertThat(GrantTemplate.of("""
                GRANT SELECT, INSERT, UPDATE, MAINTAIN ON a_table TO ${dml_account};
                GRANT MAINTAIN ON b_table TO ${dml_account};
                """).tables()).containsExactly("a_table", "b_table");
        for (String right : List.of("TRUNCATE", "REFERENCES", "TRIGGER", "SELECT, TRUNCATE")) {
            String text = "GRANT " + right + " ON a_table TO ${dml_account};";
            assertThatThrownBy(() -> GrantTemplate.of(text)).as(text).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(GrantTemplate.LOCATION);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6529")
    @Test
    @DisplayName("FUP-33: a template statement that is no plain grant to the placeholder account, or a template that grants nothing, is "
            + "refused when it is read, so no table can be skipped; a template that cannot be read is an I/O failure naming it")
    void aStatementThatIsNoPlainGrantIsRefused() {
        for (String text : List.of("GRANT SELECT ON a_table TO ${dml_account};\nCREATE TABLE b_table (id INT);",
                "GRANT SELECT ON a_table TO someone;", "GRANT ALL ON a_table TO ${dml_account};",
                "GRANT SELECT ON ledger.a_table TO ${dml_account};", "-- only a comment\n", "")) {
            assertThatThrownBy(() -> GrantTemplate.of(text)).as(text).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(GrantTemplate.LOCATION);
        }
        assertThatThrownBy(() -> GrantTemplate.read(new ClassPathResource("db-templates/no-such-template.sql")))
                .isInstanceOf(UncheckedIOException.class).hasMessageContaining(GrantTemplate.LOCATION);
    }

    /** A history that is up to date, in the schema {@code schema} as the account {@link #ACCOUNT}, where {@code exists} schemas are. */
    private static final class Session extends SchemaHistoryRepository {

        private static final String ACCOUNT = "app";

        private final @Nullable String schema;
        private final Set<String> exists;
        private final List<String> asked = new ArrayList<>();

        Session(@Nullable String schema, Set<String> exists) {
            super(mock(JdbcClient.class), mock(DataSource.class));
            this.schema = schema;
            this.exists = exists;
        }

        @Override
        public SchemaHistoryRepository.Session session() {
            asked.add("session");
            return new SchemaHistoryRepository.Session(ACCOUNT, schema);
        }

        @Override
        public boolean schemaExists(String name) {
            asked.add("schemaExists " + name);
            return exists.contains(name);
        }

        @Override
        public boolean tableExists() {
            asked.add("tableExists");
            return true;
        }

        @Override
        public List<Row> rows() {
            return List.of();
        }

        @Override
        public boolean defaultCollationIsInexact() {
            return false;
        }

        @Override
        public List<String> nondeterministicColumns() {
            return List.of();
        }

        @Override
        public Set<String> tableNames() {
            return Set.of();
        }

        @Override
        public void probeRead(String table) {
            // every table may be read
        }
    }

    private static SchemaVerifier verifier(Path directory, Session history) {
        return new SchemaVerifier(history, new PathMatchingResourcePatternResolver(),
                new SchemaProperties(directory.toUri().toString(), true, "ledger"), GrantTemplate.packaged());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6530")
    @Test
    @DisplayName("FUP-31: with a configured schema the connection must be in it: in it (in any letter case) the check goes on; in no "
            + "schema or another one while the schema is there it is SCHEMA_NOT_USABLE naming the account and the schema, before the "
            + "history is looked for; with the schema missing it is SCHEMA_HISTORY_MISSING; without a configured schema the connection is "
            + "not asked")
    void aConfiguredSchemaMustBeTheSchemaOfTheConnection(@TempDir Path directory) {
        Session inIt = new Session("LEDGER", Set.of("ledger"));
        verifier(directory, inIt).verify();
        assertThat(inIt.asked).containsExactly("session", "tableExists");

        for (@Nullable String current : new @Nullable String[] {null, "public"}) {
            Session refused = new Session(current, Set.of("ledger"));
            InfrastructureException notUsable = catchThrowableOfType(InfrastructureException.class,
                    verifier(directory, refused)::verify);
            assertThat(notUsable.code()).as(current).isEqualTo(InfrastructureCode.SCHEMA_NOT_USABLE);
            assertThat(notUsable.args()).containsExactly(Session.ACCOUNT, "ledger");
            assertThat(refused.asked).containsExactly("session", "schemaExists ledger");
        }

        Session missing = new Session(null, Set.of());
        InfrastructureException none = catchThrowableOfType(InfrastructureException.class,
                verifier(directory, missing)::verify);
        assertThat(none.code()).isEqualTo(InfrastructureCode.SCHEMA_HISTORY_MISSING);
    }
}
