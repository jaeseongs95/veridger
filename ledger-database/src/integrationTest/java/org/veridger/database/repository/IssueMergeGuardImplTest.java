// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.IssueId;

/** The row locks that a merge, a verification and a return take on an issue, each only while the issue is in a state that allows the step. */
@VeridgerKind("INT")
@DatabaseTest
class IssueMergeGuardImplTest {

    private LedgerTestContext ctx;
    private IssueMergeGuardImpl guard;
    private JdbcClient jdbc;
    private Map<String, IssueId> issues;

    /** One issue in each state that the guards tell apart: open, resolved, verified and merged (into the open one). */
    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        jdbc = ctx.bean(JdbcClient.class);
        guard = new IssueMergeGuardImpl(jdbc);
        Seed seed = new Seed(ctx);
        Project project = seed.project();
        issues = new LinkedHashMap<>();
        long number = 1;
        for (String status : List.of("OPEN", "RESOLVED", "VERIFIED", "MERGED")) {
            issues.put(status, seed.issue(project, number++, "an issue " + status, LedgerTestContext.START).id());
        }
        jdbc.sql("UPDATE issue SET status = 'RESOLVED' WHERE id = :id").param("id", issues.get("RESOLVED").value()).update();
        jdbc.sql("UPDATE issue SET status = 'VERIFIED' WHERE id = :id").param("id", issues.get("VERIFIED").value()).update();
        jdbc.sql("UPDATE issue SET status = 'MERGED', merged_into = :into WHERE id = :id").param("into", issues.get("OPEN").value())
                .param("id", issues.get("MERGED").value()).update();
    }

    private Map<String, Boolean> guarded(Predicate<IssueId> step) {
        Map<String, Boolean> answers = new LinkedHashMap<>();
        issues.forEach((status, id) -> answers.put(status, ctx.tx(() -> step.test(id))));
        return answers;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7429")
    @Test
    @DisplayName("pinning locks an issue in any state and fails for an issue that does not exist")
    void pinningLocksAnyIssue() {
        assertThat(guarded(guard::pinRow)).containsOnlyKeys(issues.keySet()).doesNotContainValue(false);
        assertThat(ctx.tx(() -> guard.pinRow(IssueId.of("NOPE-I-0001")))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7430")
    @Test
    @DisplayName("a merge source may be in any state but merged; a merge target in any state but merged and verified")
    void theEndsOfAMerge() {
        assertThat(guarded(guard::guardMergeSource)).containsExactly(entry("OPEN", true), entry("RESOLVED", true),
                entry("VERIFIED", true), entry("MERGED", false));
        assertThat(guarded(guard::guardMergeTarget)).containsExactly(entry("OPEN", true), entry("RESOLVED", true),
                entry("VERIFIED", false), entry("MERGED", false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7431")
    @Test
    @DisplayName("only a resolved issue may be verified and only an open one is a returned candidate")
    void verificationAndReturn() {
        assertThat(guarded(guard::guardVerifyCandidate)).containsExactly(entry("OPEN", false), entry("RESOLVED", true),
                entry("VERIFIED", false), entry("MERGED", false));
        assertThat(guarded(guard::guardReturnedCandidate)).containsExactly(entry("OPEN", true), entry("RESOLVED", false),
                entry("VERIFIED", false), entry("MERGED", false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7432")
    @Test
    @DisplayName("a guard changes nothing: the state and the version of every issue stay as they were")
    void aGuardChangesNothing() {
        String rows = "SELECT id || ':' || status || ':' || version FROM issue WHERE id IN (:ids) ORDER BY id";
        List<String> ids = issues.values().stream().map(IssueId::value).toList();
        List<String> before = jdbc.sql(rows).param("ids", ids).query((rs, _) -> rs.getString(1)).list();

        guarded(guard::pinRow);
        guarded(guard::guardMergeTarget);

        assertThat(jdbc.sql(rows).param("ids", ids).query(String.class).list()).isEqualTo(before);
    }
}
