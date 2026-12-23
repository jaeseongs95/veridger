// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SqlScriptSplitter;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The reader that splits the schema file of the owner key (edition 12.0.0) into the statements that
 * the migration runs and the import of an older ledger runs again. It is no wider than the constructs of the files (comments,
 * strings, quoted names) and every one of them is held here.
 */
@VeridgerKind("UNIT")
class SqlScriptSplitterTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6509")
    @Test
    @DisplayName("splitter: statements end at the semicolon, in the order of the script, with the white space inside a "
            + "statement kept and none around it; the last statement needs no semicolon, and empty pieces are no statements")
    void statementsEndAtTheSemicolon() {
        assertThat(SqlScriptSplitter.split("UPDATE t\n    SET a = 1\n  WHERE b IS NULL;\n\nDELETE FROM u ;;  ; SELECT 1"))
                .containsExactly("UPDATE t\n    SET a = 1\n  WHERE b IS NULL", "DELETE FROM u", "SELECT 1");
        assertThat(SqlScriptSplitter.split("")).isEmpty();
        assertThat(SqlScriptSplitter.split(" \n ; ;\n")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6510")
    @Test
    @DisplayName("splitter: a comment is dropped with the semicolons in it, a whole-line one and one after a statement, and a "
            + "script of comments only has no statement")
    void aLineCommentHidesItsSemicolons() {
        assertThat(SqlScriptSplitter.split("-- a; b\nSELECT 1; -- c; d\n-- e;\nSELECT 2 -- f; g\n;"))
                .containsExactly("SELECT 1", "SELECT 2");
        assertThat(SqlScriptSplitter.split("-- only; a comment")).isEmpty();
        assertThat(SqlScriptSplitter.split("SELECT 1 -- no newline at the end; of the script")).containsExactly("SELECT 1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6511")
    @Test
    @DisplayName("splitter: a block comment is dropped with the semicolons in it and leaves a space where it was; it does not nest")
    void aBlockCommentHidesItsSemicolons() {
        assertThat(SqlScriptSplitter.split("/* only; */ SELECT 1; SELECT 1/* ; */+1;\n/* a;\n b; */ SELECT 3"))
                .containsExactly("SELECT 1", "SELECT 1 +1", "SELECT 3");
        // the first closing mark ends the comment: what follows is text, here a statement of its own
        assertThat(SqlScriptSplitter.split("/* a /* b */ SELECT 1; */ SELECT 2")).containsExactly("SELECT 1", "*/ SELECT 2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6512")
    @Test
    @DisplayName("splitter: a semicolon, two hyphens or a comment mark inside a string or a quoted name is text, and a doubled "
            + "quote does not end the string")
    void quotedTextIsKept() {
        assertThat(SqlScriptSplitter.split("SELECT 'a;b''c;' || 'd'; SELECT 2")).containsExactly("SELECT 'a;b''c;' || 'd'", "SELECT 2");
        assertThat(SqlScriptSplitter.split("SELECT '-- not; a comment', '/* nor; this */'; SELECT 2"))
                .containsExactly("SELECT '-- not; a comment', '/* nor; this */'", "SELECT 2");
        assertThat(SqlScriptSplitter.split("SELECT \"a;b\"\"c\" FROM t; SELECT 'it''s'")).containsExactly("SELECT \"a;b\"\"c\" FROM t",
                "SELECT 'it''s'");
        assertThat(SqlScriptSplitter.split("SELECT '''';")).containsExactly("SELECT ''''");
        // a letter, a doubled quote and the closing quote make a closed string, so the semicolon after it ends the statement
        assertThat(SqlScriptSplitter.split("SELECT 'a'''; SELECT 2")).containsExactly("SELECT 'a'''", "SELECT 2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6513")
    @Test
    @DisplayName("splitter: a string, a quoted name or a block comment that is not closed is refused with the line where it "
            + "opens, never read to the end of the script as one statement")
    void anUnclosedConstructIsRefused() {
        for (String script : List.of("SELECT 1;\nSELECT 'open; SELECT 2;", "SELECT 1;\nSELECT \"open; SELECT 2;",
                "SELECT 1;\nSELECT 2 /* open; SELECT 3;", "SELECT 1;\nSELECT 'a''")) {
            assertThatThrownBy(() -> SqlScriptSplitter.split(script)).as(script)
                    .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                        assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_FILES_UNREADABLE);
                        assertThat(e.args()).singleElement().asString().contains("at line 2");
                    });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6514")
    @Test
    @DisplayName("splitter: the schema file of the owner key reads as one ALTER, the fill statements and one CREATE INDEX, "
            + "although its comments hold semicolons")
    void theOwnerKeyFileHasOneStatementForEachOfItsStatements() throws IOException {
        String text = new ClassPathResource("db/V28__history_owner_key.sql").getContentAsString(StandardCharsets.UTF_8);
        // a comment of the file has a semicolon, as the case needs: the reader must not cut a statement there
        assertThat(Pattern.compile("(?m)^--.*;").matcher(text).find()).isTrue();

        List<String> statements = SqlScriptSplitter.split(text);

        long lines = Pattern.compile("(?m)^(ALTER|UPDATE|CREATE) ").matcher(text).results().count();
        assertThat(statements).hasSize((int) lines).hasSizeGreaterThan(3);
        assertThat(statements.getFirst()).startsWith("ALTER TABLE history ADD COLUMN owner_key");
        assertThat(statements.getLast()).startsWith("CREATE INDEX ix_history_owner");
        assertThat(statements.subList(1, statements.size() - 1)).allSatisfy(s -> assertThat(s).startsWith("UPDATE history SET owner_key = "));
    }
}
