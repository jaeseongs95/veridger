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
 * One result on the wire: the number of the case, the outcome, whether it passed only on a retry, the attempts, how long it ran,
 * a message, and the parts when the test gave several results.
 */
public record TestResultInput(@JsonProperty("case_id") @Nullable String caseId,
        @JsonProperty("outcome") @Choice(from = TestOutcome.class) @Nullable String outcome,
        @JsonProperty("flaky") @Nullable Boolean flaky, @JsonProperty("attempts") @Nullable Integer attempts,
        @JsonProperty("duration_ms") @Nullable Long durationMs, @JsonProperty("message") @Nullable String message,
        @JsonProperty("parts") @Nullable List<@Nullable Part> parts) {

    /** The result of one set of parameter values ({@code name}) in one environment ({@code variant}), either of them or both. */
    public record Part(@JsonProperty("variant") @Nullable String variant, @JsonProperty("name") @Nullable String name,
            @JsonProperty("outcome") @Choice(from = TestOutcome.class) @Nullable String outcome,
            @JsonProperty("flaky") @Nullable Boolean flaky, @JsonProperty("duration_ms") @Nullable Long durationMs,
            @JsonProperty("message") @Nullable String message) {
    }

    /** The results as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static @Nullable List<TestResultsCommand.@Nullable ResultInput> inputs(
            @Nullable List<@Nullable TestResultInput> results) {
        if (results == null) {
            return null;
        }
        List<TestResultsCommand.@Nullable ResultInput> out = new ArrayList<>(results.size());
        for (@Nullable TestResultInput r : results) {
            out.add(r == null ? null : new TestResultsCommand.ResultInput(r.caseId(), r.outcome(), r.flaky(),
                    r.attempts(), r.durationMs(), r.message(), parts(r.parts())));
        }
        return Collections.unmodifiableList(out);
    }

    private static @Nullable List<TestResultsCommand.@Nullable PartInput> parts(@Nullable List<@Nullable Part> parts) {
        if (parts == null) {
            return null;
        }
        List<TestResultsCommand.@Nullable PartInput> out = new ArrayList<>(parts.size());
        for (@Nullable Part p : parts) {
            out.add(p == null ? null : new TestResultsCommand.PartInput(p.variant(), p.name(), p.outcome(), p.flaky(),
                    p.durationMs(), p.message()));
        }
        return Collections.unmodifiableList(out);
    }
}
