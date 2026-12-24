// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryQueryRepository.Filter;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.KeywordMatch;
import org.veridger.database.repository.SearchQueryRepository;
import org.veridger.database.repository.SearchQueryRepository.Kind;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * Verifies the V30 query-tuning statement shapes on a clean {@code @LedgerDataJdbcTest} schema:
 * <ul>
 *   <li>{@link HistoryQueryRepository} emits a direct {@code h.project_id = ?} predicate with zero subqueries when no
 *       {@code project_id IS NULL} rows exist, and falls back only once unkeyed rows appear.</li>
 *   <li>{@link SearchQueryRepository} skips {@code milestone_criterion} when timestamped rows fill the page, skips
 *       timestamped tables when continuing at {@code Instant.EPOCH}, and prepends {@code created_at <= ?} on seek.</li>
 *   <li>{@link IssueQueryRepository} compares an owner filter with the stored owner and reads no deliverable for it.</li>
 * </ul>
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class HistoryProjectQueryJdbcTest {

    private static final Instant T0 = LedgerTestContext.START;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private HistoryRepository historyRepo;

    @Autowired
    private HistoryQueryRepository historyQueries;

    @Autowired
    private SearchQueryRepository searchQueries;

    @Autowired
    private IssueQueryRepository issueQueries;

    @Autowired
    private IdAllocator ids;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    private HistoryEntry insertHistory(HistoryEntity entity, String entityId, @Nullable String projectId, Instant at) {
        return historyRepo.insert(new HistoryEntry(ids.next(Counter.HISTORY), at, Seed.ALICE,
                Channel.AUTHOR.login(), ActorAssurance.DECLARED, entity, entityId, HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, "query shape test reason", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null, null, projectId));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9541")
    @Test
    @DisplayName("the history of a project is the rows that store it: a row without a project is of none, only a list of all projects has it")
    void aProjectHasTheRowsThatStoreIt() {
        Project p1 = seed.project();
        Project p2 = seed.project();
        Issue i1 = seed.issue(p1, 1, "h1", T0);
        Issue i2 = seed.issue(p2, 1, "h2", T0.plusSeconds(1));

        HistoryEntry e1 = insertHistory(HistoryEntity.ISSUE, i1.id().value(), p1.id().value(), T0);
        HistoryEntry e2 = insertHistory(HistoryEntity.ISSUE, i2.id().value(), p2.id().value(), T0.plusSeconds(1));
        HistoryEntry unkeyed = insertHistory(HistoryEntity.ISSUE_CASE, i1.id().value() + "|1", null, T0.plusSeconds(2));

        Filter p1Filter = new Filter(List.of(), null, null, null, null, p1.id(), null, null, null, null);
        spy.clear();
        assertThat(historyQueries.count(p1Filter, DateQuery.NONE, null)).isEqualTo(1L);
        assertThat(historyQueries.positions(p1Filter, MaxRows.DEFAULT, DateQuery.NONE, null).rows())
                .extracting(HistoryQueryRepository.Position::id).containsExactly(e1.id());
        assertThat(spy.statements())
                .filteredOn(s -> s.contains("FROM history h WHERE"))
                .hasSize(2)
                .allSatisfy(sql -> assertThat(sql)
                        .contains("h.project_id = ?")
                        .doesNotContain("h.project_id IS NULL")
                        .doesNotContain("SUBSTRING"));

        Filter both = new Filter(List.of(), null, null, null, null, null, null, null, null, null,
                Set.of(p1.id(), p2.id()));
        assertThat(historyQueries.positions(both, MaxRows.DEFAULT, DateQuery.NONE, null).rows())
                .extracting(HistoryQueryRepository.Position::id).containsExactly(e1.id(), e2.id());
        assertThat(historyQueries.positions(Filter.NONE, MaxRows.DEFAULT, DateQuery.NONE, null).rows())
                .extracting(HistoryQueryRepository.Position::id).contains(e1.id(), e2.id(), unkeyed.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0372")
    @Test
    @DisplayName("SearchQueryRepository split execution skips milestone_criterion or timestamped tables and bounds created_at")
    void searchQuerySplitExecutionStatementShapes() {
        Project p1 = seed.project();
        seed.issue(p1, 1, "split one", T0);
        seed.issue(p1, 2, "split two", T0.plusSeconds(1));
        seed.spec(p1, 1, "split spec", T0.plusSeconds(2));
        seed.task(p1, 1, "split task");
        seed.criterion(p1, p1.code().value() + "-SC-1", "m1", "C1");

        SearchQueryRepository.Filter filter = new SearchQueryRepository.Filter(p1.id(), Set.of(Kind.values()),
                List.of("split"), KeywordMatch.ANY, Set.of(), null, null);

        // Full page from timestamped kinds skips milestone_criterion entirely
        spy.clear();
        assertThat(searchQueries.page(filter, new MaxRows(1), null).rows()).hasSize(1);
        assertThat(spy.statements()).hasSize(1);
        assertThat(spy.statements().getFirst()).doesNotContain("milestone_criterion");

        // Keyset seek after timestamped cursor prepends created_at <= ?
        spy.clear();
        searchQueries.page(filter, new MaxRows(1),
                new SearchQueryRepository.Position(T0.plusSeconds(5), Kind.ISSUE, "Z"));
        assertThat(spy.statements().getFirst()).contains("created_at <= ?");

        // Cursor at Instant.EPOCH skips issue/spec/task completely and seeks milestone_criterion
        spy.clear();
        searchQueries.page(filter, new MaxRows(5),
                new SearchQueryRepository.Position(Instant.EPOCH, Kind.CRITERION, "Z"));
        assertThat(spy.statements()).hasSize(1);
        assertThat(spy.statements().getFirst())
                .contains("FROM milestone_criterion")
                .doesNotContain("FROM issue")
                .doesNotContain("FROM spec")
                .doesNotContain("FROM task");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9542")
    @Test
    @DisplayName("IssueQueryRepository owner filter compares the stored owner and reads no deliverable")
    void issueOwnerFilterComparesTheStoredOwner() {
        Project p1 = seed.project();
        spy.clear();
        issueQueries.count(p1.id(),
                new IssueQueryRepository.Filter(null, null, null, null, null, Seed.ALICE.value(), null),
                DateQuery.NONE, null);
        assertThat(spy.statements()).singleElement().asString()
                .contains("owner_actor_id = ?").doesNotContain("deliverable");
    }
}
