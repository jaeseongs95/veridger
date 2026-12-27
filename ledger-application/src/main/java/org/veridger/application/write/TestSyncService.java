// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;

/** Saves single test cases, syncs the tests of a suite, and records test runs. */
@Service
@Transactional
@RequiredArgsConstructor
public class TestSyncService {

    private final TestCaseSaveOperation saveCase;
    private final TestSyncOperation sync;
    private final TestResultsOperation results;

    public TestCaseSaveResult saveCase(@Nullable String actor, TestCaseSaveCommand command) {
        return saveCase.run(actor, Channel.AUTHOR, command);
    }

    public TestSyncResult sync(@Nullable String actor, TestSyncCommand command) {
        return sync.run(actor, Channel.AUTHOR, command);
    }

    public TestResultsResult results(@Nullable String actor, TestResultsCommand command) {
        return results.run(actor, Channel.AUTHOR, command);
    }

    /** As {@link #sync} for a call whose author was proven when it was accepted. */
    public TestSyncResult syncAccepted(AuthorId author, TestSyncCommand command) {
        return sync.runAccepted(author, command);
    }

    /** As {@link #results} for a call whose author was proven when it was accepted. */
    public TestResultsResult resultsAccepted(AuthorId author, TestResultsCommand command) {
        return results.runAccepted(author, command);
    }

    public TestSyncResult syncAsCi(CiCaller caller, TestSyncCommand command) {
        return sync.runAsCi(caller, command);
    }

    public TestResultsResult resultsAsCi(CiCaller caller, TestResultsCommand command) {
        return results.runAsCi(caller, command);
    }
}
