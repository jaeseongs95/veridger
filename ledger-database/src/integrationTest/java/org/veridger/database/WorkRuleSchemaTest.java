// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.sql.SQLException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.WorkRuleFill;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;

/** The foreign key of the work-rule drafts: a draft names a rule of its own set only. */
@VeridgerKind("INT")
@DatabaseTest
@ExtendWith(LedgerDatabaseExtension.class)
class WorkRuleSchemaTest {

    private static String sqlState(Throwable e) {
        return ((SQLException) NestedExceptionUtils.getMostSpecificCause(e)).getSQLState();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9832")
    @Test
    @DisplayName("A draft that changes a rule of another set is refused by the foreign key")
    void aDraftOfARuleOfAnotherSetIsRefused(LedgerTestContext ctx) {
        JdbcClient jdbc = JdbcClient.create(ctx.pool());
        Seed seed = new Seed(ctx);
        Project p1 = seed.project();
        Project p2 = seed.project();
        for (String sql : WorkRuleFill.statements()) {
            jdbc.sql(sql).update();
        }
        String rule1 = p1.code().value() + "-R-0001";
        jdbc.sql("INSERT INTO work_rule (rule_id, set_code, ver_no, state, version) VALUES (:id, :set, 1, 'ACTIVE', 0)")
                .param("id", rule1).param("set", p1.code().value()).update();

        // Cross-set CHANGE draft must fail composite FK (ref_rule_id, set_code) -> work_rule(rule_id, set_code)
        Throwable crossSet = catchThrowable(() -> jdbc.sql(
                "INSERT INTO work_rule_draft (rule_id, set_code, ref_rule_id, action, level, role, kind_code, "
                        + "sort_order, title, body, phases, version) VALUES (:id, :set, :ref, 'CHANGE', 'MUST', "
                        + "'ALL', 'PROCESS', 1, 'T', 'B', 'GENERAL', 0)")
                .param("id", rule1).param("set", p2.code().value()).param("ref", rule1).update());
        assertThat(crossSet).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(sqlState(crossSet)).startsWith("23");
    }
}
