// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.ReviewWorkRepository.Item;
import org.veridger.database.repository.ReviewWorkRepository.Search;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.ReviewWork;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.OperationKey;

/** A search of the review work finds the same items for every kind and text, and reads the table of the kind it asks for only. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
class ReviewWorkSearchTest {

    private final ApplicationContext context;
    private final RecordingDataSource spy;
    private final JdbcClient jdbc;
    private final ReviewWorkRepository work;
    private final HistoryRepository history;
    private final IdAllocator ids;

    /** The records of one state of review: an issue, a specification and a task, with the words their titles share. */
    private record Records(String issue, String spec, String task) {
    }

    private Records records(Project project, long number, String word, ReviewWork state) {
        Seed seed = new Seed(context);
        String issue = seed.issue(project, number, word + " issue", LedgerTestContext.START).id().value();
        String spec = seed.spec(project, number, word + " spec", LedgerTestContext.START).id().value();
        String task = seed.task(project, number, word + " task").id().value();
        boolean waiting = state == ReviewWork.WAITING;
        put(project, HistoryEntity.ISSUE, issue, "UPDATE issue SET status = :state WHERE id = :id",
                waiting ? "RESOLVED" : "OPEN", waiting ? "OPEN" : "RESOLVED", waiting);
        put(project, HistoryEntity.SPEC, spec, "UPDATE spec SET status = :state WHERE id = :id",
                waiting ? "COMPLETED" : "ACTIVE", waiting ? "ACTIVE" : "COMPLETED", waiting);
        put(project, HistoryEntity.TASK, task, "UPDATE task SET state = :state WHERE id = :id",
                waiting ? "COMPLETED" : "ACTIVE", waiting ? "ACTIVE" : "COMPLETED", waiting);
        return new Records(issue, spec, task);
    }

    /** Puts the record in its state with the history row that told it: the report of the author, or the return of the reviewer. */
    private void put(Project project, HistoryEntity entity, String id, String update, String state, String from, boolean reported) {
        jdbc.sql(update).param("state", state).param("id", id).update();
        history.insert(new HistoryEntry(ids.next(Counter.HISTORY), LedgerTestContext.START, Seed.ALICE,
                reported ? Channel.AUTHOR.login() : Channel.REVIEWER.login(), ActorAssurance.DECLARED, entity, id,
                HistoryOp.TRANSITION, from, state, null, null, "a reason of enough length", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null, null, project.id().value()));
    }

    private List<String> found(ReviewWork state, Project project, @Nullable DeliverableTarget entity, @Nullable String text) {
        Search search = new Search(FilterValues.one(entity), text);
        List<String> page = work.page(state, project.id().value(), search, 0L, 100).rows().stream().map(Item::id).toList();
        assertThat(work.count(state, project.id().value(), search)).as("the count of %s %s", entity, text).isEqualTo(page.size());
        return page;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10657")
    @Test
    @DisplayName("the waiting and the returned work are found by every combination of kind of record and searched text")
    void everyKindAndText() {
        Project project = new Seed(context).project();
        for (ReviewWork state : ReviewWork.values()) {
            long number = state == ReviewWork.WAITING ? 1 : 3;
            Records alpha = records(project, number, state.token() + " alpha", state);
            Records beta = records(project, number + 1, state.token() + " beta", state);

            assertThat(found(state, project, null, null))
                    .containsExactly(alpha.issue(), alpha.spec(), alpha.task(), beta.issue(), beta.spec(), beta.task());
            assertThat(found(state, project, null, "BETA")).containsExactly(beta.issue(), beta.spec(), beta.task());
            assertThat(found(state, project, DeliverableTarget.ISSUE, null)).containsExactly(alpha.issue(), beta.issue());
            assertThat(found(state, project, DeliverableTarget.SPEC, null)).containsExactly(alpha.spec(), beta.spec());
            assertThat(found(state, project, DeliverableTarget.TASK, null)).containsExactly(alpha.task(), beta.task());
            assertThat(found(state, project, DeliverableTarget.ISSUE, "beta")).containsExactly(beta.issue());
            assertThat(found(state, project, DeliverableTarget.SPEC, "alpha")).containsExactly(alpha.spec());
            assertThat(found(state, project, DeliverableTarget.TASK, beta.task())).containsExactly(beta.task());
            assertThat(found(state, project, DeliverableTarget.TASK, "%")).isEmpty();
            assertThat(work.page(state, project.id().value(),
                    new Search(List.of(DeliverableTarget.TASK, DeliverableTarget.ISSUE), null), 0L, 100).rows())
                    .extracting(Item::id).containsExactly(alpha.issue(), alpha.task(), beta.issue(), beta.task());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10762")
    @Test
    @DisplayName("an item reported again after a return waits once, with its newest report")
    void newestReportOfAnItemReportedAgain() {
        Project project = new Seed(context).project();
        Records records = records(project, 5, "again", ReviewWork.WAITING);
        put(project, HistoryEntity.ISSUE, records.issue(), "UPDATE issue SET status = :state WHERE id = :id",
                "OPEN", "RESOLVED", false);
        put(project, HistoryEntity.ISSUE, records.issue(), "UPDATE issue SET status = :state WHERE id = :id",
                "RESOLVED", "OPEN", true);
        long newest = jdbc.sql("SELECT max(id) FROM history WHERE entity_id = :id AND to_state = 'RESOLVED'")
                .param("id", records.issue()).query(Long.class).single();

        Search issues = new Search(List.of(DeliverableTarget.ISSUE), null);
        assertThat(work.page(ReviewWork.WAITING, project.id().value(), issues, 0L, 100).rows())
                .extracting(Item::id, Item::historyId).containsExactly(tuple(records.issue(), newest));
        assertThat(work.count(ReviewWork.WAITING, project.id().value(), issues)).isOne();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10775")
    @Test
    @DisplayName("the returned work of every kind reads the history once, and an item reported again after its return is left out")
    void returnsOfEveryKindReadTheHistoryOnce() {
        Project project = new Seed(context).project();
        Records records = records(project, 7, "once", ReviewWork.RETURNED);
        // reported again, and back to unfinished without another return
        put(project, HistoryEntity.ISSUE, records.issue(), "UPDATE issue SET status = :state WHERE id = :id",
                "RESOLVED", "OPEN", true);
        jdbc.sql("UPDATE issue SET status = 'OPEN' WHERE id = :id").param("id", records.issue()).update();

        spy.clear();
        assertThat(found(ReviewWork.RETURNED, project, null, null)).containsExactly(records.spec(), records.task());

        assertThat(spy.statements()).isNotEmpty()
                .allSatisfy(statement -> assertThat(statement).containsOnlyOnce("history h")
                        // the predicate of the index of the returns: without it a database reads the whole history
                        .contains("h.login = 'ledger_reviewer' AND h.from_state IN ('RESOLVED', 'VERIFIED', 'COMPLETED')"
                                + " AND h.to_state IN ('OPEN', 'ACTIVE')"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10658")
    @Test
    @DisplayName("a search of one kind of record reads the table of that kind only, and one without a text searches no text")
    void oneKindReadsOneTable() {
        for (ReviewWork state : ReviewWork.values()) {
            spy.clear();
            work.count(state, null, new Search(List.of(DeliverableTarget.ISSUE), null));
            work.page(state, "p-none", new Search(List.of(DeliverableTarget.ISSUE), null), 0L, 10);

            assertThat(spy.statements()).hasSize(2).allSatisfy(statement -> assertThat(statement).contains("FROM issue w")
                    .doesNotContain("FROM spec w", "FROM task w", "UNION", "LIKE", "? = ''"));
        }
    }
}
