// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.TestJobState;

/**
 * The calls on uploaded test files that were accepted and are carried out by the server ({@code test_job}), each under its
 * author and operation key. Like every repository it joins the transaction of its caller and opens none.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class TestJobRepository {

    /** The author and the operation key of a call. */
    public record Key(String authorId, String operationKey) {
    }

    /**
     * One call: the request as it was accepted, how often it was begun, and the {@code answer} in which it ended (of a refused
     * call the refusal).
     */
    public record Job(Key key, ReceiptOperation operation, String projectId, String ingestId, String request,
            TestJobState state, @PositiveOrZero int attempts, @Nullable String answer, Instant acceptedAt,
            @Nullable Instant startedAt) {
    }

    private static final List<String> INSERTED = List.of("author_id", "operation_key", "operation", "project_id", "ingest_id",
            "request", "state", "attempts", "accepted_at", "changed_at");

    /** The primary key of {@code test_job}, its only unique key. */
    private static final List<String> KEY = List.of("author_id", "operation_key");

    private static final String OF_KEY = "WHERE author_id = :author AND operation_key = :key";

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    /** The call of exactly this author and key (the database may compare without case). */
    public Optional<Job> find(Key key) {
        return jdbc.sql("SELECT author_id, operation_key, operation, project_id, ingest_id, request, state, attempts, answer, "
                + "accepted_at, started_at FROM test_job " + OF_KEY)
                .param("author", key.authorId()).param("key", key.operationKey())
                .query((rs, _) -> row(rs)).optional().filter(job -> Objects.equals(job.key(), key));
    }

    /** Adds a call that waits; false when the author has a call under the key already, also one that committed meanwhile. */
    public boolean insert(@Valid Job job) {
        return sqlBuilder.generateInsertUnlessKey("test_job", INSERTED, KEY).insert(jdbc, statement -> statement
                .param("author_id", job.key().authorId()).param("operation_key", job.key().operationKey())
                .param("operation", job.operation().name()).param("project_id", job.projectId())
                .param("ingest_id", job.ingestId()).param("request", job.request()).param("state", job.state().token())
                .param("attempts", job.attempts()).param("accepted_at", UtcTime.toDb(job.acceptedAt()))
                .param("changed_at", UtcTime.toDb(job.acceptedAt())));
    }

    /** Marks the call begun now when it waits, or was begun before {@code lostBefore} and never ended; false otherwise. */
    public boolean begin(Key key, Instant lostBefore, Instant now) {
        return jdbc.sql("UPDATE test_job SET state = :running, attempts = attempts + 1, started_at = :now, changed_at = :now "
                + OF_KEY + " AND (state = :waiting OR (state = :running AND changed_at < :lost))")
                .param("running", TestJobState.RUNNING.token()).param("waiting", TestJobState.WAITING.token())
                .param("now", UtcTime.toDb(now)).param("lost", UtcTime.toDb(lostBefore))
                .param("author", key.authorId()).param("key", key.operationKey()).update() == 1;
    }

    /** Notes that a call is still being carried out, so that nobody takes it for cut off. */
    public void touch(Key key, Instant now) {
        jdbc.sql("UPDATE test_job SET changed_at = :now " + OF_KEY + " AND state = :running")
                .param("now", UtcTime.toDb(now)).param("running", TestJobState.RUNNING.token())
                .param("author", key.authorId()).param("key", key.operationKey()).update();
    }

    /** Ends a call that is being carried out with its answer or refusal. */
    public void end(Key key, TestJobState state, String answer, Instant now) {
        jdbc.sql("UPDATE test_job SET state = :state, answer = :answer, changed_at = :now " + OF_KEY + " AND state = :running")
                .param("state", state.token()).param("answer", answer, Types.VARCHAR).param("now", UtcTime.toDb(now))
                .param("running", TestJobState.RUNNING.token())
                .param("author", key.authorId()).param("key", key.operationKey()).update();
    }

    /**
     * The calls that nobody carries out: they wait since before {@code waitingBefore} or were begun before {@code lostBefore}.
     * Each state is one range of {@code ix_tjob_state}, so the two are read apart and put together.
     */
    public List<Key> left(Instant waitingBefore, Instant lostBefore, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT author_id, operation_key FROM ("
                + "SELECT author_id, operation_key, changed_at FROM test_job WHERE state = :waiting AND changed_at < :before "
                + "UNION ALL "
                + "SELECT author_id, operation_key, changed_at FROM test_job WHERE state = :running AND changed_at < :lost"
                + ") left_job ORDER BY changed_at, author_id, operation_key", ":row_count"))
                .param("waiting", TestJobState.WAITING.token()).param("before", UtcTime.toDb(waitingBefore))
                .param("running", TestJobState.RUNNING.token()).param("lost", UtcTime.toDb(lostBefore))
                .param("row_count", limit)
                .query((rs, _) -> new Key(rs.getString("author_id"), rs.getString("operation_key"))).list();
    }

    /** Deletes the calls that were over before {@code before}. */
    public int deleteEnded(Instant before) {
        return jdbc.sql("DELETE FROM test_job WHERE state IN (:ended) AND changed_at < :before")
                .param("ended", List.of(TestJobState.DONE.token(), TestJobState.REFUSED.token()))
                .param("before", UtcTime.toDb(before)).update();
    }

    private static Job row(ResultSet rs) throws SQLException {
        return new Job(new Key(rs.getString("author_id"), rs.getString("operation_key")),
                ReceiptOperation.valueOf(rs.getString("operation")), rs.getString("project_id"), rs.getString("ingest_id"),
                rs.getString("request"), TestJobState.valueOf(rs.getString("state")), rs.getInt("attempts"),
                rs.getString("answer"), Objects.requireNonNull(UtcTime.read(rs, "accepted_at")),
                UtcTime.read(rs, "started_at"));
    }
}
