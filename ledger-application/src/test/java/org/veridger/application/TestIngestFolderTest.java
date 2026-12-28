// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.support.StoreFixture;
import org.veridger.application.support.TestTrees;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * The folder of the uploaded test files is made by its first write. Before that, a new installation has no such folder, and the
 * reaper, which lists it on every run, has to find it empty: a missing folder is not a failure of the storage.
 */
@VeridgerKind("UNIT")
class TestIngestFolderTest {

    private static final byte[] CHUNK = "<testsuite/>".getBytes(StandardCharsets.UTF_8);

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

            String key = store.write(CHUNK, Sha256.ofBytes(CHUNK)).storageKey();
            assertThat(folder).isDirectory();
            assertThat(store.list()).extracting(f -> f.key().hex()).containsExactly(key);
        } finally {
            fixture.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8027")
    @Test
    @DisplayName("a chunk that does not have the SHA-256 it was announced with leaves no file behind")
    void aRefusedChunkLeavesNoFile() {
        StoreFixture fixture = StoreFixture.create();
        try {
            TestIngestStore store = new TestIngestStore(fixture.store(), fixture.keys(), fixture.storageKeys());

            assertThatThrownBy(() -> store.write(CHUNK, Sha256.ofText("another chunk")))
                    .isInstanceOfSatisfying(ConflictException.class,
                            refused -> assertThat(refused.code()).isEqualTo(ConflictCode.ARTIFACT_HASH_MISMATCH));

            assertThat(store.list()).isEmpty();
        } finally {
            fixture.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8028")
    @Test
    @DisplayName("the stream of the chunks refuses a range outside the buffer before anything else, as every InputStream does: "
            + "for no bytes, and at its end")
    void theStreamChecksTheRangeFirst() throws IOException, ReflectiveOperationException {
        StoreFixture fixture = StoreFixture.create();
        try {
            TestIngestStore store = new TestIngestStore(fixture.store(), fixture.keys(), fixture.storageKeys());
            TestIngestStore.Stored chunk = store.write(CHUNK, Sha256.ofBytes(CHUNK));
            try (InputStream in = store.open(List.of(chunk))) {
                refusesABadRange(in);
                assertThat(in.read(new byte[4], 4, 0)).isZero();
                assertThat(in.readAllBytes()).isEqualTo(CHUNK);
                assertThat(in.read(new byte[4], 0, 4)).isEqualTo(-1);
                refusesABadRange(in);
            }
        } finally {
            fixture.close();
        }
    }

    private static void refusesABadRange(InputStream in) throws ReflectiveOperationException {
        // a caller that no compiler checks, as one through reflection or another language on the JVM, may give no buffer
        MethodHandle read = MethodHandles.publicLookup().findVirtual(InputStream.class, "read",
                MethodType.methodType(int.class, byte[].class, int.class, int.class));
        assertThatThrownBy(() -> {
            int ignored = (int) read.invoke(in, (byte[]) null, 0, 0);
        }).isInstanceOf(NullPointerException.class);
        byte[] four = new byte[4];
        for (int[] range : new int[][] {{-1, 2}, {5, 0}, {2, 3}, {0, -1}}) {
            assertThatThrownBy(() -> in.read(four, range[0], range[1])).isInstanceOf(IndexOutOfBoundsException.class);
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
