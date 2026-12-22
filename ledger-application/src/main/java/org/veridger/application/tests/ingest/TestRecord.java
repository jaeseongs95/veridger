// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseKey;

/**
 * One line of the Veridger test manifest v2, checked: the header, a case of the catalog manifest, or a test result.
 * Runner identifiers ({@code test_ref}) and {@code tags} reject ledger ids; QA prose fields ({@code title},
 * {@code purpose}, {@code preconditions}, {@code steps}, {@code expected_result}) preserve ledger ids for requirement
 * traceability while rejecting control/Bidi characters.
 */
public sealed interface TestRecord {

    /** The line of the file the record came from (1 for the first line). */
    long line();

    /** The first line: the tool that wrote the file. */
    record Header(@Nullable String tool, @Nullable String toolVersion, long line) implements TestRecord {
    }

    /**
     * A test case of the v2 manifest. {@code tags} is null when the line gives none (a case keeps the tags it has) and empty when
     * it gives an empty array (a case loses its tags).
     */
    record CaseLine(String caseKind, TestCaseKey testRef, String title, String purpose, @Nullable String preconditions,
            @Nullable String steps, @Nullable String expectedResult, @Nullable TestCasePriority priority,
            @Nullable String framework, @Nullable String path, @Nullable List<String> tags, boolean disabled, long line)
            implements TestRecord {

        public CaseLine(String caseKind, TestCaseKey testRef, String title, String purpose,
                @Nullable String preconditions, @Nullable String steps, @Nullable String expectedResult,
                @Nullable TestCasePriority priority, @Nullable String framework, @Nullable String path,
                @Nullable List<String> tags, boolean disabled, long line) {
            this.caseKind = caseKind;
            this.testRef = testRef;
            this.title = title;
            this.purpose = purpose;
            this.preconditions = preconditions;
            this.steps = steps;
            this.expectedResult = expectedResult;
            this.priority = priority;
            this.framework = framework;
            this.path = path;
            this.tags = tags == null ? null : List.copyOf(tags);
            this.disabled = disabled;
            this.line = line;
        }
    }

    /**
     * The result of a test case: identified by either {@code testRef} (automated runner) or {@code caseId} (manual or
     * direct case id), along with outcome, flakiness, attempts, duration, and message.
     */
    record ResultLine(@Nullable TestCaseKey testRef, @Nullable String caseId, TestOutcome outcome, boolean flaky,
            int attempts, @Nullable Long durationMs, @Nullable String message, long line) implements TestRecord {

        /** Deduplication key across lines of a results file. */
        public String refKey() {
            return caseId != null ? "id:" + caseId : "ref:" + Objects.requireNonNull(testRef).value();
        }
    }
}
