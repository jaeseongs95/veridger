// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.StatsQueryRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.IssueStatus;

/** the issue counts by status and by severity from one grouped read equal the two single-dimension counts. */
@VeridgerKind("INT")
@DatabaseTest
class StatsBreakdownSqlTuningTest {

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    private void severity(String id, String severity) {
        ctx.tx(() -> ctx.bean(JdbcClient.class).sql("UPDATE issue SET severity = :s WHERE id = :id")
                .param("s", severity).param("id", id).update());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0379")
    @Test
    @DisplayName("one grouped read gives both dimensions of one project and of the whole ledger; an empty "
            + "project gives empty maps and another project is not counted")
    void oneGroupedReadGivesBothDimensions() {
        Project project = seed.project();
        Project other = seed.project();
        var a = seed.issue(project, 1, "a", LedgerTestContext.START);
        seed.issue(project, 2, "b", LedgerTestContext.START);
        var c = seed.issue(project, 3, "c", LedgerTestContext.START);
        var d = seed.issue(project, 4, "d", LedgerTestContext.START);
        seed.issue(other, 1, "elsewhere", LedgerTestContext.START);
        LedgerTestContext.as(Seed.ALICE, () -> ctx.bean(IssueRepository.class).save(
                c.transitioned(IssueStatus.RESOLVED, null, LedgerTestContext.START)));
        LedgerTestContext.as(Seed.ALICE, () -> ctx.bean(IssueRepository.class).save(
                d.transitioned(IssueStatus.VERIFIED, null, LedgerTestContext.START)));
        severity(a.id().value(), "P0");
        severity(c.id().value(), "P0");
        severity(d.id().value(), "P1");
        StatsQueryRepository stats = ctx.bean(StatsQueryRepository.class);

        StatsQueryRepository.IssueBreakdown breakdown = stats.issueBreakdown(project.id());
        assertThat(breakdown.byStatus()).containsOnly(Map.entry("OPEN", 2L), Map.entry("RESOLVED", 1L),
                Map.entry("VERIFIED", 1L));
        assertThat(breakdown.bySeverity()).containsExactly(Map.entry("P0", 2L), Map.entry("P1", 1L),
                Map.entry("P2", 1L));
        assertThat(stats.issueBreakdown(other.id()).byStatus()).containsExactly(Map.entry("OPEN", 1L));
        assertThat(stats.issueBreakdown(other.id()).bySeverity()).containsExactly(Map.entry("P2", 1L));
        var all = stats.issueBreakdown(null);
        assertThat(all.byStatus().get("OPEN")).isGreaterThanOrEqualTo(3L);
        assertThat(all.byStatus().values().stream().mapToLong(Long::longValue).sum())
                .isEqualTo(all.bySeverity().values().stream().mapToLong(Long::longValue).sum());
        Project empty = seed.project();
        assertThat(stats.issueBreakdown(empty.id()).byStatus()).isEmpty();
        assertThat(stats.issueBreakdown(empty.id()).bySeverity()).isEmpty();
    }
}
