// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Holds the {@link SharedSeed} of one application context (a bean of it, so another context has a seed in its own database). */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class SharedSeeds {

    /** The seed and the history rows of its project when it was complete. */
    private record Created(SharedSeed seed, long historyRows) {
    }

    private final ApplicationContext context;
    private @Nullable Created created;

    /** The seed of the context, created by the first call (the server has to run, so it is not created with the bean). */
    synchronized SharedSeed get() {
        return created().seed();
    }

    /** Fails when a test wrote to the project of the seed. */
    synchronized void assertUnchanged() {
        Created expected = created();
        assertThat(historyRows(expected.seed().data().project()))
                .as("history rows of the shared seed: a test that writes needs a seed of its own")
                .isEqualTo(expected.historyRows());
    }

    private Created created() {
        Created current = created;
        if (current == null) {
            Scenario scenario = new Scenario(context);
            try (McpSession session = McpSession.open(context)) {
                Seed seed = Seed.create(session, scenario);
                String writeOnly = scenario.actorWith("writeonly", "issue", "spec", "task", "deliverable", "verify");
                current = new Created(new SharedSeed(seed, writeOnly), historyRows(seed.project()));
            }
            created = current;
        }
        return current;
    }

    private long historyRows(String project) {
        return context.getBean(JdbcClient.class).sql("SELECT COUNT(*) FROM history WHERE project_id = ?")
                .param(project).query(Long.class).single();
    }
}
