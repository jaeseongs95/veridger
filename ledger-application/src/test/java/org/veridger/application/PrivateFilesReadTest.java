// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentKeys.Key;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.support.AttachmentSettings;
import org.veridger.application.support.StoreFixture;
import org.veridger.application.support.StoreFixture.Written;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;

/**
 * Read rules for secret attachment files in the personal
 * edition. The key folder, the key files, the storage folder and its files are read and used when other accounts may reach them, and
 * when they are reached through a link; a path that is not a regular file (not a folder where a folder belongs) or an empty key file
 * is refused; what the product creates is still owner-only. No database: the storage is built by hand on a temporary folder.
 *
 * <p>The owner of an existing file that is not the process account cannot be set without a privilege, so the case "another owner"
 * has no test here: the code no longer reads the owner, and the absence of the check is the rule (SFR-001 names the limit).
 */
@VeridgerKind("UNIT")
class PrivateFilesReadTest {

    private StoreFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = StoreFixture.create();
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1458")
    @Test
    @DisplayName("SFR-001: a key folder, a key file, a storage folder and its files that other accounts may reach are read and written: the key is returned, the start check passes, an upload is stored and read (no refusal for broad permissions)")
    void sfr001_broadAccessIsNotRefused() throws Exception {
        Path keyDirectory = fixture.properties().keyDirectory();
        Path keyFile = keyDirectory.resolve(fixture.keyId());
        Path directory = fixture.properties().directory();
        assumeTrue(BroadAccess.supported(keyFile), "the file system has neither POSIX permissions nor ACLs");
        Written first = fixture.write(fixture.keyId(), "before".getBytes());
        BroadAccess.open(keyDirectory);
        BroadAccess.open(keyFile);
        BroadAccess.open(directory);
        BroadAccess.open(directory.resolve(first.key().folder()));
        BroadAccess.open(fixture.fileOf(first.key()));
        assertThat(List.of(keyDirectory, keyFile, directory, fixture.fileOf(first.key())))
                .as("the test really made them reachable").allMatch(BroadAccess::reachedByOthers);

        Key key = fixture.keys().byId(fixture.keyId());
        fixture.keys().requirePresent(List.of(fixture.keyId()), List.of());
        Written second = fixture.write(fixture.keyId(), "after".getBytes());

        assertThat(key.id()).isEqualTo(fixture.keyId());
        fixture.store().requireDiskSpace(600);
        assertThat(Files.size(fixture.fileOf(second.key()))).isPositive();
        assertThat(fixture.fileOf(first.key())).as("the file made before reads again").isRegularFile();
        try (var channel = fixture.files().openRead(fixture.fileOf(first.key()))) {
            assertThat(channel.size()).isPositive();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1460")
    @Test
    @DisplayName("SFR-002: a key folder that is a link and a storage folder that is a link are read and used (a link is not refused)")
    void sfr002_linksAreFollowed() throws Exception {
        Path keyDirectory = fixture.properties().keyDirectory();
        Path realKeys = fixture.root().resolve("keys-real");
        Path realStorage = fixture.root().resolve("attachments-real");
        Files.move(keyDirectory, realKeys);
        Files.move(fixture.properties().directory(), realStorage);
        DirectoryLinks.createDirectoryLink(keyDirectory, realKeys);
        DirectoryLinks.createDirectoryLink(fixture.properties().directory(), realStorage);

        assertThat(fixture.keys().byId(fixture.keyId()).id()).as("the key folder is a link").isEqualTo(fixture.keyId());
        fixture.keys().requirePresent(List.of(fixture.keyId()), List.of());
        Written written = fixture.write(fixture.keyId(), "through a link".getBytes());
        fixture.store().requireDiskSpace(600);
        assertThat(Files.size(fixture.fileOf(written.key()))).as("the storage folder is a link").isPositive();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7096")
    @Test
    @DisplayName("a key file that is a link to a valid key file is read and used; the case is skipped where this process cannot make "
            + "a link to a file")
    void aKeyFileThatIsALinkIsFollowed() throws Exception {
        Path keyDirectory = fixture.properties().keyDirectory();
        String second = fixture.keys().create();
        Path realKeyFile = fixture.root().resolve("key-file-real");
        Files.move(keyDirectory.resolve(second), realKeyFile);
        assumeTrue(BroadAccess.link(keyDirectory.resolve(second), realKeyFile), "this process may not make symbolic links");

        assertThat(fixture.keys().byId(second).id()).isEqualTo(second);
        fixture.keys().requirePresent(List.of(fixture.keyId(), second), List.of());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7097")
    @Test
    @DisplayName("a stored file that is replaced by a link to a file outside the storage is opened by no method: each open is "
            + "refused as ARTIFACT_STORAGE_UNSAFE (where the open comes first, by the open itself, which does not follow the link), "
            + "and the outside file is neither read nor changed; the case is skipped where this process cannot make a link to a file")
    void aStoredFileThatIsALinkIsNotOpened() throws Exception {
        Written written = fixture.write(fixture.keyId(), "stored".getBytes());
        Path stored = fixture.fileOf(written.key());
        Path outside = fixture.root().resolve("outside-file");
        Files.writeString(outside, "outside");
        // a sealed file is read-only, which Windows does not let delete; moving it away frees the name as well
        Files.move(stored, fixture.root().resolve("moved-away"));
        assumeTrue(BroadAccess.link(stored, outside), "this process may not make symbolic links");

        // these two open first: the refusal comes from the open itself, which does not follow the link
        for (ThrowingOpen open : List.<ThrowingOpen>of(fixture.files()::openExistingReadWrite, fixture.files()::openReadWrite)) {
            assertThatThrownBy(() -> open.open(stored).close()).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                assertThat(failure.args()).containsExactly(PrivateFiles.LINK_IN_STORAGE);
            });
        }
        assertThatThrownBy(() -> fixture.files().openRead(stored).close()).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThat(outside).hasContent("outside");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7098")
    @Test
    @DisplayName("a folder of the storage that is replaced by a link to a folder outside it is not used: opening a stored file in it "
            + "and making a new one there are refused as ARTIFACT_STORAGE_UNSAFE, and nothing is made in the outside folder")
    void aStorageFolderThatIsALinkIsNotUsed() throws Exception {
        Written written = fixture.write(fixture.keyId(), "stored".getBytes());
        Path stored = fixture.fileOf(written.key());
        Path folder = stored.getParent();
        Path outside = fixture.root().resolve("outside-folder");
        Files.move(folder, outside);
        DirectoryLinks.createDirectoryLink(folder, outside);

        for (ThrowingOpen open : List.<ThrowingOpen>of(fixture.files()::openRead, fixture.files()::openExistingReadWrite,
                fixture.files()::openReadWrite)) {
            assertThatThrownBy(() -> open.open(stored).close()).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                assertThat(failure.args()).containsExactly(PrivateFiles.FOLDER_NOT_OWN);
            });
        }
        Path fresh = folder.resolve("fresh");
        assertThatThrownBy(() -> fixture.files().openReadWrite(fresh).close())
                .isInstanceOfSatisfying(InfrastructureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThatThrownBy(() -> fixture.files().createFile(fresh)).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        try (var listed = Files.list(outside)) {
            assertThat(listed.map(path -> path.getFileName().toString())).containsExactly(stored.getFileName().toString());
        }
    }

    @FunctionalInterface
    private interface ThrowingOpen {
        FileChannel open(Path file) throws IOException;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1462")
    @Test
    @DisplayName("SFR-003 (design edition 11): a directory where the key file is expected is ARTIFACT_STORAGE_UNSAFE; an empty key file, a key file of another length and a missing key file are ARTIFACT_KEY_MISSING; a file where the key folder or the storage folder belongs is ARTIFACT_STORAGE_UNSAFE")
    void sfr003_notRegularOrEmptyIsRefused() throws Exception {
        Path keyDirectory = fixture.properties().keyDirectory();

        Files.createDirectory(keyDirectory.resolve("key-is-a-directory"));
        Files.createFile(keyDirectory.resolve("key-is-empty"));
        Files.write(keyDirectory.resolve("key-too-short"), new byte[7]);

        assertThatThrownBy(() -> fixture.keys().byId("key-is-a-directory")).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        for (String name : List.of("key-is-empty", "key-too-short", "key-absent")) {
            assertThatThrownBy(() -> fixture.keys().byId(name)).as(name).isInstanceOfSatisfying(InfrastructureException.class,
                    failure -> {
                        assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING);
                        assertThat(failure.args()).containsExactly(name);
                    });
        }

        Path fileAsKeyFolder = fixture.root().resolve("keys-is-a-file");
        Files.writeString(fileAsKeyFolder, "not a folder");
        AttachmentProperties keyFolderIsFile = AttachmentSettings.properties(fixture.properties().directory(), fileAsKeyFolder,
                fixture.keyId());
        assertThatThrownBy(() -> new AttachmentKeys(keyFolderIsFile, fixture.files(), new SecureRandom(), List::of)
                .requirePresent(List.of(), List.of())).isInstanceOfSatisfying(InfrastructureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));

        // a key folder that is not there at the start (prepare-host or setup has not made it): no usable key, never a raw IOException
        Path missingFolder = fixture.root().resolve("no-keys-yet").resolve("attachment-keys");
        AttachmentProperties keyFolderMissing = AttachmentSettings.properties(fixture.properties().directory(), missingFolder,
                fixture.keyId());
        assertThatThrownBy(() -> new AttachmentKeys(keyFolderMissing, fixture.files(), new SecureRandom(), List::of)
                .requirePresent(List.of(), List.of())).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_KEY_MISSING);
                    assertThat(failure.args()).containsExactly(fixture.keyId());
                });
        assertThat(missingFolder.getParent()).as("the start check makes nothing").doesNotExist();
        assertThatThrownBy(() -> fixture.files().requireDirectory(missingFolder)).isInstanceOfSatisfying(
                InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThatThrownBy(() -> fixture.files().requireFile(missingFolder.resolve("a-key"))).isInstanceOfSatisfying(
                InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));

        Path fileAsStorage = fixture.root().resolve("attachments-is-a-file");
        Files.writeString(fileAsStorage, "not a folder");
        AttachmentStore onAFile = AttachmentStore.create(
                AttachmentSettings.properties(fileAsStorage, keyDirectory, fixture.keyId()), fixture.files(), fixture.keys(),
                fixture.cipher());
        assertThatThrownBy(() -> onAFile.requireDiskSpace(600)).isInstanceOfSatisfying(InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));
        assertThat(fileAsStorage).as("the file is not replaced").hasContent("not a folder");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1461")
    @Test
    @DisplayName("SFR-006: ensureDirectory on <tmp>/a/b/attachments where a and b do not exist makes both (the product makes its own folders, as the data folder of a fresh home) and the last folder owner-only; the key folder of AttachmentKeys.create does the same")
    void sfr006_missingAncestorsAreMade() {
        assumeTrue(BroadAccess.supported(fixture.root()), "the file system has neither POSIX permissions nor ACLs");
        Path last = fixture.root().resolve("a").resolve("b").resolve("attachments");
        assertThat(fixture.root().resolve("a")).doesNotExist();

        fixture.files().ensureDirectory(last);

        assertThat(fixture.root().resolve("a").resolve("b")).isDirectory();
        assertThat(last).isDirectory();
        assertThat(BroadAccess.ownerAndServiceRead(last)).as("the last folder is owner-only").isTrue();
        fixture.files().ensureDirectory(last);

        Path keyDirectory = fixture.root().resolve("c").resolve("d").resolve("keys");
        AttachmentProperties properties = AttachmentSettings.properties(last, keyDirectory, "to-be-created");
        String keyId = new AttachmentKeys(properties, fixture.files(), new SecureRandom(), List::of).create();
        assertThat(keyDirectory.resolve(keyId)).isRegularFile();
        assertThat(BroadAccess.ownerAndServiceRead(keyDirectory)).as("the key folder is owner-only").isTrue();
        assertThat(BroadAccess.ownerAndServiceRead(keyDirectory.resolve(keyId))).as("the key file is owner-only").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1463")
    @Test
    @DisplayName("SFR-004: what the product creates stays owner-only (POSIX rwx------ / rw-------, or an ACL whose every entry is the owner's): the key folder, a new key file, the storage folder, its sub folder and a stored file, even when the folder above them is open to every account")
    void sfr004_creationIsOwnerOnly() throws Exception {
        Path root = fixture.root();
        assumeTrue(BroadAccess.supported(root), "the file system has neither POSIX permissions nor ACLs");
        Files.createDirectory(root.resolve("open-parent"));
        BroadAccess.open(root.resolve("open-parent"));
        AttachmentProperties properties = AttachmentSettings.properties(root.resolve("open-parent").resolve("attachments"),
                root.resolve("open-parent").resolve("keys"), "to-be-created");
        String keyId = new AttachmentKeys(properties, fixture.files(), new SecureRandom(), List::of).create();
        AttachmentProperties real = AttachmentSettings.properties(properties.directory(), properties.keyDirectory(), keyId);
        AttachmentStore store = AttachmentStore.create(real, fixture.files(),
                new AttachmentKeys(real, fixture.files(), new SecureRandom(), List::of),
                fixture.cipher());
        store.prepare();
        var storageKey = fixture.storageKeys().next();
        byte[] chunk = "owner only".getBytes();
        store.append(storageKey, keyId, 0, 0, chunk, Sha256.ofBytes(chunk));

        assertThat(BroadAccess.ownerAndServiceRead(real.keyDirectory())).as("key folder").isTrue();
        assertThat(BroadAccess.ownerAndServiceRead(real.keyDirectory().resolve(keyId))).as("key file").isTrue();
        assertThat(BroadAccess.ownerAndServiceRead(real.directory())).as("storage folder").isTrue();
        assertThat(BroadAccess.ownerAndServiceRead(real.directory().resolve(storageKey.folder()))).as("sub folder").isTrue();
        assertThat(BroadAccess.ownerAndServiceRead(real.directory().resolve(storageKey.folder()).resolve(storageKey.hex())))
                .as("stored file").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1459")
    @Test
    @DisplayName("PCS-033: on a file system with ACLs the key folder, a key file, the attachment folder and a file in it have exactly two ALLOW entries, the owner (everything) and the service account LocalService (read only), even when the folder above is open to every account (the entries that the parent hands down are replaced)")
    void pcs033_ownerAndServiceReadOnly() throws Exception {
        Path root = fixture.root();
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("acl")
                && !root.getFileSystem().supportedFileAttributeViews().contains("posix"), "this needs a file system with ACLs and no POSIX permissions");
        Files.createDirectory(root.resolve("open-parent"));
        BroadAccess.open(root.resolve("open-parent"));
        AttachmentProperties properties = AttachmentSettings.properties(root.resolve("open-parent").resolve("attachments"),
                root.resolve("open-parent").resolve("keys"), "to-be-created");
        String keyId = new AttachmentKeys(properties, fixture.files(), new SecureRandom(), List::of).create();
        fixture.files().ensureDirectory(properties.directory());
        Path file = properties.directory().resolve("a-file");
        fixture.files().createFile(file);

        var service = org.veridger.files.ServicePrincipalAcl.principal(root.getFileSystem());
        for (Path path : List.of(properties.keyDirectory(), properties.keyDirectory().resolve(keyId), properties.directory(), file)) {
            var entries = Files.getFileAttributeView(path, java.nio.file.attribute.AclFileAttributeView.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS).getAcl();
            // the account of the process as the product looks it up, not Files.getOwner (an elevated process creates what Administrators own)
            var owner = root.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(ProcessHandle.current().info().user().orElseThrow());
            assertThat(entries).as(path.toString()).hasSize(2)
                    .allSatisfy(entry -> assertThat(entry.type()).isEqualTo(java.nio.file.attribute.AclEntryType.ALLOW));
            assertThat(entries.stream().map(java.nio.file.attribute.AclEntry::principal)).as(path.toString())
                    .containsExactlyInAnyOrder(owner, service);
            assertThat(entries.stream().filter(entry -> entry.principal().equals(service)).findFirst().orElseThrow().permissions())
                    .as(path.toString()).containsAll(List.of(java.nio.file.attribute.AclEntryPermission.READ_DATA))
                    .doesNotContain(java.nio.file.attribute.AclEntryPermission.WRITE_DATA, java.nio.file.attribute.AclEntryPermission.DELETE,
                            java.nio.file.attribute.AclEntryPermission.WRITE_ACL, java.nio.file.attribute.AclEntryPermission.WRITE_OWNER);
        }
    }
}
