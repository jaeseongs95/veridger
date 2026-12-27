// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.TestRunRepository.Result;

/** Results of a run as an earlier release has stored them: one row for each case and none for the parts. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StoredResults {

    public static void insert(LedgerTestContext ctx, String runId, List<Result> results) {
        JdbcClient jdbc = ctx.jdbc();
        for (Result result : results) {
            jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts, duration_ms, message) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(runId, result.caseId(), result.shardNo(), result.outcome().name(), result.flaky() ? 1 : 0,
                            result.attempts(), result.durationMs(), result.message()).update();
        }
    }
}
