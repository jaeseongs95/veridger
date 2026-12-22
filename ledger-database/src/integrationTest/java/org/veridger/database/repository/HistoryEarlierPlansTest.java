// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.HistoryQueryRepository.Filter;
import org.veridger.database.repository.HistoryQueryRepository.Position;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.MaxRows;

/**
 * The history of a milestone with more earlier plan revisions than one {@code IN} list holds: the revisions are bound in
 * chunks, and the rows of the milestone itself, which every chunk reads, are listed and counted once.
 */
@DatabaseTest
class HistoryEarlierPlansTest {

    private static final int REVISIONS = 2 * InLists.CHUNK_SIZE + 1;
    private static final Instant T0 = LedgerTestContext.START;

    private static long row(LedgerTestContext ctx, Project project, String entity, String entityId, String changes, Instant at) {
        long id = ctx.bean(IdAllocator.class).next(Counter.HISTORY);
        ctx.bean(JdbcClient.class).sql("""
                INSERT INTO history (id, entity, entity_id, op, changes, reason, author_id, login, actor_assurance,
                  operation_key, occurred_at, owner_key, project_id)
                VALUES (:id, :entity, :entityId, 'CREATE', :changes, 'an earlier plan revision', :author, 'author', 'DECLARED',
                  :key, :at, :entityId, :project)
                """).param("id", id).param("entity", entity).param("entityId", entityId).param("changes", changes)
                .param("author", Seed.ALICE.value()).param("key", "earlier-plan-" + id).param("at", UtcTime.toDb(at))
                .param("project", project.id().value()).update();
        return id;
    }

    @Test
    @DisplayName("the history of a milestone with 1,001 earlier plan revisions lists every row once and in order, page by page, and counts as many")
    void theRevisionsOfAMilestoneAreReadInChunks(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String milestone = "ms:" + project.id().value() + ":1.0";
        List<Position> expected = new ArrayList<>();
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(project.id().value(), milestone, "1.0", null);
            ctx.bean(MilestoneRepository.class).insert(project.id().value(), milestone + "-other", "2.0", null);
            expected.add(new Position(row(ctx, project, "MILESTONE", milestone, "{\"name\":[null,\"1.0\"]}", T0), T0));
            for (int i = 1; i <= REVISIONS; i++) {
                String revision = String.format(Locale.ROOT, "%s-TP-%04d", project.code().value(), i);
                // the later an id, the earlier its time, so an order by time differs from one by id
                Instant at = T0.minusSeconds(i);
                expected.add(new Position(row(ctx, project, "TEST_PLAN", revision, "{\"milestone\":[null,\"1.0\"]}", at), at));
            }
            row(ctx, project, "TEST_PLAN", project.code().value() + "-TP-9999", "{\"milestone\":[null,\"2.0\"]}", T0);
            expected.add(new Position(row(ctx, project, "MILESTONE", milestone, "{\"description\":[null,\"d\"]}", T0), T0));
        });
        HistoryQueryRepository history = ctx.bean(HistoryQueryRepository.class);
        Filter filter = new Filter(null, null, null, null, null, project.id(), null, null, null, null);

        assertThat(history.count(filter, DateQuery.NONE, milestone)).isEqualTo(expected.size());
        List<Position> read = new ArrayList<>();
        Position after = null;
        boolean more = true;
        while (more) {
            KeysetPage<Position> page = history.positions(filter, new MaxRows(400), DateQuery.NONE, after, milestone);
            assertThat(page.rows()).hasSizeBetween(1, 400);
            read.addAll(page.rows());
            after = page.rows().getLast();
            more = page.truncated();
        }
        assertThat(read).isEqualTo(expected.stream().sorted(Comparator.comparingLong(Position::id)).toList());

        DateQuery newestFirst = new DateQuery(null, null, null, DateQuery.Column.OCCURRED, false);
        assertThat(history.positions(filter, new MaxRows(4), newestFirst, null, milestone).rows())
                .isEqualTo(expected.stream().sorted(Comparator.comparing((Position p) -> Objects.requireNonNull(p.at()))
                        .thenComparingLong(Position::id).reversed()).limit(4).toList());
    }
}
