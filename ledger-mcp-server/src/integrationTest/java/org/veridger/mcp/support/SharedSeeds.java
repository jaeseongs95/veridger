// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.springframework.context.ApplicationContext;
import org.springframework.util.function.SingletonSupplier;
import org.veridger.testplatform.database.TestSql;

/** Holds the {@link SharedSeed} of one application context (a bean of it, so another context has a seed in its own database). */
public final class SharedSeeds {

    /**
     * What the writes to a project have left: its history rows, and the receipts of the authors whose writes no other project
     * takes. A receipt names its author and not its project; the authors that write in this project only end with its id, and
     * {@link Scenario#NOGRANT} has no grant anywhere.
     */
    private record Written(long historyRows, long receipts) {
    }

    /** The seed and what its own writes left. */
    private record Created(SharedSeed seed, Written written) {
    }

    private final ApplicationContext context;
    /** Created by the first call (the server has to run, so it is not created with the bean); calls at the same time wait for it. */
    private final SingletonSupplier<Created> created = SingletonSupplier.of(this::create);

    private final TestSql sql;

    SharedSeeds(ApplicationContext context, TestSql sql) {
        this.context = context;
        this.sql = sql;
    }

    /** The seed of the context. */
    SharedSeed get() {
        return created.obtain().seed();
    }

    /** Fails when the server kept anything of a write to the project of the seed. */
    void assertUnchanged() {
        Created expected = created.obtain();
        assertThat(written(expected.seed().data().project()))
                .as("what writes left in the project of the shared seed: a test with a write that succeeds needs a seed of its own")
                .isEqualTo(expected.written());
    }

    private Created create() {
        Scenario scenario = Scenario.withOwnActors(context);
        try (McpSession session = McpSession.open(context)) {
            Seed seed = Seed.create(session, scenario);
            String writeOnly = scenario.actorWith("writeonly", "issue", "spec", "task", "deliverable", "verify");
            return new Created(new SharedSeed(seed, writeOnly), written(seed.project()));
        }
    }

    private Written written(String project) {
        return sql.sql("""
                        SELECT (SELECT COUNT(*) FROM history WHERE project_id = :project) AS history_rows,
                               (SELECT COUNT(*) FROM request_receipt
                                 WHERE author_id LIKE '%-' || :project OR author_id = :ungranted) AS receipts
                        """)
                .param("project", project).param("ungranted", Scenario.NOGRANT)
                .query((row, _) -> new Written(row.getLong("history_rows"), row.getLong("receipts"))).single();
    }
}
