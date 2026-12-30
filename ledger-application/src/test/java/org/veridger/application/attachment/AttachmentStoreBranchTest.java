// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.stubbing.Answer;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentStore.Content;
import org.veridger.application.attachment.AttachmentStore.Page;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.application.support.StoreFixture;
import org.veridger.application.support.StoreFixture.Written;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.files.FileKind;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.InMemoryFileSystem;

/**
 * Branch and I/O failure tests for {@link AttachmentStore} and {@link PrivateFiles}.
 */
@VeridgerKind("UNIT")
class AttachmentStoreBranchTest {

    private StoreFixture fixture;
    private AttachmentStore store;

    @BeforeEach
    void setUp() {
        fixture = StoreFixture.create();
        store = fixture.store();
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0567")
    @Test
    @DisplayName("AttachmentStore handles null and managed locations, pending folders, unmanaged roots, and full disk")
    void locationSelectionPendingAndDiskSpaceBranches() {
        assertThat(store.at(null)).isSameAs(store);

        // Pending managed location does not exist yet: prepare, list, and listQuarantined are safe no-ops
        Path managedDir = fixture.properties().locationsDirectory().resolve("pending-a");
        AttachmentStore managed = store.at(managedDir.toString());
        managed.prepare();
        assertThat(managedDir).doesNotExist();
        assertThat(managed.list()).isEmpty();
        assertThat(managed.listQuarantined()).isEmpty();

        // requireDiskSpace on managed location creates locations/, the managed dir, and orphans/
        managed.requireDiskSpace(0L);
        assertThat(managedDir).isDirectory();
        assertThat(managedDir.resolve("orphans")).isDirectory();

        // Excessive requested bytes trigger ARTIFACT_STORAGE_FULL with byte details
        assertThatThrownBy(() -> managed.requireDiskSpace(Long.MAX_VALUE))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_STORAGE_FULL);
                    assertThat(e.details()).containsKeys("requestedBytes", "usableBytes", "marginBytes");
                });

        // Unmanaged location outside locationsDirectory requires existing directory
        Path missingUnmanaged = fixture.root().resolve("unmanaged-missing");
        AttachmentStore unmanaged = store.at(missingUnmanaged.toString());
        assertThatThrownBy(unmanaged::prepare)
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThatThrownBy(unmanaged::list)
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        assertThatThrownBy(unmanaged::listQuarantined)
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0569")
    @Test
    @DisplayName("AttachmentStore handles lock contention, concurrent finish inside lock, and channel io failures")
    void lockContentionConcurrentFinishAndIoFailureBranches() throws IOException {
        PrivateFiles mockFiles = mock(PrivateFiles.class);
        AttachmentStore mockedStore = AttachmentStore.create(fixture.properties(), mockFiles, fixture.keys(),
                fixture.cipher());
        StorageKey key = fixture.storageKeys().next();
        byte[] chunk = "abc".getBytes(StandardCharsets.UTF_8);
        Sha256 chunkSha = Sha256.ofBytes(chunk);

        // tryLock returning null on append -> ARTIFACT_BUSY
        FileChannel nullLockChannel = mock(FileChannel.class);
        when(nullLockChannel.tryLock(anyLong(), anyLong(), anyBoolean())).thenReturn(null);
        when(mockFiles.openReadWrite(any())).thenReturn(nullLockChannel);
        assertThatThrownBy(() -> mockedStore.append(key, fixture.keyId(), 0L, 0L, chunk, chunkSha))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_BUSY));

        // tryLock returning null on finish -> ARTIFACT_BUSY
        assertThatThrownBy(() -> mockedStore.finish(key, fixture.keyId(), 0L, 0L, 0L, Sha256.ofBytes(new byte[0])))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_BUSY));

        // openExistingReadWrite throwing NoSuchFileException -> ARTIFACT_CORRUPTED with NoSuchFileException cause preserved
        StorageKey missingKey = fixture.storageKeys().next();
        when(mockFiles.openExistingReadWrite(fixture.fileOf(missingKey))).thenThrow(new NoSuchFileException("reaped"));
        assertThatThrownBy(() -> mockedStore.append(missingKey, fixture.keyId(), 10L, 1L, chunk, chunkSha))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED);
                    assertThat(e.getCause()).isInstanceOf(NoSuchFileException.class);
                });

        // IOException from openReadWrite on append -> ARTIFACT_STORAGE_IO_ERROR
        when(mockFiles.openReadWrite(any())).thenThrow(new IOException("disk write error"));
        assertThatThrownBy(() -> mockedStore.append(key, fixture.keyId(), 0L, 0L, chunk, chunkSha))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        // IOException from openReadWrite on finish -> ARTIFACT_STORAGE_IO_ERROR
        assertThatThrownBy(() -> mockedStore.finish(key, fixture.keyId(), 0L, 0L, 0L, Sha256.ofBytes(new byte[0])))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        // Concurrent finish between probe and lock: probe sees unsealed length, lock channel sees sealed end mark
        Written written = fixture.write(fixture.keyId(), chunk);
        Path realFile = fixture.fileOf(written.key());
        long fullSize = Files.size(realFile);
        long bodySize = fullSize - SegmentCipher.OVERHEAD;

        FileChannel shortProbe = mock(FileChannel.class);
        when(shortProbe.size()).thenReturn(bodySize);
        when(mockFiles.openRead(realFile)).thenReturn(shortProbe);
        when(mockFiles.openExistingReadWrite(realFile)).thenAnswer(_ -> {
            org.veridger.files.FileModes.makeWritable(realFile);
            return FileChannel.open(realFile, StandardOpenOption.READ, StandardOpenOption.WRITE);
        });
        long finishedSize = mockedStore.finish(written.key(), fixture.keyId(), bodySize, 1L, chunk.length, chunkSha);
        assertThat(finishedSize).isEqualTo(fullSize);

        // A chunk that another request appended and has not recorded yet, seen inside the lock -> ARTIFACT_INCOMPLETE
        StorageKey tailKey = fixture.storageKeys().next();
        long s1 = store.append(tailKey, fixture.keyId(), 0L, 0L, chunk, chunkSha);
        Path tailFile = fixture.fileOf(tailKey);
        assertThat(store.append(tailKey, fixture.keyId(), s1, 1L, chunk, chunkSha)).isGreaterThan(s1);
        FileChannel exactProbe = mock(FileChannel.class);
        when(exactProbe.size()).thenReturn(s1);
        when(mockFiles.openRead(tailFile)).thenReturn(exactProbe);
        when(mockFiles.openExistingReadWrite(tailFile))
                .thenAnswer(_ -> FileChannel.open(tailFile, StandardOpenOption.READ, StandardOpenOption.WRITE));
        assertThatThrownBy(() -> mockedStore.finish(tailKey, fixture.keyId(), s1, 1L, chunk.length, chunkSha))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_INCOMPLETE));

        // Truncation detected inside lock (size < storedBytes) -> ARTIFACT_CORRUPTED
        FileChannel truncatedInsideLock = mock(FileChannel.class);
        FileLock mockLock = mock(FileLock.class);
        when(truncatedInsideLock.tryLock(anyLong(), anyLong(), anyBoolean())).thenReturn(mockLock);
        when(truncatedInsideLock.size()).thenReturn(0L);
        when(mockFiles.openRead(tailFile)).thenReturn(exactProbe);
        when(mockFiles.openExistingReadWrite(tailFile)).thenReturn(truncatedInsideLock);
        assertThatThrownBy(() -> mockedStore.finish(tailKey, fixture.keyId(), s1, 1L, chunk.length, chunkSha))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0568")
    @Test
    @DisplayName("AttachmentStore stream, read, verify, and rekey handle io errors, segment bounds, and partial reads")
    void streamReadVerifyRekeyAndFolderEdgeBranches() throws IOException {
        Written multi = fixture.write(fixture.keyId(),
                "0123456789".getBytes(StandardCharsets.UTF_8),
                "abcdefghij".getBytes(StandardCharsets.UTF_8),
                "klmnopqrst".getBytes(StandardCharsets.UTF_8));
        // Read window that skips segment 0, spans the segments 1 and 2, and skips trailing bytes
        Page middle = store.read(multi.key(), fixture.keyId(), 12L, 12);
        assertThat(middle.data()).isEqualTo("cdefghijklmn".getBytes(StandardCharsets.UTF_8));
        assertThat(middle.totalSize()).isEqualTo(30L);

        Content verified = store.verify(multi.key(), fixture.keyId());
        assertThat(verified.sizeBytes()).isEqualTo(30L);
        assertThat(verified.sha256()).isEqualTo(Sha256.ofBytes(multi.plain()));

        // Corrupted segment length headers: too small, too large, and extending past file size
        StorageKey smallLenKey = fixture.storageKeys().next();
        Path smallLenFile = fixture.fileOf(smallLenKey);
        Files.createDirectories(smallLenFile.getParent());
        Files.write(smallLenFile, ByteBuffer.allocate(8).putInt(4).putInt(0).array());
        assertThatThrownBy(() -> store.stream(smallLenKey, fixture.keyId(), new ByteArrayOutputStream()))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));

        StorageKey hugeLenKey = fixture.storageKeys().next();
        Path hugeLenFile = fixture.fileOf(hugeLenKey);
        Files.createDirectories(hugeLenFile.getParent());
        Files.write(hugeLenFile, ByteBuffer.allocate(8).putInt(AttachmentProperties.CHUNK_BYTES + 1024).putInt(0).array());
        assertThatThrownBy(() -> store.read(hugeLenKey, fixture.keyId(), 0L, 10))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));

        StorageKey overflowLenKey = fixture.storageKeys().next();
        Path overflowLenFile = fixture.fileOf(overflowLenKey);
        Files.createDirectories(overflowLenFile.getParent());
        Files.write(overflowLenFile, ByteBuffer.allocate(SegmentCipher.OVERHEAD)
                .putInt(SegmentCipher.IV_BYTES + SegmentCipher.TAG_BYTES + 10).array());
        assertThatThrownBy(() -> store.verify(overflowLenKey, fixture.keyId()))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));

        // Mocked PrivateFiles IOException on openRead, channel.size, and channel.read
        Path realPath = fixture.fileOf(multi.key());
        AttachmentStore failingStore = storeOpening(realPath, _ -> {
            throw new IOException("open failed");
        });
        assertThatThrownBy(() -> failingStore.stream(multi.key(), fixture.keyId(), new ByteArrayOutputStream()))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        assertThatThrownBy(() -> failingStore.read(multi.key(), fixture.keyId(), 0L, 10))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        assertThatThrownBy(() -> failingStore.verify(multi.key(), fixture.keyId()))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        // stream channel.size() IOException and readBody IOException and EOF (-1) during readFully
        try (FileChannel badSizeCh = mock(FileChannel.class)) {
            when(badSizeCh.size()).thenThrow(new IOException("size failed"));
            AttachmentStore withoutSize = storeOpening(realPath, _ -> badSizeCh);
            assertThatThrownBy(() -> withoutSize.stream(multi.key(), fixture.keyId(), new ByteArrayOutputStream()))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        }

        try (FileChannel badReadCh = mock(FileChannel.class)) {
            when(badReadCh.size()).thenReturn(100L);
            when(badReadCh.read(any(ByteBuffer.class), anyLong())).thenThrow(new IOException("read failed"));
            AttachmentStore unreadable = storeOpening(realPath, _ -> badReadCh);
            assertThatThrownBy(() -> unreadable.stream(multi.key(), fixture.keyId(), new ByteArrayOutputStream()))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        }

        try (FileChannel eofCh = mock(FileChannel.class)) {
            when(eofCh.size()).thenReturn(100L);
            when(eofCh.read(any(ByteBuffer.class), anyLong())).thenReturn(-1);
            AttachmentStore cutShort = storeOpening(realPath, _ -> eofCh);
            assertThatThrownBy(() -> cutShort.stream(multi.key(), fixture.keyId(), new ByteArrayOutputStream()))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_CORRUPTED));
        }

        // rekey IOException during openRead cleans up target and throws ARTIFACT_STORAGE_IO_ERROR
        String newKeyId = fixture.newKey();
        StorageKey rekeyTarget = fixture.storageKeys().next();
        assertThatThrownBy(() -> failingStore.rekey(multi.key(), fixture.keyId(), rekeyTarget, newKeyId))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        // rekey when cleanup remove() also fails (target path replaced with non-empty directory) records suppressed error
        StorageKey dirTarget = fixture.storageKeys().next();
        Path dirTargetPath = fixture.fileOf(dirTarget);
        Files.createDirectories(dirTargetPath);
        Files.writeString(dirTargetPath.resolve("blocker"), "keep");
        assertThatThrownBy(() -> failingStore.rekey(multi.key(), fixture.keyId(), dirTarget, newKeyId))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR);
                    assertThat(e.getCause()).isNotNull();
                    assertThat(e.getCause().getSuppressed()).isNotEmpty();
                });

        // remove on non-empty directory -> ARTIFACT_STORAGE_IO_ERROR
        assertThatThrownBy(() -> store.remove(dirTarget))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
        org.veridger.files.FileModes.apply(dirTargetPath, org.veridger.files.FileModes.PRIVATE_DIRECTORY);
        Files.deleteIfExists(dirTargetPath.resolve("blocker"));
        Files.deleteIfExists(dirTargetPath);

        // restore no-op when quarantined file does not exist
        StorageKey missingRestore = fixture.storageKeys().next();
        store.restore(missingRestore);
        assertThat(store.exists(missingRestore)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0570")
    @Test
    @DisplayName("PrivateFiles enforces file kind checks, directory creation errors, and file system protection lookups")
    void privateFilesBranches(@TempDir Path temp) throws IOException {
        PrivateFiles pf = new PrivateFiles(ServiceAccounts.DEFAULT);

        // ensureDirectory creates missing nested directory and succeeds on existing directory
        Path nested = temp.resolve("parent").resolve("child");
        pf.ensureDirectory(nested);
        assertThat(nested).isDirectory();
        pf.ensureDirectory(nested);

        // createFile, openReadWrite on existing file, openExistingReadWrite, openRead
        Path regular = nested.resolve("data.bin");
        pf.createFile(regular);
        try (FileChannel ch = pf.openReadWrite(regular)) {
            assertThat(ch.isOpen()).isTrue();
        }
        try (FileChannel ch = pf.openExistingReadWrite(regular)) {
            assertThat(ch.isOpen()).isTrue();
        }
        try (FileChannel ch = pf.openRead(regular)) {
            assertThat(ch.isOpen()).isTrue();
        }

        // openExistingReadWrite on missing path throws NoSuchFileException
        Path missing = nested.resolve("absent.bin");
        assertThatThrownBy(() -> {
            try (FileChannel ignored = pf.openExistingReadWrite(missing)) {
                assertThat(ignored.isOpen()).isTrue();
            }
        }).isInstanceOf(NoSuchFileException.class).hasMessage(missing.toString());

        // openRead on missing path and on directory -> ARTIFACT_STORAGE_UNSAFE
        assertThatThrownBy(() -> {
            try (FileChannel ignored = pf.openRead(missing)) {
                assertThat(ignored.isOpen()).isTrue();
            }
        })
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThatThrownBy(() -> {
            try (FileChannel ignored = pf.openRead(nested)) {
                assertThat(ignored.isOpen()).isTrue();
            }
        })
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));

        // requireDirectory on a path under a regular file -> ARTIFACT_STORAGE_UNSAFE
        assertThatThrownBy(() -> pf.requireDirectory(regular.resolve("under-file")))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));

        // ensureDirectory when parent is a regular file -> IOException wrapped as ARTIFACT_STORAGE_IO_ERROR
        assertThatThrownBy(() -> pf.ensureDirectory(regular.resolve("impossible-child")))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        // a file whose attributes cannot be read -> ARTIFACT_STORAGE_IO_ERROR
        Path unreadable = new FaultFileSystem(regular.getFileSystem())
                .failing(FaultFileSystem.Operation.READ_ATTRIBUTES, regular::equals).wrap(regular);
        assertThatThrownBy(() -> pf.requireFile(unreadable))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        // attributesFor on a volume with neither POSIX permissions nor ACLs -> ARTIFACT_STORAGE_UNSAFE
        try (InMemoryFileSystem other = new InMemoryFileSystem(Set.of("basic"))) {
            Path otherPath = folderOn(other);
            assertThatThrownBy(() -> pf.attributesFor(otherPath, true))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        }

        // attributesFor on a POSIX volume returns attributes for both directory and file
        try (InMemoryFileSystem posix = new InMemoryFileSystem(Set.of("posix"))) {
            Path posixPath = folderOn(posix);
            assertThat(pf.attributesFor(posixPath, true)).isNotEmpty();
            assertThat(pf.attributesFor(posixPath, false)).isNotEmpty();
        }

        // requireDirectory on missing path preserves NoSuchFileException cause
        Path missingDir = temp.resolve("does-not-exist-dir");
        assertThatThrownBy(() -> pf.requireDirectory(missingDir))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                    assertThat(e.getCause()).isInstanceOf(NoSuchFileException.class);
                });

        // attributesFor on an ACL volume: processUser principal not found and IO failure
        UserPrincipalLookupService lookup = mock(UserPrincipalLookupService.class);
        try (InMemoryFileSystem acl = new InMemoryFileSystem(Set.of("acl")).withUserLookup(lookup)) {
            Path aclPath = folderOn(acl);
            doThrow(new UserPrincipalNotFoundException("nobody")).when(lookup).lookupPrincipalByName(anyString());
            assertAccountNotFound(pf, aclPath, false);
            doThrow(new IOException("lookup io error")).when(lookup).lookupPrincipalByName(anyString());
            assertAccountLookupFailed(pf, aclPath, false);

            // On ACL-capable host file systems, exercise serviceAccount principal lookup failures too
            if (FileKind.of(temp) == FileKind.ACL) {
                UserPrincipal processPrincipal = mock(UserPrincipal.class);
                doReturn(processPrincipal)
                        .doThrow(new UserPrincipalNotFoundException("service"))
                        .when(lookup).lookupPrincipalByName(anyString());
                assertAccountNotFound(pf, aclPath, true);
                doReturn(processPrincipal)
                        .doThrow(new IOException("service lookup error"))
                        .when(lookup).lookupPrincipalByName(anyString());
                assertAccountLookupFailed(pf, aclPath, true);
            }
        }
    }

    private static void assertAccountNotFound(PrivateFiles files, Path path, boolean directory) {
        assertThatThrownBy(() -> files.attributesFor(path, directory))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                    assertThat(e.getCause()).isInstanceOf(UserPrincipalNotFoundException.class);
                });
    }

    private static void assertAccountLookupFailed(PrivateFiles files, Path path, boolean directory) {
        assertThatThrownBy(() -> files.attributesFor(path, directory))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));
    }

    /** A store over the files of the fixture whose opening of {@code path} for reading is answered by {@code opening}. */
    private AttachmentStore storeOpening(Path path, Answer<FileChannel> opening) throws IOException {
        PrivateFiles files = mock(PrivateFiles.class);
        when(files.openRead(path)).thenAnswer(opening);
        return AttachmentStore.create(fixture.properties(), files, fixture.keys(), fixture.cipher());
    }

    /** A folder on the in-memory volume. */
    private static Path folderOn(InMemoryFileSystem files) {
        Path folder = files.path("/attachments");
        files.add(folder, true);
        return folder;
    }
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8617")
    @Test
    @DisplayName("a second request for the only chunk of a file that the first one has finished meanwhile is a chunk conflict, "
            + "not a failure of the storage")
    void theLaterOfTwoRequestsForTheOnlyChunkIsAConflict() throws Exception {
        StorageKey key = fixture.storageKeys().next();
        byte[] chunk = "abc".getBytes(StandardCharsets.UTF_8);
        Sha256 chunkSha = Sha256.ofBytes(chunk);
        CountDownLatch planned = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);

        try (ExecutorService second = Executors.newSingleThreadExecutor()) {
            // it planned with no byte recorded, and reaches the file only after the first request has closed it
            Future<Long> late = second.submit(() -> {
                planned.countDown();
                finished.await();
                return store.append(key, fixture.keyId(), 0L, 0L, chunk, chunkSha);
            });
            planned.await();
            try {
                long stored = store.append(key, fixture.keyId(), 0L, 0L, chunk, chunkSha);
                store.finish(key, fixture.keyId(), stored, 1L, chunk.length, chunkSha);
            } finally {
                finished.countDown();
            }

            assertThatThrownBy(late::get).cause().isInstanceOfSatisfying(ConflictException.class,
                    e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8618")
    @Test
    @DisplayName("a finish whose file another finish closed between its look and its open is told to come again")
    void aFinishThatFindsTheFileClosedAtItsOpenIsBusy() throws IOException {
        PrivateFiles mockFiles = mock(PrivateFiles.class);
        AttachmentStore mockedStore = AttachmentStore.create(fixture.properties(), mockFiles, fixture.keys(),
                fixture.cipher());
        byte[] chunk = "abc".getBytes(StandardCharsets.UTF_8);
        Written written = fixture.write(fixture.keyId(), chunk);
        Path file = fixture.fileOf(written.key());
        long bodySize = Files.size(file) - SegmentCipher.OVERHEAD;
        FileChannel before = mock(FileChannel.class);
        when(before.size()).thenReturn(bodySize);
        when(mockFiles.openRead(file)).thenReturn(before).thenAnswer(_ -> FileChannel.open(file, StandardOpenOption.READ));
        when(mockFiles.openExistingReadWrite(file)).thenThrow(new AccessDeniedException(file.toString()));

        assertThatThrownBy(() -> mockedStore.finish(written.key(), fixture.keyId(), bodySize, 1L, chunk.length,
                Sha256.ofBytes(chunk)))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_BUSY));
    }
}
