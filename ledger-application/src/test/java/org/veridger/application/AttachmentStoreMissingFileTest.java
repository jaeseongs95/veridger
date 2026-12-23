// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.support.StoreFixture;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;

/**
 * The file of an upload that has recorded chunks is never made again. When a chunk or a finish arrives after the reaper has
 * removed the row and the file, it finds no file and says so (ARTIFACT_CORRUPTED, the answer for a file that is missing). It
 * leaves no new empty file without a row. The first chunk of an upload, and the finish of an upload with no chunk, make the file.
 */
@VeridgerKind("UNIT")
class AttachmentStoreMissingFileTest {

    private static final byte[] CHUNK = "a chunk of a review report".getBytes(StandardCharsets.UTF_8);

    private StoreFixture fixture;
    private AttachmentStore store;

    @BeforeEach
    void open() {
        fixture = StoreFixture.create();
        store = fixture.store();
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    private static void assertMissing(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1691")
    @Test
    @DisplayName("a later chunk of an upload whose file is gone is ARTIFACT_CORRUPTED and makes no file")
    void aLaterChunkMakesNoFile() {
        StorageKey key = fixture.storageKeys().next();

        assertMissing(() -> store.append(key, fixture.keyId(), 100, 1, CHUNK, Sha256.ofBytes(CHUNK)));

        assertThat(fixture.fileOf(key)).as("no empty file without a row is left").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1690")
    @Test
    @DisplayName("the finish of an upload with chunks whose file is gone is ARTIFACT_CORRUPTED and makes no file")
    void aFinishMakesNoFile() {
        StorageKey key = fixture.storageKeys().next();

        assertMissing(() -> store.finish(key, fixture.keyId(), 100, 2, 2L * CHUNK.length, Sha256.ofBytes(CHUNK)));

        assertThat(fixture.fileOf(key)).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1689")
    @Test
    @DisplayName("the first chunk makes the file, and so does the finish of an empty upload that has no chunk")
    void theFirstChunkAndTheEmptyUploadMakeTheFile() throws Exception {
        StorageKey first = fixture.storageKeys().next();
        long stored = store.append(first, fixture.keyId(), 0, 0, CHUNK, Sha256.ofBytes(CHUNK));
        assertThat(Files.size(fixture.fileOf(first))).isEqualTo(stored);

        StorageKey empty = fixture.storageKeys().next();
        long finished = store.finish(empty, fixture.keyId(), 0, 0, 0, Sha256.ofBytes(new byte[0]));
        assertThat(Files.size(fixture.fileOf(empty))).isEqualTo(finished);
        assertThat(store.read(empty, fixture.keyId(), 0, 10).data()).isEmpty();
    }
}
