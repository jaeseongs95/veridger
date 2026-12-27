// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.setup;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.SwappedFile;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.files.FaultFileSystem;

/** Atomic write, size-limit, regular-file, and link/junction refusal tests for {@link AttachmentKeySetup#write}. */
@VeridgerKind("UNIT")
class AttachmentKeySetupTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6441")
    @Test
    @DisplayName("write creates and updates local.yaml atomically while preserving existing content and leaving no temp files")
    void writeCreatesAndUpdatesAtomicallyWithoutTempLeftovers(@TempDir Path temp) throws IOException {
        Path etc = Files.createDirectory(temp.resolve("etc"));
        Path local = etc.resolve(AttachmentKeySetup.LOCAL_FILE);

        AttachmentKeySetup.write(local, "key-0123456789abcdef");
        assertThat(local).isRegularFile();
        assertThat(Files.readString(local, UTF_8))
                .contains("ledger.attachments.active-key-id: 'key-0123456789abcdef'\n");
        assertThat(fileNames(etc)).containsExactly(AttachmentKeySetup.LOCAL_FILE);

        Files.writeString(local, "ledger.admin.sign-in: token", UTF_8);
        AttachmentKeySetup.write(local, "key-fedcba9876543210");
        assertThat(Files.readString(local, UTF_8))
                .startsWith("ledger.admin.sign-in: token\n---\n# Added by setup:")
                .contains("ledger.attachments.active-key-id: 'key-fedcba9876543210'\n");
        assertThat(fileNames(etc)).containsExactly(AttachmentKeySetup.LOCAL_FILE);

        Files.writeString(local, "", UTF_8);
        AttachmentKeySetup.write(local, "key-1111111111111111");
        assertThat(Files.readString(local, UTF_8)).startsWith("# Added by setup:");
        assertThat(fileNames(etc)).containsExactly(AttachmentKeySetup.LOCAL_FILE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6442")
    @Test
    @DisplayName("write refuses directories, oversized files, links, and directory junctions at target or ancestors")
    void writeRefusesUnsafeTargetsOversizedFilesAndLinkedPaths(@TempDir Path temp) throws IOException {
        Path etc = Files.createDirectory(temp.resolve("etc"));
        Path local = etc.resolve(AttachmentKeySetup.LOCAL_FILE);

        // Directory masquerading as local.yaml
        Files.createDirectory(local);
        assertThatThrownBy(() -> AttachmentKeySetup.write(local, "key-aaaaaaaaaaaaaaaa"))
                .isInstanceOf(IOException.class).hasMessageContaining("unsafe local settings file");
        Files.delete(local);

        // Oversized local.yaml
        Files.write(local, new byte[AttachmentKeySetup.MAX_SETTINGS_BYTES + 1]);
        assertThatThrownBy(() -> AttachmentKeySetup.write(local, "key-aaaaaaaaaaaaaaaa"))
                .isInstanceOf(IOException.class).hasMessageContaining("oversized");
        Files.delete(local);

        // Link/junction at local.yaml
        Path outside = Files.createDirectory(temp.resolve("outside"));
        createDirectoryLink(local, outside);
        try {
            assertThatThrownBy(() -> AttachmentKeySetup.write(local, "key-aaaaaaaaaaaaaaaa"))
                    .isInstanceOf(IOException.class).hasMessageContaining("unsafe local settings file");
            assertThat(outside).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(local);
        }

        // Link/junction at parent directory
        Path linkedEtc = temp.resolve("linked-etc");
        createDirectoryLink(linkedEtc, etc);
        try {
            assertThatThrownBy(() -> AttachmentKeySetup.write(linkedEtc.resolve(AttachmentKeySetup.LOCAL_FILE),
                    "key-aaaaaaaaaaaaaaaa"))
                    .isInstanceOf(IOException.class).hasMessageContaining("unsafe local settings directory");
            assertThat(etc.resolve(AttachmentKeySetup.LOCAL_FILE)).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedEtc);
        }

        // Link/junction at grandparent directory
        Path realBase = Files.createDirectory(temp.resolve("real-base"));
        Path nestedEtc = Files.createDirectory(realBase.resolve("nested-etc"));
        Path linkedBase = temp.resolve("linked-base");
        createDirectoryLink(linkedBase, realBase);
        try {
            assertThatThrownBy(() -> AttachmentKeySetup.write(
                    linkedBase.resolve("nested-etc").resolve(AttachmentKeySetup.LOCAL_FILE),
                    "key-aaaaaaaaaaaaaaaa"))
                    .isInstanceOf(IOException.class).hasMessageContaining("ancestor");
            assertThat(nestedEtc.resolve(AttachmentKeySetup.LOCAL_FILE)).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedBase);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6443")
    @Test
    @DisplayName("write preserves trailing-newline YAML with comments, accepts exact size limit, and rejects root, missing, non-directory, and link/other paths")
    void writePreservesYamlFormattingAcceptsExactLimitAndRefusesInvalidParentAndTargetTypes(@TempDir Path temp)
            throws IOException {
        Path etc = Files.createDirectory(temp.resolve("etc-format"));
        Path local = etc.resolve(AttachmentKeySetup.LOCAL_FILE);

        // Existing YAML with comments and trailing newline starts a new YAML document without an extra blank line
        String existingWithNewline = "# operator comment\nledger.admin.sign-in: passkey\n";
        Files.writeString(local, existingWithNewline, UTF_8);
        AttachmentKeySetup.write(local, "key-2222222222222222");
        assertThat(Files.readString(local, UTF_8)).isEqualTo(
                existingWithNewline
                        + "---\n"
                        + "# Added by setup: the key new uploads of the attachments are written with.\n"
                        + "ledger.attachments.active-key-id: 'key-2222222222222222'\n");

        // Exact MAX_SETTINGS_BYTES boundary is accepted (not off-by-one)
        String exactLimit = "# " + "a".repeat(AttachmentKeySetup.MAX_SETTINGS_BYTES - 3) + "\n";
        assertThat(exactLimit.getBytes(UTF_8)).hasSize(AttachmentKeySetup.MAX_SETTINGS_BYTES);
        Files.writeString(local, exactLimit, UTF_8);
        AttachmentKeySetup.write(local, "key-3333333333333333");
        assertThat(Files.readString(local, UTF_8))
                .endsWith("ledger.attachments.active-key-id: 'key-3333333333333333'\n");

        // Root path without parent directory is refused
        Path root = temp.toAbsolutePath().getRoot();
        assertThatThrownBy(() -> AttachmentKeySetup.write(root, "key-4444444444444444"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("without parent directory");

        // Missing parent directory is refused
        Path missingParent = temp.resolve("no-such-etc");
        assertThatThrownBy(() -> AttachmentKeySetup.write(missingParent.resolve(AttachmentKeySetup.LOCAL_FILE),
                "key-4444444444444444"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or unsafe local settings directory");

        // Regular file as parent directory is refused
        Path fileAsParent = Files.writeString(temp.resolve("etc-file"), "not a dir", UTF_8);
        assertThatThrownBy(() -> AttachmentKeySetup.write(fileAsParent.resolve(AttachmentKeySetup.LOCAL_FILE),
                "key-4444444444444444"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or unsafe local settings directory");

        // Target file reported as symbolic link or reparse/other -> refused
        Files.writeString(local, "ok: true\n", UTF_8);
        FaultFileSystem symTargetFs = new FaultFileSystem(FileSystems.getDefault()).links(p -> p.equals(local));
        assertThatThrownBy(() -> AttachmentKeySetup.write(symTargetFs.wrap(local), "key-5555555555555555"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("unsafe local settings file");

        FaultFileSystem otherTargetFs = new FaultFileSystem(FileSystems.getDefault()).others(p -> p.equals(local));
        assertThatThrownBy(() -> AttachmentKeySetup.write(otherTargetFs.wrap(local), "key-5555555555555555"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("unsafe local settings file");

        // Parent reported as symbolic link or reparse/other -> refused
        FaultFileSystem symParentFs = new FaultFileSystem(FileSystems.getDefault()).links(p -> p.equals(etc));
        assertThatThrownBy(() -> AttachmentKeySetup.write(symParentFs.wrap(local), "key-5555555555555555"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or unsafe local settings directory");

        FaultFileSystem otherParentFs = new FaultFileSystem(FileSystems.getDefault()).others(p -> p.equals(etc));
        assertThatThrownBy(() -> AttachmentKeySetup.write(otherParentFs.wrap(local), "key-5555555555555555"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or unsafe local settings directory");

        // Ancestor reported as symbolic link or reparse/other -> refused
        Path nestedBase = Files.createDirectory(temp.resolve("nested-base"));
        Path nestedEtc = Files.createDirectory(nestedBase.resolve("etc"));
        Path nestedLocal = nestedEtc.resolve(AttachmentKeySetup.LOCAL_FILE);

        FaultFileSystem symAncestorFs = new FaultFileSystem(FileSystems.getDefault()).links(p -> p.equals(nestedBase));
        assertThatThrownBy(() -> AttachmentKeySetup.write(symAncestorFs.wrap(nestedLocal), "key-5555555555555555"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor");

        FaultFileSystem otherAncestorFs = new FaultFileSystem(FileSystems.getDefault())
                .others(p -> p.equals(nestedBase));
        assertThatThrownBy(() -> AttachmentKeySetup.write(otherAncestorFs.wrap(nestedLocal), "key-5555555555555555"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor");
        assertThat(nestedLocal).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7534")
    @Test
    @DisplayName("another file that takes the path of the new settings before they get the name never becomes the settings")
    void swappedSettingsAreNeverPutIntoPlace(@TempDir Path temp) {
        SwappedFile.assertNeverInstalled(temp,
                folder -> AttachmentKeySetup.write(folder.resolve(AttachmentKeySetup.LOCAL_FILE), "key-6666666666666666"),
                () -> assertThat(temp.resolve(AttachmentKeySetup.LOCAL_FILE)).content(UTF_8).contains("'key-6666666666666666'"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7850")
    @Test
    @DisplayName("the service account can read the local settings that setup writes, new or replaced, and cannot change them")
    void theServiceAccountReadsTheLocalSettings(@TempDir Path temp) throws IOException {
        assumeThat(FileKind.of(temp)).isEqualTo(FileKind.ACL);
        Path etc = Files.createDirectory(temp.resolve("etc"));
        Path local = etc.resolve(AttachmentKeySetup.LOCAL_FILE);
        UserPrincipal installer = ProcessAccount.principal(etc.getFileSystem());
        UserPrincipal service = ServicePrincipalAcl.principal(etc.getFileSystem());
        // the settings folder of an installation: what is made in it can be read by the service account, and not changed
        AclAccess.set(etc, ServicePrincipalAcl.ownerAndService(installer, service, true));

        for (String keyId : List.of("key-7777777777777777", "key-8888888888888888")) {
            AttachmentKeySetup.write(local, keyId);

            assertThat(rightsOf(service, local)).as("rights of the service account on the settings with %s", keyId)
                    .contains(AclEntryPermission.READ_DATA)
                    .doesNotContain(AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA, AclEntryPermission.DELETE,
                            AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER);
        }
    }

    private static List<AclEntryPermission> rightsOf(UserPrincipal account, Path file) throws IOException {
        return AclAccess.read(file).stream()
                .filter(entry -> entry.type() == AclEntryType.ALLOW && Objects.equals(entry.principal(), account))
                .flatMap(entry -> entry.permissions().stream()).toList();
    }

    static Stream<Arguments> existingYamlForms() {
        return Stream.of(
                Arguments.of("null-key", "ledger.attachments.active-key-id:\n", null),
                Arguments.of("blank-key", "ledger.attachments.active-key-id: '   '\n", null),
                Arguments.of("flow-mapping", "{ledger.admin.sign-in: token}\n", "token"),
                Arguments.of("doc-end-marker", "ledger.admin.sign-in: token\n...\n", "token"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6444")
    @ParameterizedTest(name = "{0}")
    @MethodSource("existingYamlForms")
    @DisplayName("write appends a separate YAML document so YamlPropertySourceLoader parses null/blank keys, flow mappings, and document-end markers cleanly")
    void writeAppendsValidYamlDocumentForTrickyExistingForms(String label, String existingYaml,
            @Nullable String expectedSignIn, @TempDir Path temp) throws IOException {
        Path etc = Files.createDirectory(temp.resolve("etc-" + label));
        Path local = etc.resolve(AttachmentKeySetup.LOCAL_FILE);
        Files.writeString(local, existingYaml, UTF_8);

        AttachmentKeySetup.write(local, "key-0123456789abcdef");

        assertThat(Files.readString(local, UTF_8)).contains("\n---\n# Added by setup:");
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader()
                .load("local", new FileSystemResource(local));
        assertThat(loaded).isNotEmpty();
        assertThat(loaded.getLast().getProperty(AttachmentKeySetup.SETTING))
                .isEqualTo("key-0123456789abcdef");
        if (expectedSignIn != null) {
            assertThat(loaded.getFirst().getProperty("ledger.admin.sign-in")).isEqualTo(expectedSignIn);
        }
        assertThat(fileNames(etc)).containsExactly(AttachmentKeySetup.LOCAL_FILE);
    }

    private static List<String> fileNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        DirectoryLinks.createDirectoryLink(link, target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8107")
    @Test
    @DisplayName("local settings that are no UTF-8 are refused and keep their bytes: no character is replaced by another one")
    void settingsThatAreNoUtf8KeepTheirBytes(@TempDir Path temp) throws IOException {
        byte[] latin1 = "# café\n".getBytes(StandardCharsets.ISO_8859_1);
        Path local = Files.write(temp.resolve(AttachmentKeySetup.LOCAL_FILE), latin1);

        assertThatThrownBy(() -> AttachmentKeySetup.write(local, "key-aaaaaaaaaaaaaaaa"))
                .isInstanceOf(IOException.class).hasMessageContaining("not valid UTF-8");

        assertThat(local).hasBinaryContent(latin1);
        assertThat(temp).isDirectoryNotContaining(path -> !path.equals(local));
    }
}
