// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.domain.rule.TestOutcome;

/**
 * One result on the wire: the case by its id or its {@code test_ref}, the outcome, whether it passed only on a retry,
 * the attempts, how long it ran and a message.
 */
public record TestResultInput(@JsonProperty("case_id") String caseId, @JsonProperty("test_ref") String testRef,
        @JsonProperty("outcome") @Choice(from = TestOutcome.class) String outcome, @JsonProperty("flaky") Boolean flaky,
        @JsonProperty("attempts") Integer attempts, @JsonProperty("duration_ms") Long durationMs,
        @JsonProperty("message") String message) {

    public static @Nullable List<TestResultsCommand.@Nullable ResultInput> inputs(
            @Nullable List<@Nullable TestResultInput> results) {
        if (results == null) {
            return null;
        }
        List<TestResultsCommand.@Nullable ResultInput> out = new ArrayList<>(results.size());
        for (@Nullable TestResultInput r : results) {
            out.add(r == null ? null : new TestResultsCommand.ResultInput(r.caseId(), r.testRef(), r.outcome(),
                    r.flaky(), r.attempts(), r.durationMs(), r.message()));
        }
        return Collections.unmodifiableList(out);
    }
}
