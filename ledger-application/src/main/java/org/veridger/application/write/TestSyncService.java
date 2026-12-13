// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.veridger.application.ci.CiCaller;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Syncs plans of test cases and records runs written inline, through the author channel or CI API. */
@Service
@Transactional
public class TestSyncService {

    private final TestSyncOperation sync;
    private final TestResultsOperation results;

    public TestSyncService(TestSyncOperation sync, TestResultsOperation results) {
        this.sync = sync;
        this.results = results;
    }

    public TestSyncResult sync(String actor, TestSyncCommand command) {
        return sync.run(actor, Channel.AUTHOR, command);
    }

    public TestResultsResult results(String actor, TestResultsCommand command) {
        return results.run(actor, Channel.AUTHOR, command);
    }

    public TestSyncResult syncAsCi(CiCaller caller, TestSyncCommand command) {
        return sync.runAsCi(caller, command);
    }

    public TestResultsResult resultsAsCi(CiCaller caller, TestResultsCommand command) {
        return results.runAsCi(caller, command);
    }
}
