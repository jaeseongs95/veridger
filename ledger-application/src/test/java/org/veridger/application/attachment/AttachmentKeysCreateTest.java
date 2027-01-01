// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.application.support.TestBeans;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;

/** A new key file is written in full by the handle that made it, or not left behind. */
@VeridgerKind("UNIT")
class AttachmentKeysCreateTest {

    @TempDir
    Path temp;

    private Path keyFolder;
    private final FaultFileSystem faults = new FaultFileSystem(FileSystems.getDefault());

    @BeforeEach
    void makeTheKeyFolder() throws IOException {
        keyFolder = Files.createDirectory(temp.resolve("keys"));
    }

    private AttachmentKeys keysIn(Path folder, SecureRandom random) {
        return keys(temp.resolve("att"), folder, random);
    }

    private static AttachmentKeys keys(Path storage, Path folder, SecureRandom random, Path... selectable) {
        return keys(storage, folder, random, List::of, selectable);
    }

    private static AttachmentKeys keys(Path storage, Path folder, SecureRandom random, AttachmentKeys.UploadPlaces places,
            Path... selectable) {
        AttachmentProperties properties = new AttachmentProperties(storage, folder, "key-a",
                DataSize.ofMegabytes(1), DataSize.ofMegabytes(2), DataSize.ofMegabytes(4), DataSize.ofBytes(0),
                Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofMinutes(1), List.of(selectable));
        return TestBeans.assemble(AttachmentKeys.class, List.of(properties, ServiceAccounts.DEFAULT, random, places));
    }

    private static boolean isInTheKeyFolder(Path path) {
        return path.getParent() != null && path.getParent().endsWith("keys");
    }

    private List<String> namesInTheKeyFolder() throws IOException {
        return namesIn(keyFolder);
    }

    private void refusedWith(InfrastructureCode code, String argument) throws IOException {
        AttachmentKeys keys = keysIn(faults.wrap(keyFolder), new SecureRandom());
        assertThatThrownBy(keys::create).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.args()).singleElement().asString().startsWith(argument);
        });
        assertThat(namesInTheKeyFolder()).as("nothing is left in the key folder").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7610")
    @Test
    @DisplayName("a key file that cannot be made, or whose protection cannot be looked at, is not left, and the failure names no key")
    void anUnwrittenKeyFileIsNotLeft() throws IOException {
        faults.failing(Operation.WRITE, AttachmentKeysCreateTest::isInTheKeyFolder);
        refusedWith(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR, "IOException");

        faults.failing(Operation.WRITE, _ -> false)
                .failing(Operation.READ_ATTRIBUTES, AttachmentKeysCreateTest::isInTheKeyFolder);
        refusedWith(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR, "IOException");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7611")
    @Test
    @DisplayName("a new key file that stays readable by another account is refused before the key is written, and is not left")
    void anExposedKeyFileIsNotLeft() throws IOException {
        faults.exposed(AttachmentKeysCreateTest::isInTheKeyFolder);

        refusedWith(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE, "newly created path is exposed: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7612")
    @Test
    @DisplayName("a file of another account that takes the path of the new key file never gets the key")
    void theKeyNeverGoesToAnotherFile() throws IOException {
        Path foreign = Files.writeString(temp.resolve("foreign"), "of another account");
        Predicate<Path> secondOpen = FaultFileSystem.nth(2, AttachmentKeysCreateTest::isInTheKeyFolder);
        // the first open makes the file; right before a second one by its path the other file stands there
        faults.failing(Operation.WRITE, path -> {
            if (secondOpen.test(path)) {
                standIn(path, foreign);
            }
            return false;
        });

        String keyId = keysIn(faults.wrap(keyFolder), new SecureRandom()).create();

        assertThat(foreign).hasContent("of another account");
        assertThat(namesInTheKeyFolder()).containsExactly(keyId);
        assertThat(keysIn(keyFolder, new SecureRandom()).byId(keyId).secret().getEncoded()).hasSize(32);
    }

    private static void standIn(Path path, Path foreign) {
        try {
            Files.delete(path);
            Files.createLink(path, foreign);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7613")
    @Test
    @DisplayName("a key file that exists is never written over by a new key of the same id")
    void anExistingKeyIsKept() throws IOException {
        // the same key id every time, another key every time
        AttachmentKeys keys = keysIn(keyFolder, new SecureRandom() {
            @Serial
            private static final long serialVersionUID = 1L;
            private byte key;

            @Override
            public void nextBytes(byte[] bytes) {
                Arrays.fill(bytes, bytes.length == 32 ? ++key : 0);
            }
        });
        String keyId = keys.create();
        byte[] first = Files.readAllBytes(keyFolder.resolve(keyId));

        assertThatThrownBy(keys::create).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR);
            assertThat(failure).hasCauseInstanceOf(FileAlreadyExistsException.class);
        });

        assertThat(Files.readAllBytes(keyFolder.resolve(keyId))).isEqualTo(first);
        assertThat(namesInTheKeyFolder()).containsExactly(keyId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7614")
    @Test
    @DisplayName("a key folder that the owner set as a link gets the key in the folder it leads to")
    void aLinkedKeyFolderIsUsed() throws IOException {
        Path link = temp.resolve("linked-keys");
        DirectoryLinks.createDirectoryLink(link, keyFolder);
        try {
            String keyId = keysIn(link, new SecureRandom()).create();

            assertThat(namesInTheKeyFolder()).containsExactly(keyId);
        } finally {
            Files.deleteIfExists(link);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8036")
    @Test
    @DisplayName("a key folder that leads into the folder of the files is refused: no key is made there and none is read from there")
    void aKeyFolderThatLeadsIntoTheStorageIsRefused() throws IOException {
        Path storage = Files.createDirectory(temp.resolve("att"));
        Path inside = Files.createDirectory(storage.resolve("keys"));
        String keyId = keysIn(keyFolder, new SecureRandom()).create();
        Files.copy(keyFolder.resolve(keyId), inside.resolve(keyId));
        for (Path target : List.of(inside, storage)) {
            Path link = temp.resolve("linked-keys");
            DirectoryLinks.createDirectoryLink(link, target);
            try {
                AttachmentKeys keys = keysIn(link, new SecureRandom());

                refusedAsInTheStorage(keys::create);
                assertThat(namesIn(target)).as("no key is made in %s", target)
                        .containsExactly(target.equals(inside) ? keyId : "keys");
            } finally {
                Files.deleteIfExists(link);
            }
        }

        Path link = temp.resolve("linked-keys");
        DirectoryLinks.createDirectoryLink(link, inside);
        try {
            refusedAsInTheStorage(() -> keysIn(link, new SecureRandom()).byId(keyId));
        } finally {
            Files.deleteIfExists(link);
        }
        assertThat(keysIn(keyFolder, new SecureRandom()).byId(keyId).id()).as("a folder outside the storage").isEqualTo(keyId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8138")
    @Test
    @DisplayName("a key folder that is still to be made is refused where it would come to stand in a folder for the files, behind a link "
            + "too, and nothing is made")
    void aMissingKeyFolderInTheStorageIsRefusedBeforeItIsMade() throws IOException {
        Path storage = Files.createDirectory(temp.resolve("att"));
        Path real = Files.createDirectory(temp.resolve("real"));
        Path selectable = Files.createDirectory(temp.resolve("selectable"));
        Path toStorage = temp.resolve("to-storage");
        Path toReal = temp.resolve("to-real");
        DirectoryLinks.createDirectoryLink(toStorage, storage);
        DirectoryLinks.createDirectoryLink(toReal, real);
        try {
            refusedAsInTheStorage(keysIn(toStorage.resolve("keys"), new SecureRandom())::create);
            // the storage is not there either: both would be made behind the link
            refusedAsInTheStorage(keys(toReal.resolve("att"), real.resolve("att").resolve("keys"), new SecureRandom())::create);
            refusedAsInTheStorage(keys(storage, selectable.resolve("keys"), new SecureRandom(), selectable)::create);

            assertThat(storage).isEmptyDirectory();
            assertThat(real).isEmptyDirectory();
            assertThat(selectable).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(toStorage);
            Files.deleteIfExists(toReal);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8139")
    @Test
    @DisplayName("a start is refused while the key folder is in a folder that uploads were sent to, and goes on once it is in none")
    void aStartWithTheKeysInAnEarlierPlaceIsRefused() throws IOException {
        AttachmentKeys keys = keysIn(keyFolder, new SecureRandom());
        String keyId = keys.create();
        Files.move(keyFolder.resolve(keyId), keyFolder.resolve("key-a"));

        refusedAsInTheStorage(() -> keys.requirePresent(List.of(), List.of(temp.resolve("earlier"), temp)));

        assertThatCode(() -> keys.requirePresent(List.of(), List.of(temp.resolve("earlier")))).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8398")
    @Test
    @DisplayName("a key in a folder that the owner can select for the files is not read, directly or behind a link, and a start "
            + "with such a key folder is refused; a key folder outside them is read")
    void aKeyInASelectableFolderIsNotRead() throws IOException {
        Path storage = Files.createDirectory(temp.resolve("att"));
        Path selectable = Files.createDirectory(temp.resolve("selectable"));
        Path inside = Files.createDirectory(selectable.resolve("keys"));
        String keyId = keysIn(keyFolder, new SecureRandom()).create();
        Files.copy(keyFolder.resolve(keyId), inside.resolve(keyId));
        Files.copy(keyFolder.resolve(keyId), inside.resolve("key-a"));

        refusedAsInTheStorage(() -> keys(storage, inside, new SecureRandom(), selectable).byId(keyId));
        refusedAsInTheStorage(() -> keys(storage, inside, new SecureRandom(), selectable).requirePresent(List.of(keyId), List.of()));
        Path link = temp.resolve("linked-keys");
        DirectoryLinks.createDirectoryLink(link, inside);
        try {
            refusedAsInTheStorage(() -> keys(storage, link, new SecureRandom(), selectable).byId(keyId));
        } finally {
            Files.deleteIfExists(link);
        }
        assertThat(keys(storage, keyFolder, new SecureRandom(), selectable).byId(keyId).id()).isEqualTo(keyId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8425")
    @Test
    @DisplayName("a key file that is a link into a folder that uploads were sent to or that can be selected is not read, by id "
            + "or at a start")
    void aKeyFileThatLeadsIntoAPlaceForFilesIsRefused() throws IOException {
        Path storage = Files.createDirectory(temp.resolve("att"));
        Path place = Files.createDirectory(temp.resolve("place"));
        Path selectable = Files.createDirectory(temp.resolve("selectable"));
        String keyId = keysIn(keyFolder, new SecureRandom()).create();
        for (Path folder : List.of(place, selectable)) {
            Path outside = Files.copy(keyFolder.resolve(keyId), folder.resolve("key-a"));
            Path file = keyFolder.resolve("key-a");
            assumeTrue(BroadAccess.link(file, outside), "no symbolic links on this host");
            try {
                AttachmentKeys keys = keys(storage, keyFolder, new SecureRandom(), () -> List.of(place), selectable);

                refusedAsInTheStorage(() -> keys.byId("key-a"));
                refusedAsInTheStorage(() -> keys.requirePresent(List.of(), List.of(place)));
            } finally {
                Files.delete(file);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWI01")
    @Test
    @DisplayName("a key folder in a folder that uploads were sent to gets no new key")
    void aKeyFolderInAPlaceForFilesGetsNoNewKey() throws IOException {
        Path storage = Files.createDirectory(temp.resolve("att"));
        Path place = Files.createDirectory(temp.resolve("place"));

        Path inPlace = place.resolve("keys");
        refusedAsInTheStorage(keys(storage, inPlace, new SecureRandom(), () -> List.of(place))::create);
        assertThat(inPlace).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWI02")
    @Test
    @DisplayName("a key folder that is a link into a folder that uploads were sent to or that can be selected is not read, by id "
            + "or at a start")
    void aKeyFolderThatLeadsIntoAPlaceForFilesIsRefused() throws IOException {
        Path storage = Files.createDirectory(temp.resolve("att"));
        Path place = Files.createDirectory(temp.resolve("place"));
        Path selectable = Files.createDirectory(temp.resolve("selectable"));
        String keyId = keysIn(keyFolder, new SecureRandom()).create();
        for (Path folder : List.of(place, selectable)) {
            Path inside = Files.createDirectory(folder.resolve("keys"));
            Files.copy(keyFolder.resolve(keyId), inside.resolve("key-a"));
            Path link = temp.resolve("linked-" + folder.getFileName());
            DirectoryLinks.createDirectoryLink(link, inside);
            try {
                AttachmentKeys keys = keys(storage, link, new SecureRandom(), () -> List.of(place), selectable);

                refusedAsInTheStorage(() -> keys.byId("key-a"));
                refusedAsInTheStorage(() -> keys.requirePresent(List.of(), List.of(place)));
            } finally {
                Files.deleteIfExists(link);
            }
        }
    }

    private static List<String> namesIn(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }

    private static void refusedAsInTheStorage(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
            assertThat(failure.args()).containsExactly(PrivateFiles.KEYS_IN_STORAGE);
        });
    }
}
