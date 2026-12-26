// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.support.AttachmentSettings;
import org.veridger.application.support.StoreFixture;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/**
 * (d): a file that is moved to a name that exists is never put over the file of that name; the move fails and both files
 * stay as they were. {@code StandardCopyOption.ATOMIC_MOVE} does not say it: "if the target file exists then it is implementation
 * specific if the existing file is replaced or this method fails" (the JDK documentation of {@code Files.move}); the Windows
 * provider and the rename of Linux both replace it, so the comment "a name that exists is never overwritten" was true of neither.
 */
@VeridgerKind("UNIT")
class AttachmentStoreMoveTest {

    private static final byte[] FIRST = "the file that was quarantined".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECOND = "the file that is in its place now".getBytes(StandardCharsets.UTF_8);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0815")
    @Test
    @DisplayName("restoring a quarantined file to a name that exists fails and replaces nothing")
    void aMoveNeverReplacesAFileOfThatName() throws Exception {
        StorageKey key = fixture.storageKeys().next();
        store.append(key, fixture.keyId(), 0, 0, FIRST, Sha256.ofBytes(FIRST));
        store.quarantine(key);
        // a file of the same name is in its place now (the key is the same, the bytes are others)
        store.append(key, fixture.keyId(), 0, 0, SECOND, Sha256.ofBytes(SECOND));
        byte[] inPlace = Files.readAllBytes(fixture.fileOf(key));

        assertThatThrownBy(() -> store.restore(key)).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR));

        assertThat(Files.readAllBytes(fixture.fileOf(key))).as("the file in its place is the one it was").isEqualTo(inPlace);
        assertThat(store.listQuarantined()).as("the quarantined file is still there").hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7086")
    @Test
    @DisplayName("a file that takes the name between the look and the move is not replaced")
    void aMoveNeverReplacesAFileThatAppears() {
        StorageKey key = fixture.storageKeys().next();
        store.append(key, fixture.keyId(), 0, 0, FIRST, Sha256.ofBytes(FIRST));
        store.quarantine(key);
        Path place = fixture.fileOf(key);
        FaultFileSystem racing = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.MOVE, _ -> {
            try {
                Files.write(place, SECOND);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return false;
        });
        AttachmentStore raced = AttachmentStore.create(
                AttachmentSettings.properties(racing.wrap(fixture.properties().directory()), fixture.properties().keyDirectory(),
                        fixture.keyId()), fixture.files(), fixture.keys(), fixture.cipher());

        assertThatThrownBy(() -> raced.restore(key)).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR);
            assertThat(failure.args()).containsExactly("FileAlreadyExistsException");
        });

        assertThat(place).hasBinaryContent(SECOND);
        assertThat(store.listQuarantined()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0816")
    @Test
    @DisplayName("a move to a name that is free works as before: quarantine and restore")
    void aMoveToAFreeNameWorks() throws Exception {
        StorageKey key = fixture.storageKeys().next();
        store.append(key, fixture.keyId(), 0, 0, FIRST, Sha256.ofBytes(FIRST));
        byte[] before = Files.readAllBytes(fixture.fileOf(key));

        store.quarantine(key);
        assertThat(store.exists(key)).isFalse();
        store.restore(key);

        assertThat(store.exists(key)).isTrue();
        assertThat(Files.readAllBytes(fixture.fileOf(key))).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7087")
    @Test
    @DisplayName("a folder of the storage or the quarantine that is a link or a junction is never listed, emptied or written "
            + "through: the files behind it stay where they are")
    void aLinkedFolderOfTheStorageIsNeverFollowed() throws Exception {
        Path outside = Files.createDirectories(fixture.root().resolve("outside"));
        StorageKey key = fixture.storageKeys().next();
        Path victim = Files.write(outside.resolve(key.hex()), FIRST);
        Path shard = fixture.properties().directory().resolve(key.folder());
        assertThat(shard).doesNotExist();
        DirectoryLinks.createDirectoryLink(shard, outside);

        assertThat(store.list()).as("a linked folder is not a folder of the storage").isEmpty();
        assertThatThrownBy(() -> store.remove(key)).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThatThrownBy(() -> store.quarantine(key)).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThat(victim).exists();

        Path quarantine = fixture.properties().directory().resolve("orphans");
        if (Files.exists(quarantine)) {
            Files.delete(quarantine);
        }
        Files.delete(shard);
        DirectoryLinks.createDirectoryLink(quarantine, outside);
        assertThatThrownBy(() -> store.listQuarantined()).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThatThrownBy(() -> store.purgeQuarantine(_ -> true)).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThat(victim).exists();
        Files.delete(quarantine);
    }
}
