// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.setup;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.support.TestDirectoryLinks;

/** Atomic write, size-limit, regular-file, and link/junction refusal tests for {@link AttachmentKeySetup#write}. */
class AttachmentKeySetupTest {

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
                .startsWith("ledger.admin.sign-in: token\n# Added by setup:")
                .contains("ledger.attachments.active-key-id: 'key-fedcba9876543210'\n");
        assertThat(fileNames(etc)).containsExactly(AttachmentKeySetup.LOCAL_FILE);

        Files.writeString(local, "", UTF_8);
        AttachmentKeySetup.write(local, "key-1111111111111111");
        assertThat(Files.readString(local, UTF_8)).startsWith("# Added by setup:");
        assertThat(fileNames(etc)).containsExactly(AttachmentKeySetup.LOCAL_FILE);
    }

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
        Files.write(local, new byte[(int) AttachmentKeySetup.MAX_SETTINGS_BYTES + 1]);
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

    private static List<String> fileNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        TestDirectoryLinks.create(link, target);
    }
}
