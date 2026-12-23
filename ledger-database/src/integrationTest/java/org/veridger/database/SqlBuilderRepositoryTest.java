// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AttentionQueryRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueQueryRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.KeywordMatch;
import org.veridger.database.repository.SearchQueryRepository;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.TaskQueryRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * SQB-012, SQB-013: every list query takes its row limit from {@code SqlBuilder}, and a page of exactly {@code max}
 * rows reports no next page.
 */
@VeridgerKind("INT")
@DatabaseTest
class SqlBuilderRepositoryTest {

    private static final Instant T0 = LedgerTestContext.START;
    private static final String CLAUSE = " FETCH FIRST ? ROWS ONLY";

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    private void history(String entityId, long second) {
        IdAllocator ids = ctx.bean(IdAllocator.class);
        ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(ids.next(Counter.HISTORY),
                T0.plusSeconds(second), AuthorId.of("claude:alice"), "ledger_author", ActorAssurance.DECLARED, HistoryEntity.ISSUE,
                entityId, HistoryOp.EDIT, null, null, JsonDocument.EMPTY_OBJECT, null, "a reason of enough length",
                null, null, null, new OperationKey(UUID.randomUUID().toString()), null, null)));
    }

    private static void assertPage(KeysetPage<?> page, int max) {
        assertThat(page.rows()).as("max " + max).hasSize(Math.min(max, 3));
        assertThat(page.truncated()).as("max " + max + " truncated").isEqualTo(max < 3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0198")
    @Test
    @DisplayName("SQB-012 a page of exactly max rows reports no next page in each list, and a shorter page does")
    void aPageOfExactlyMaxRowsHasNoNextPage() {
        Project project = seed.project();
        Issue first = seed.issue(project, 1, "alpha one", T0);
        seed.issue(project, 2, "alpha two", T0.plusSeconds(1));
        seed.issue(project, 3, "alpha three", T0.plusSeconds(2));
        for (int i = 1; i <= 3; i++) {
            seed.spec(project, i, "spec " + i, T0.plusSeconds(i));
            seed.task(project, i, "task " + i);
            seed.criterion(project, project.code().value() + "-C-" + i, "r", "c" + i);
            history(first.id().value(), i);
        }
        ctx.spy().clear();
        HistoryQueryRepository.Filter ofTheIssue = new HistoryQueryRepository.Filter(List.of(), null, null,
                HistoryEntity.ISSUE, first.id().value(), null, null, null, null, null);
        int calls = 0;
        for (int max : new int[] {2, 3, 4}) {
            MaxRows rows = new MaxRows(max);
            assertPage(ctx.bean(IssueQueryRepository.class).page(project.id(), IssueQueryRepository.Filter.NONE, rows,
                    IssueQueryRepository.Order.NEWEST_FIRST, null), max);
            assertPage(ctx.bean(IssueQueryRepository.class).search(project.id(), List.of("alpha"), KeywordMatch.ANY,
                    rows), max);
            assertPage(ctx.bean(SpecQueryRepository.class).page(project.id(), SpecQueryRepository.Filter.NONE, rows,
                    null), max);
            assertPage(ctx.bean(TaskQueryRepository.class).page(project.id(), TaskQueryRepository.Filter.NONE, rows,
                    null), max);
            assertPage(ctx.bean(CriterionQueryRepository.class).page(project.id(),
                    CriterionQueryRepository.Filter.NONE, rows, null), max);
            assertPage(ctx.bean(AttentionQueryRepository.class).page(project.id(), AttentionKind.OPEN_NO_OWNER, rows,
                    null), max);
            assertPage(ctx.bean(SearchQueryRepository.class).page(new SearchQueryRepository.Filter(project.id(),
                    Set.of(SearchQueryRepository.Kind.ISSUE), List.of("alpha"), KeywordMatch.ANY, Set.of(), null,
                    null), rows, null), max);
            assertPage(ctx.bean(HistoryQueryRepository.class).idsOfEntity(HistoryEntity.ISSUE, first.id().value(), 0,
                    rows), max);
            assertPage(ctx.bean(HistoryQueryRepository.class).page(ofTheIssue, 0, rows), max);
            calls += 9;
        }
        assertThat(ctx.spy().statements()).hasSize(calls).allMatch(sql -> sql.endsWith(CLAUSE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0197")
    @Test
    @DisplayName("SQB-013 the newest history ids of an entity are at most the count asked for")
    void theNewestIdsAreAtMostTheCountAskedFor() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "alpha", T0);
        for (int i = 1; i <= 3; i++) {
            history(issue.id().value(), i);
        }
        ctx.spy().clear();
        HistoryQueryRepository queries = ctx.bean(HistoryQueryRepository.class);
        for (int count : new int[] {1, 2, 3, 10}) {
            assertThat(queries.newestOfEntity(HistoryEntity.ISSUE, issue.id().value(), false, count))
                    .as("count " + count).hasSize(Math.min(count, 3));
        }
        assertThat(ctx.spy().statements()).hasSize(4).allMatch(sql -> sql.endsWith(CLAUSE));
    }
}
