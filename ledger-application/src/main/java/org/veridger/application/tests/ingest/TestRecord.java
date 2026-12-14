// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.util.List;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseKey;

/**
 * One line of the Veridger test manifest v1, checked: the header, a case of the manifest or a result. The texts are trimmed and
 * within the limits of the inline calls; a text that names a ledger id is masked, a key that names one is refused.
 */
public sealed interface TestRecord {

    /** The line of the file the record came from (1 for the first line). */
    long line();

    /** The first line: the tool that wrote the file. */
    record Header(String tool, String toolVersion, long line) implements TestRecord {
    }

    /** A test case of the manifest: its key, framework, name, source path, tags and whether its source turns it off. */
    record CaseLine(TestCaseKey key, String framework, String name, String path, List<String> tags, boolean disabled,
            long line) implements TestRecord {

        public CaseLine {
            tags = List.copyOf(tags);
        }
    }

    /**
     * The result of a test case: its outcome, whether it passed only on a retry, how many attempts it took (1 to 100), how long
     * it ran and a message.
     */
    record ResultLine(TestCaseKey key, TestOutcome outcome, boolean flaky, int attempts, Long durationMs, String message,
            long line) implements TestRecord {
    }
}
