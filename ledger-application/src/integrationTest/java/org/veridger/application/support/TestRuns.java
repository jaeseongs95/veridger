// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.List;
import java.util.stream.Stream;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncService;

/** The test results that the author of the tests uploads. */
public final class TestRuns {

    private TestRuns() {
    }

    /** Uploads one run of the project for {@code milestone} in which every case of {@code testRefs} has {@code outcome}. */
    public static void publish(Scenario s, String milestone, String outcome, String... testRefs) {
        List<ResultInput> results = Stream.of(testRefs)
                .map(testRef -> new ResultInput(null, testRef, outcome, null, null, 5L, null)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), null,
                milestone, null, "linux", results, Scenario.REASON));
    }
}
