// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Calls.Fields;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.WriteOutputs.Saved;
import org.veridger.testing.database.LockWaits;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/** MCW cases about a call as a whole: it is atomic, and the caller of each call is the caller of that call. */
@VeridgerKind("INT")
@McpServerTest
class WriteAtomicityTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0666")
    @Test
    @DisplayName("MCW-020: a batch that fails in its second operation rolls back the first, and the error names the "
            + "failing operation")
    void aFailingBatchRollsBackEverything(McpSession session, Scenario scenario) {
        Calls.Batch batch = Calls.Batch.of(Scenario.AUTHOR,
                Calls.Op.save("issue", Fields.issue(scenario.projectId(), "first operation")),
                Calls.Op.transition("issue", scenario.issueId(99), 1, "DISPUTED"));

        ToolError error = session.failed("ledger_batch", batch);

        assertThat(error.code()).isEqualTo("NOT_FOUND");
        assertThat(error.details()).containsEntry("op_index", List.of("2")).containsEntry("op", List.of("transition"));
        assertThat(Ledger.get(session, scenario.issueId(1)).notFound()).containsExactly(scenario.issueId(1));
        assertThat(Ledger.history(session, scenario.projectId())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0667")
    @Test
    @DisplayName("MCW-021: two sessions with different attestations whose saves are both open in the server at once: each "
            + "result carries its own caller")
    void everyResultCarriesItsOwnCaller(McpSession one, McpSession two, Scenario scenario) throws Exception {
        String first = scenario.actorWith("overlap-one", "issue");
        String second = scenario.actorWith("overlap-two", "issue");
        TestSql jdbc = scenario.bean(TestSql.class);
        Future<Saved> firstSaved;
        Future<Saved> secondSaved;
        try (ExecutorService pool = Executors.newFixedThreadPool(2);
                Connection held = scenario.bean(DataSource.class).getConnection()) {
            held.setAutoCommit(false);
            // both saves have proven their caller when they come to the number of the issue, which is in the row of the project
            int holder = lockProject(held, scenario.projectId());
            firstSaved = pool.submit(() -> save(one, scenario, first));
            LockWaits.awaitWaitingFor(jdbc.client(), holder);
            int waiting = jdbc.sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                    + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
            secondSaved = pool.submit(() -> save(two, scenario, second));
            LockWaits.awaitWaitingFor(jdbc.client(), waiting);
            held.rollback();
        }

        assertThat(firstSaved.get().author()).isEqualTo(first);
        assertThat(secondSaved.get().author()).isEqualTo(second);
    }

    private static Saved save(McpSession session, Scenario scenario, String author) {
        return session.ok("ledger_issue_save", Calls.IssueSave.create(scenario.projectId(), "by " + author, author),
                Saved.class);
    }

    /** Locks the row of the project as a write that takes a number does; the process id of the connection that holds it. */
    private static int lockProject(Connection connection, String project) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement(
                "SELECT pg_backend_pid() FROM project WHERE id = ? FOR NO KEY UPDATE")) {
            lock.setString(1, project);
            try (ResultSet row = lock.executeQuery()) {
                assertThat(row.next()).isTrue();
                return row.getInt(1);
            }
        }
    }
}
