// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.Patch;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/**
 * REPO-031, REPO-032 and REPO-033. REPO-037 (the statements are understood by a second DBMS) needs a second DBMS and nothing
 * in the repository runs it.
 */
@VeridgerKind("INT")
@DatabaseTest
class PortabilityAndTextTest {

    private LedgerTestContext ctx;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1108")
    @Test
    @DisplayName("REPO-031: long Korean issue texts are stored and read back without loss")
    void longIssueTextsAreExact() {
        Project project = new Seed(ctx).project();
        IssueFields fields = IssueFields.of(Patch.set(project.id().value()), Patch.set("한".repeat(300)), Patch.set("PROCESS"),
                Patch.set("P1"), Patch.set("글".repeat(4000)), Patch.set("말".repeat(4000)), Patch.absent());
        Issue saved = LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(IssueRepository.class).save(
                Issue.open(IssueId.of(project.code(), 1), fields, LedgerTestContext.START))));
        assertThat(ctx.bean(IssueRepository.class).findById(saved.id())).hasValue(saved);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1107")
    @Test
    @DisplayName("REPO-031: long Korean case texts are stored and read back without loss")
    void longCaseTextsAreExact() {
        Seed seed = new Seed(ctx);
        Issue issue = seed.issue(seed.project(), 1, "case host", LedgerTestContext.START);
        IssueCase observed = ctx.tx(() -> ctx.bean(IssueCaseRepository.class).insert(IssueCase.observe(
                ctx.bean(IdAllocator.class).next(Counter.ISSUE_CASE), issue.id(), "한".repeat(4000),
                "글".repeat(2000), "말".repeat(2000), null, Seed.ALICE, LedgerTestContext.START)));
        assertThat(ctx.bean(IssueCaseRepository.class).findById(observed.id())).hasValue(observed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0135")
    @Test
    @DisplayName("REPO-033: no text column of any table holds an empty string")
    void noColumnHoldsAnEmptyString() {
        Seed seed = new Seed(ctx);
        seed.issue(seed.project(), 1, "scan host", LedgerTestContext.START);
        JdbcClient jdbc = TestSql.client(ctx.pool());
        Set<String> textColumns = jdbc.sql("SELECT LOWER(table_name) || '.' || LOWER(column_name) FROM "
                + "information_schema.columns WHERE LOWER(data_type) IN ('character varying', 'text', "
                + "'character large object', 'clob', 'varchar') AND table_schema = CURRENT_SCHEMA")
                .query((rs, _) -> rs.getString(1)).set();
        assertThat(textColumns).contains("issue.title", "issue.symptom", "spec.title", "history.reason");
        String emptyList = ctx.tx(() -> {
            jdbc.sql("""
                    DO $$
                    DECLARE
                      rec RECORD;
                      found_empty BOOLEAN;
                      result TEXT := '';
                    BEGIN
                      FOR rec IN
                        SELECT table_schema, table_name, column_name
                        FROM information_schema.columns
                        WHERE LOWER(data_type) IN ('character varying', 'text',
                          'character large object', 'clob', 'varchar')
                          AND table_schema = CURRENT_SCHEMA
                      LOOP
                        EXECUTE format('SELECT EXISTS (SELECT 1 FROM %I.%I WHERE %I = %L)',
                          rec.table_schema, rec.table_name, rec.column_name, '')
                        INTO found_empty;
                        IF found_empty THEN
                          result := CASE WHEN result = '' THEN '' ELSE result || ',' END
                            || LOWER(rec.table_name) || '.' || LOWER(rec.column_name);
                        END IF;
                      END LOOP;
                      PERFORM set_config('ledger.empty_text_columns', result, true);
                    END
                    $$
                    """).update();
            return jdbc.sql("SELECT COALESCE(current_setting('ledger.empty_text_columns', true), '')")
                    .query(String.class).single();
        });
        Set<String> emptyOnes = emptyList.isEmpty() ? Set.of() : Set.of(emptyList.split(","));
        assertThat(emptyOnes).isEmpty();
    }
}
