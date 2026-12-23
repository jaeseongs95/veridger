// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Syncs the tests of a suite the way the call asks: from a manifest written inline or staged as a file, in one transaction, or
 * from the file of {@code ingestId}, read first outside any transaction.
 */
@Component
public class TestSyncFlow {

    private final TestSyncService inline;
    private final ObjectProvider<TestManifestService> files;

    public TestSyncFlow(TestSyncService inline, ObjectProvider<TestManifestService> files) {
        this.inline = inline;
        this.files = files;
    }

    public TestSyncResult sync(@Nullable String actor, TestSyncCommand command) {
        if (command.ingestId() == null || command.tests() != null || command.upload() != null) {
            return inline.sync(actor, command);
        }
        TestManifestService service = files.getIfAvailable();
        if (service == null) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_OFF);
        }
        return service.sync(actor, command);
    }
}
