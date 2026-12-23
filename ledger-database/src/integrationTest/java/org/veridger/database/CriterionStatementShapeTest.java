// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.MaxRows;

/**
 * The criterion list statements that the 12.0.0 change sends. The measurements that justify them are
 * in the evidence of the tasks; a test of the text keeps a later edit from dropping the part that makes them fast.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class CriterionStatementShapeTest {

    private static final Instant AT = Instant.parse("2026-11-05T00:00:00Z");

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private CriterionQueryRepository criteria;

    private Project project;

    @BeforeEach
    void setUp() {
        project = new Seed(context).project();
    }

    private String lastStatement() {
        return spy.statements().getLast();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0152")
    @Test
    @DisplayName("a criterion list without a date condition reads the dates per row of the page; a date "
            + "range or order joins the grouped history; a date-ordered page after a position keeps the null rows")
    void criterionListReadsDatesPerRowOnlyWithoutDateCondition() {
        spy.clear();
        criteria.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(2), null);
        assertThat(lastStatement()).doesNotContain("GROUP BY").contains("h.entity_id = c.id");
        criteria.count(project.id(), CriterionQueryRepository.Filter.NONE, DateQuery.NONE);
        assertThat(lastStatement()).doesNotContain("history");
        DateQuery sortOnly = new DateQuery(null, null, null, DateQuery.Column.UPDATED, false);
        criteria.count(project.id(), CriterionQueryRepository.Filter.NONE, sortOnly);
        assertThat(lastStatement()).doesNotContain("history");
        DateQuery ranged = new DateQuery(DateQuery.Column.CREATED, AT, null, null, false);
        criteria.count(project.id(), CriterionQueryRepository.Filter.NONE, ranged);
        assertThat(lastStatement()).contains("GROUP BY h.entity_id");
        DateQuery ordered = new DateQuery(null, null, null, DateQuery.Column.UPDATED, false);
        criteria.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(2), ordered,
                new CriterionQueryRepository.Position(AT, CriterionId.of(project.code().value() + "-C-1")));
        assertThat(lastStatement()).contains("GROUP BY h.entity_id").contains(" OR updated_at IS NULL")
                .doesNotContain("updated_at <= ?");
        criteria.page(project.id(), new CriterionQueryRepository.Filter(
                org.veridger.domain.rule.CriterionState.ACTIVE, "ms-1", false),
                new MaxRows(2), ranged, null);
        assertThat(lastStatement())
                .contains("c.state = ? AND c.milestone_id = ?")
                .doesNotContain("project_version_item");
    }
}
