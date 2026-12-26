// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionStatus;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.VerificationQueryRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;

/**
 * A list and its count write the conditions that are given and no other: an optional condition ({@code :x IS NULL OR ...}) makes the
 * database plan a repeated statement for almost no rows.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
class GivenConditionStatementShapeTest {

    private static final Instant NOW = Instant.parse("2026-11-05T00:00:00Z");
    private static final ProjectId PROJECT = ProjectId.of("p");
    /** An optional condition tests a parameter for null, and a parameter of no known type is written with a CAST. */
    private static final String OPTIONAL = "CAST(";

    private final RecordingDataSource spy;
    private final SpecQueryRepository specs;
    private final CriterionQueryRepository criteria;
    private final VerificationQueryRepository verifications;
    private final LedgerSessionRepository sessions;

    @BeforeEach
    void setUp() {
        spy.clear();
    }

    private String lastStatement() {
        return spy.statements().getLast();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10296")
    @Test
    @DisplayName("the specifications are read and counted by the conditions that are given")
    void specifications() {
        specs.page(PROJECT, SpecQueryRepository.Filter.NONE, MaxRows.DEFAULT, null);
        assertThat(lastStatement()).doesNotContain(OPTIONAL);
        specs.count(PROJECT, new SpecQueryRepository.Filter(SpecStatus.PLANNED, null, null, "claude:a", null), DateQuery.NONE, null);
        assertThat(lastStatement()).doesNotContain(OPTIONAL).endsWith("WHERE project_id = ? AND status = ? AND owner_actor_id = ?");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10297")
    @Test
    @DisplayName("the criteria are read and counted by the conditions that are given")
    void criteria() {
        DateQuery since = new DateQuery(DateQuery.Column.CREATED, NOW, null, null, false);
        criteria.page(PROJECT, CriterionQueryRepository.Filter.NONE, MaxRows.DEFAULT, since, null);
        assertThat(lastStatement()).doesNotContain(OPTIONAL).contains("created_at >= ?").doesNotContain("created_at < ?");
        // Filter.NONE leaves out the criteria of archived milestones; no filter at all is one that says nothing about them either
        criteria.count(PROJECT, new CriterionQueryRepository.Filter(null, null, null), DateQuery.NONE);
        assertThat(lastStatement()).doesNotContain(OPTIONAL).endsWith("WHERE c.project_id = ?");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10298")
    @Test
    @DisplayName("the waived completions are counted by the conditions that are given")
    void waivedCompletions() {
        verifications.counts(VerificationQueryRepository.Filter.NONE);
        assertThat(lastStatement()).endsWith("FROM verification_waiver w");
        verifications.counts(new VerificationQueryRepository.Filter("p", null, null, null, "claude:a", NOW, null));
        assertThat(lastStatement()).endsWith("WHERE w.project_id = ? AND w.waived_by = ? AND w.waived_at >= ?");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10299")
    @Test
    @DisplayName("the sessions are counted by the conditions that are given")
    void listedSessions() {
        sessions.countListed(SessionFilter.ALL, NOW);
        assertThat(lastStatement()).doesNotContain(OPTIONAL).doesNotContain("session_grant");
        sessions.countListed(SessionFilter.ALL.withStatus(SessionStatus.GRANTED), NOW);
        assertThat(lastStatement()).doesNotContain(OPTIONAL).containsOnlyOnce("session_grant");
    }
}
