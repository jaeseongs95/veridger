// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.Scope;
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

    /** The receipt of an earlier call of {@code ledger_test_sync} or of this key, looked up before a file is read. */
    @Transactional(readOnly = true)
    public ReceiptService.LoadedReceipt syncReceipt(@Nullable String actor, @Nullable String operationKey,
            String projectId) {
        return sync.receiptOf(actor, operationKey, Scope.TEST_SYNC, projectId);
    }

    /** As {@link #syncReceipt} for an author that is proven already. */
    @Transactional(readOnly = true)
    public ReceiptService.LoadedReceipt syncReceipt(AuthorId author, @Nullable String operationKey) {
        return sync.receiptOf(author, operationKey);
    }

    /** The answer that the receipt {@code earlier} stores, when it is of a sync. */
    @Transactional(readOnly = true)
    public Optional<TestSyncResult> syncAnswered(ReceiptService.LoadedReceipt earlier) {
        return sync.answeredBy(earlier);
    }

    /** As {@link #syncReceipt} for {@code ledger_test_results}: a receipt of the key, of whatever call. */
    @Transactional(readOnly = true)
    public ReceiptService.LoadedReceipt resultsReceipt(@Nullable String actor, @Nullable String operationKey,
            String projectId) {
        return results.receiptOf(actor, operationKey, Scope.TEST_UPLOAD, projectId);
    }

    /** As {@link #resultsReceipt} for an author that is proven already. */
    @Transactional(readOnly = true)
    public ReceiptService.LoadedReceipt resultsReceipt(AuthorId author, @Nullable String operationKey) {
        return results.receiptOf(author, operationKey);
    }

    public TestSyncResult syncAsCi(CiCaller caller, TestSyncCommand command) {
        return sync.runAsCi(caller, command);
    }

    public TestResultsResult resultsAsCi(CiCaller caller, TestResultsCommand command) {
        return results.runAsCi(caller, command);
    }
}
