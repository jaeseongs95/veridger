// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.AttachmentSettings;
import org.veridger.application.support.StoreFixture;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.files.FileModes;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/**
 * What cannot be read is a failure of the storage, never "nothing is there": a name that cannot be looked at is not free, a folder
 * that cannot be looked at is not left out of a list, and a file is told as damaged only when it is known to be missing. A channel
 * whose check fails is closed whatever stopped the check.
 */
@VeridgerKind("UNIT")
class UnreadableStorageTest {

    private static final byte[] FIRST = "the first content".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECOND = "the second content".getBytes(StandardCharsets.UTF_8);

    private StoreFixture fixture;
    private FaultFileSystem faults;
    /** The storage of {@link #fixture}, seen through {@link #faults}. */
    private AttachmentStore store;

    @BeforeEach
    void open() {
        fixture = StoreFixture.create();
        faults = new FaultFileSystem(FileSystems.getDefault());
        AttachmentProperties properties = AttachmentSettings.properties(faults.wrap(fixture.properties().directory()),
                fixture.properties().keyDirectory(), fixture.keyId());
        store = AttachmentStore.create(properties, fixture.files(), fixture.keys(), new SegmentCipher(new SecureRandom()));
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    private static void assertStorageFails(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7617")
    @Test
    @DisplayName("a file is not moved to a name that cannot be looked at: the file that stands there keeps its bytes")
    void anUnreadableNameIsNotFree() throws IOException {
        StorageKey key = fixture.storageKeys().next();
        fixture.store().append(key, fixture.keyId(), 0, 0, FIRST, Sha256.ofBytes(FIRST));
        fixture.store().quarantine(key);
        fixture.store().append(key, fixture.keyId(), 0, 0, SECOND, Sha256.ofBytes(SECOND));
        Path inPlace = fixture.fileOf(key);
        byte[] before = Files.readAllBytes(inPlace);

        faults.failing(Operation.READ_ATTRIBUTES, inPlace::equals);
        assertStorageFails(() -> store.restore(key));
        assertStorageFails(() -> store.quarantine(key));

        assertThat(inPlace).hasBinaryContent(before);
        assertThat(fixture.store().listQuarantined()).extracting(AttachmentStore.StoredFile::key).containsExactly(key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7618")
    @Test
    @DisplayName("a folder or a file that cannot be looked at ends the list with a failure instead of being left out")
    void anUnreadableEntryIsNotLeftOut() {
        StorageKey key = fixture.write(fixture.keyId(), FIRST).key();
        Path file = fixture.fileOf(key);
        for (Path unreadable : new Path[] {file, file.getParent()}) {
            faults.failing(Operation.READ_ATTRIBUTES, unreadable::equals);
            assertStorageFails(store::list);
        }
        faults.failing(Operation.READ_ATTRIBUTES, _ -> false);
        assertThat(store.list()).extracting(AttachmentStore.StoredFile::key).containsExactly(key);

        for (Path unreadable : new Path[] {fixture.properties().directory(), fixture.properties().directory().resolve("orphans")}) {
            faults.failing(Operation.READ_ATTRIBUTES, unreadable::equals);
            assertStorageFails(store::listQuarantined);
        }
        Path product = fixture.properties().directory().resolve("results");
        faults.failing(Operation.READ_ATTRIBUTES, product::equals);
        assertStorageFails(() -> store.folder("results").list());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7619")
    @Test
    @DisplayName("a stored file that cannot be looked at is a failure of the storage: not damaged, not missing and not removed")
    void anUnreadableFileIsNotAMissingOne() {
        StorageKey key = fixture.write(fixture.keyId(), FIRST).key();
        StorageKey next = fixture.storageKeys().next();
        String keyId = fixture.keyId();
        faults.failing(Operation.READ_ATTRIBUTES, fixture.fileOf(key)::equals);

        for (ThrowingCallable call : new ThrowingCallable[] {() -> store.read(key, keyId, 0, 10), () -> store.verify(key, keyId),
                () -> store.stream(key, keyId, OutputStream.nullOutputStream()), () -> store.rekey(key, keyId, next, keyId),
                () -> store.exists(key), () -> store.remove(key), () -> store.append(key, keyId, 1, 1, SECOND, Sha256.ofBytes(SECOND)),
                () -> store.finish(key, keyId, 1, 1, 1, Sha256.ofBytes(FIRST))}) {
            assertStorageFails(call);
        }
        assertThat(fixture.store().verify(key, keyId).sha256()).isEqualTo(Sha256.ofBytes(FIRST));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7620")
    @Test
    @DisplayName("a file where a folder of the storage belongs has nothing below it, on every system: the stored file is missing")
    void nothingIsBelowAFile() throws IOException {
        StorageKey key = fixture.storageKeys().next();
        Path shard = Files.writeString(fixture.fileOf(key).getParent(), "in the way");
        // some systems report this as another failure than a missing path
        faults.failing(Operation.READ_ATTRIBUTES, fixture.fileOf(key)::equals);

        assertThat(store.exists(key)).isFalse();
        assertThatThrownBy(() -> store.verify(key, fixture.keyId())).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));
        assertThat(shard).hasContent("in the way");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7621")
    @Test
    @DisplayName("a channel whose check stops with an Error, a refusal or an I/O failure is closed, and the failure to close it is kept "
            + "as suppressed of what stopped the check")
    void aChannelThatFailsItsCheckIsClosed() throws IOException {
        Path real = fixture.fileOf(fixture.write(fixture.keyId(), FIRST).key());
        FileModes.makeWritable(real);
        PrivateFiles files = fixture.files();
        for (Opener opener : new Opener[] {files::openRead, files::openExistingReadWrite, files::openReadWrite}) {
            LinkageError broken = new LinkageError("broken");
            FaultFileSystem errors = new FaultFileSystem(FileSystems.getDefault()).failingCloses();
            errors.failing(Operation.READ_ATTRIBUTES, path -> {
                if (isCheckedOpen(errors, path, real)) {
                    throw broken;
                }
                return false;
            });
            assertThatThrownBy(() -> openAndFail(opener, errors.wrap(real))).isSameAs(broken)
                    .satisfies(UnreadableStorageTest::suppressesTheCloseFailure);
            assertThat(errors.fileChannels()).hasSize(1).noneMatch(FileChannel::isOpen);

            FaultFileSystem unreadable = new FaultFileSystem(FileSystems.getDefault()).failingCloses();
            unreadable.failing(Operation.READ_ATTRIBUTES, path -> isCheckedOpen(unreadable, path, real));
            assertThatThrownBy(() -> openAndFail(opener, unreadable.wrap(real)))
                    .hasMessage("simulated READ_ATTRIBUTES failure").satisfies(UnreadableStorageTest::suppressesTheCloseFailure);
            assertThat(unreadable.fileChannels()).hasSize(1).noneMatch(FileChannel::isOpen);
        }
    }

    /** Whether {@code path} is {@code file} and is looked at after its channel was opened. */
    private static boolean isCheckedOpen(FaultFileSystem faults, Path path, Path file) {
        return path.equals(file) && !faults.fileChannels().isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7622")
    @Test
    @DisplayName("a refused open is told as a link in the storage for every kind of reparse point, and stays the failure it is when "
            + "nothing more can be read of the file")
    void aRefusedOpenIsClassified() {
        Path real = fixture.fileOf(fixture.write(fixture.keyId(), FIRST).key());
        FaultFileSystem reparse = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.WRITE, real::equals)
                .others(real::equals);
        assertThatThrownBy(() -> openAndFail(fixture.files()::openExistingReadWrite, reparse.wrap(real)))
                .isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                    assertThat(failure.args()).containsExactly(PrivateFiles.LINK_IN_STORAGE);
                });

        FaultFileSystem unreadable = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.WRITE, real::equals)
                .failing(Operation.READ_ATTRIBUTES, real::equals);
        assertThatThrownBy(() -> openAndFail(fixture.files()::openExistingReadWrite, unreadable.wrap(real)))
                .isInstanceOf(IOException.class).hasMessage("simulated WRITE failure")
                .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                        .containsExactly("simulated READ_ATTRIBUTES failure"));
    }

    /** One of the ways to open a stored file. */
    private interface Opener {

        FileChannel open(Path file) throws IOException;
    }

    private static void openAndFail(Opener opener, Path file) throws IOException {
        try (FileChannel unexpected = opener.open(file)) {
            throw new AssertionError("expected open to fail: " + unexpected.isOpen());
        }
    }

    private static void suppressesTheCloseFailure(Throwable failure) {
        assertThat(failure.getSuppressed()).extracting(Throwable::getMessage).containsExactly("simulated CLOSE failure");
    }
}
