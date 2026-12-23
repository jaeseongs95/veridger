// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.StatsQueryRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;

/** The statement of the issue statistics; the counts themselves are in {@code StatsBreakdownSqlTuningTest}. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class StatsStatementShapeTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private StatsQueryRepository stats;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0082")
    @Test
    @DisplayName("the statistics read the issues once for status and severity together")
    void issueStatisticsReadTheIssuesOnce() {
        Project project = new Seed(context).project();
        spy.clear();
        stats.issueBreakdown(project.id());
        assertThat(spy.statements()).hasSize(1);
        assertThat(spy.statements().getLast()).contains("GROUP BY severity, status");
    }
}
