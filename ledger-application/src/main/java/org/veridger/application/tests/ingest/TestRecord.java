// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.util.List;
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
    record Header(String tool, String toolVersion, long line) implements TestRecord {
    }

    /** A test case of the v2 manifest. */
    record CaseLine(String caseKind, TestCaseKey testRef, String title, String purpose, String preconditions,
            String steps, String expectedResult, TestCasePriority priority, String framework, String path,
            List<String> tags, boolean disabled, long line) implements TestRecord {

        public CaseLine {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    /**
     * The result of a test case: identified by either {@code testRef} (automated runner) or {@code caseId} (manual or
     * direct case id), along with outcome, flakiness, attempts, duration, and message.
     */
    record ResultLine(TestCaseKey testRef, String caseId, TestOutcome outcome, boolean flaky, int attempts,
            Long durationMs, String message, long line) implements TestRecord {

        /** Deduplication key across lines of a results file. */
        public String refKey() {
            return caseId != null ? "id:" + caseId : "ref:" + testRef.value();
        }
    }
}
