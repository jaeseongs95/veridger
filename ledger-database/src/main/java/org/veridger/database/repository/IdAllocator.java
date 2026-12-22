// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import java.util.OptionalLong;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.value.ProjectCode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Counter based id allocation. The UPDATE takes the row lock and keeps it until the caller's transaction ends, so
 * the SELECT that follows reads the number this transaction issued and a concurrent allocation waits. A rolled
 * back transaction gives its number back. Like every repository it only joins the transaction of the service method that
 * calls it and opens none (principle 4.4, so it carries no {@code @Transactional}); it must be called inside one, because
 * the number belongs to the use case and the lock of its UPDATE lasts until that transaction ends.
 */
@Repository
public class IdAllocator {

    private final JdbcClient jdbc;

    public IdAllocator(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The next issue number of a project (the first is 1). */
    public long nextIssueNo(ProjectCode code) {
        advance("UPDATE project SET next_issue_no = next_issue_no + 1 WHERE code = :code", code);
        return jdbc.sql("SELECT next_issue_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single();
    }

    /** The next spec number of a project (the first is 1). */
    public long nextSpecNo(ProjectCode code) {
        advance("UPDATE project SET next_spec_no = next_spec_no + 1 WHERE code = :code", code);
        return jdbc.sql("SELECT next_spec_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single();
    }

    /** The next task number of a project (the first is 1). */
    public long nextTaskNo(ProjectCode code) {
        advance("UPDATE project SET next_task_no = next_task_no + 1 WHERE code = :code", code);
        return jdbc.sql("SELECT next_task_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single();
    }

    /** The next number of an architecture decision record of a project (the first is 1); only the server issues it. */
    public long nextAdrNo(ProjectCode code) {
        advance("UPDATE project SET next_adr_no = next_adr_no + 1 WHERE code = :code", code);
        return jdbc.sql("SELECT next_adr_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single();
    }

    /** The next verification record number of a project (the first is 1). */
    public long nextVerificationNo(ProjectCode code) {
        advance("UPDATE project SET next_ver_no = next_ver_no + 1 WHERE code = :code", code);
        return jdbc.sql("SELECT next_ver_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single();
    }

    /** The next run number of the test cases of a project (the first is 1). */
    public long nextTestRunNo(ProjectCode code) {
        advance("UPDATE project SET next_tr_no = next_tr_no + 1 WHERE code = :code", code);
        return jdbc.sql("SELECT next_tr_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single();
    }

    /**
     * Takes {@code count} per-kind test case sequence numbers for {@code (projectId, kindCode)} using 3-step ANSI SQL
     * (the caller holds the project row lock so concurrent allocations for the same project are serialized). Returns the
     * first allocated number; subsequent numbers follow without a gap.
     */
    public long nextTestCaseKindNos(String projectId, String kindCode, int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be at least 1: " + count);
        }
        int updated = jdbc.sql("UPDATE test_case_seq SET next_no = next_no + :count "
                + "WHERE project_id = :project AND kind_code = :kind")
                .param("count", count).param("project", projectId).param("kind", kindCode).update();
        if (updated == 0) {
            jdbc.sql("INSERT INTO test_case_seq (project_id, kind_code, next_no) VALUES (:project, :kind, :count)")
                    .param("project", projectId).param("kind", kindCode).param("count", count).update();
            return 1L;
        }
        return jdbc.sql("SELECT next_no FROM test_case_seq WHERE project_id = :project AND kind_code = :kind")
                .param("project", projectId).param("kind", kindCode).query(Long.class).single() - count + 1L;
    }

    /**
     * Takes {@code count} test case numbers of a project at once (at least 1) and returns the first; the others follow it
     * without a gap.
     */
    public long nextTestCaseNos(ProjectCode code, int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be at least 1: " + count);
        }
        int updated = jdbc.sql("UPDATE project SET next_tc_no = next_tc_no + :count WHERE code = :code")
                .param("count", count).param("code", code.value()).update();
        if (updated != 1) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", code.value()));
        }
        return jdbc.sql("SELECT next_tc_no FROM project WHERE code = :code").param("code", code.value())
                .query(Long.class).single() - count + 1;
    }

    /**
     * Takes the number of an explicit issue id. The column holds the last number that was issued, so the next number is the
     * column plus one: that number is taken (the column is set to it, by the one conditional UPDATE that decides it) and a
     * number at or below the column is a past number that nothing holds (a free gap), which is accepted and leaves
     * the column alone. A number above the next one is refused, so one explicit id cannot push the counter out of reach of
     * the ids that the server issues.
     *
     * @return empty when the number is accepted; otherwise the next number of the project, which the caller names in its refusal
     * @throws LookupException NOT_FOUND when the project does not exist
     */
    public OptionalLong takeIssueNo(ProjectCode code, long number) {
        return take("UPDATE project SET next_issue_no = :n WHERE code = :code AND next_issue_no = :previous",
                "SELECT next_issue_no FROM project WHERE code = :code", code, number);
    }

    /** As {@link #takeIssueNo} for the number of an explicit spec id of the form the server issues. */
    public OptionalLong takeSpecNo(ProjectCode code, long number) {
        return take("UPDATE project SET next_spec_no = :n WHERE code = :code AND next_spec_no = :previous",
                "SELECT next_spec_no FROM project WHERE code = :code", code, number);
    }

    /** As {@link #takeIssueNo} for the number of an explicit task id of the form the server issues. */
    public OptionalLong takeTaskNo(ProjectCode code, long number) {
        return take("UPDATE project SET next_task_no = :n WHERE code = :code AND next_task_no = :previous",
                "SELECT next_task_no FROM project WHERE code = :code", code, number);
    }

    /**
     * The update writes only for the next number. The row it sees decides: when that row does not satisfy the condition the
     * statement writes nothing and does not wait for a transaction that holds the row (a number that such a transaction took
     * and has not committed is not seen), and when it does, the statement waits for the lock of a concurrent writer and is
     * decided again against what that writer committed. When it wrote no row the column is read. The column only grows
     * (what is committed), so a number at or below the value read is past for good and is accepted; a number above the next
     * one is ahead, and the next number named is the committed counter plus one, true when it was read (a transaction that
     * has not committed may have taken it, and the same request sent again after its commit is then decided anew). A value
     * read that is exactly the number minus one means that the counter changed between the statement and the read: the
     * request is neither accepted nor "ahead", and the caller is told to send it again (ID_COUNTER_CHANGED, nothing is
     * retried here).
     *
     * @throws ConflictException ID_COUNTER_CHANGED when the counter changed while the call ran
     */
    private OptionalLong take(String update, String select, ProjectCode code, long number) {
        int rows = jdbc.sql(update).param("n", number).param("previous", number - 1).param("code", code.value())
                .update();
        if (rows == 1) {
            return OptionalLong.empty();
        }
        long last = jdbc.sql(select).param("code", code.value()).query(Long.class).optional()
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("project", code.value())));
        if (number == last + 1) {
            throw new ConflictException(ConflictCode.ID_COUNTER_CHANGED, List.of(code.value()));
        }
        return number <= last ? OptionalLong.empty() : OptionalLong.of(last + 1);
    }

    /** The next number of a surrogate key sequence (history, fix, case, grant). */
    public long next(Counter counter) {
        return reserveRange(counter, 1);
    }

    /**
     * Reserves a contiguous block of {@code count} surrogate IDs in two SQL statements (one UPDATE + one SELECT),
     * returning the first ID of {@code [first .. first + count - 1]}. Holds the {@code id_counter} row lock until
     * transaction commit, identical to {@link #next(Counter)} while eliminating {@code 2 * (count - 1)} round-trips
     * inside multi-row batch flushes.
     */
    public long reserveRange(Counter counter, int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be at least 1: " + count);
        }
        requireRow(counter, jdbc.sql("UPDATE id_counter SET issued_no = issued_no + :delta WHERE name = :name")
                .param("delta", count).param("name", counter.name()).update());
        long last = jdbc.sql("SELECT issued_no FROM id_counter WHERE name = :name").param("name", counter.name())
                .query(Long.class).single();
        return last - count + 1L;
    }

    /**
     * Takes the row lock of the counter as {@link #reserveRange} does, until the transaction ends, and issues no number: the
     * numbers stay without a gap. For a write that must come before the other users of the counter and does not yet know how
     * many numbers it needs.
     */
    public void hold(Counter counter) {
        requireRow(counter, jdbc.sql("UPDATE id_counter SET issued_no = issued_no WHERE name = :name")
                .param("name", counter.name()).update());
    }

    private static void requireRow(Counter counter, int rows) {
        if (rows != 1) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("counter row missing: " + counter));
        }
    }

    /**
     * After rows with explicit surrogate ids were copied in (an import): the counter is at least {@code atLeast}, so
     * the next number issued is above every id in use. A counter that is already higher is left alone.
     */
    public void raise(Counter counter, long atLeast) {
        int rows = jdbc.sql("UPDATE id_counter SET issued_no = :n WHERE name = :name AND issued_no < :n")
                .param("n", atLeast).param("name", counter.name()).update();
        if (rows > 1) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("counter row duplicated: " + counter));
        }
    }

    private void advance(String sql, ProjectCode code) {
        if (jdbc.sql(sql).param("code", code.value()).update() != 1) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", code.value()));
        }
    }
}
