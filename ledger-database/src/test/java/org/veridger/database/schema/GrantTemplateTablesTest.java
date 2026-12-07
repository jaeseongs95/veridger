// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * The grant template read as the one list of the tables of the application account (what the grant step applies is what the
 * start check reads).
 */
class GrantTemplateTablesTest {

    @Test
    @DisplayName("FUP-33: the tables of the packaged template are those its statements grant, each once, in the order of the template; the text for an account replaces the placeholder and nothing else")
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

    @Test
    @DisplayName("FUP-33: a template statement that is no plain grant to the placeholder account, or a template that grants nothing, is refused when it is read, so no table can be skipped; a template that cannot be read is an I/O failure naming it")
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
}
