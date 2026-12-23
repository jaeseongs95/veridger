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
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;

/**
 * The statement of a deep issue page that the 12.0.0 change sends. The measurements that justify them are
 * in the evidence of the tasks; a test of the text keeps a later edit from dropping the part that makes them fast.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class SeekStatementShapeTest {

    private static final Instant AT = Instant.parse("2026-11-05T00:00:00Z");

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private IssueQueryRepository issues;

    private Project project;

    @BeforeEach
    void setUp() {
        project = new Seed(context).project();
    }

    private String lastStatement() {
        return spy.statements().getLast();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0369")
    @Test
    @DisplayName("a deep issue page repeats the position as a plain bound before the OR form, in both "
            + "directions; the first page has no bound")
    void deepIssuePageCarriesTheRangeBound() {
        DateQuery newest = new DateQuery(null, null, null, DateQuery.Column.CREATED, false);
        DateQuery oldest = new DateQuery(null, null, null, DateQuery.Column.CREATED, true);
        var after = new IssueQueryRepository.Position(AT, IssueId.of(project.code(), 5));
        spy.clear();
        issues.page(project.id(), IssueQueryRepository.Filter.NONE, new MaxRows(2),
                IssueQueryRepository.Order.NEWEST_FIRST, newest, after, null);
        assertThat(lastStatement()).contains(" AND created_at <= ? AND (created_at < ? OR (created_at = ? AND id < ?))");
        issues.page(project.id(), IssueQueryRepository.Filter.NONE, new MaxRows(2),
                IssueQueryRepository.Order.NEWEST_FIRST, oldest, after, null);
        assertThat(lastStatement()).contains(" AND created_at >= ? AND (created_at > ? OR (created_at = ? AND id > ?))");
        issues.page(project.id(), IssueQueryRepository.Filter.NONE, new MaxRows(2),
                IssueQueryRepository.Order.NEWEST_FIRST, newest, null, null);
        assertThat(lastStatement()).doesNotContain("AND created_at <= ?").doesNotContain("AND (created_at < ? OR");
    }
}
