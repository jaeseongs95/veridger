// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.support.StoreFixture;
import org.veridger.application.support.TestTrees;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * The folder of the uploaded test files is made by its first write. Before that, a new installation has no such folder, and the
 * reaper, which lists it on every run, has to find it empty: a missing folder is not a failure of the storage.
 */
@VeridgerKind("UNIT")
class TestIngestFolderTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0482")
    @Test
    @DisplayName("TCM-UPL-10: before the first upload the test-ingest folder does not exist and is listed as empty (no ARTIFACT_STORAGE_IO_ERROR); the first write makes it and the file is listed")
    void aMissingTestIngestFolderIsEmpty() {
        StoreFixture fixture = StoreFixture.create();
        try {
            Path folder = fixture.properties().directory().resolve(TestIngestStore.FOLDER);
            assertThat(folder).as("a new installation has no test-ingest folder").doesNotExist();
            TestIngestStore store = new TestIngestStore(fixture.store(), fixture.keys(), fixture.storageKeys());

            assertThat(store.list()).isEmpty();
            assertThat(fixture.store().folder(TestIngestStore.FOLDER).listQuarantined()).isEmpty();
            assertThat(folder).as("listing makes nothing").doesNotExist();

            byte[] bytes = "<testsuite/>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String key = store.write(bytes, Sha256.ofBytes(bytes)).storageKey();
            assertThat(folder).isDirectory();
            assertThat(store.list()).extracting(f -> f.key().hex()).containsExactly(key);
        } finally {
            fixture.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0483")
    @Test
    @DisplayName("TCM-UPL-10: the attachment directory itself, made at start, is still a failure when it is missing; only the product's own folder below it may be missing")
    void aMissingAttachmentDirectoryIsStillAFailure() {
        StoreFixture fixture = StoreFixture.create();
        try {
            AttachmentStore root = fixture.store();
            TestTrees.delete(fixture.properties().directory());

            assertThatThrownBy(root::list).isInstanceOfSatisfying(InfrastructureException.class,
                    failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        } finally {
            fixture.close();
        }
    }
}
