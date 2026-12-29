// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;

/** The one-time move of the key folder of the attachments out of the settings folder. */
@VeridgerKind("UNIT")
class AttachmentKeyRelocationTest {

    private static final byte[] FIRST = "first-key-bytes-of-thirty-two-00".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECOND = "second-key-bytes-of-thirty-two-0".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path tmp;

    private Path etc;
    private Path former;
    private Path target;

    @BeforeEach
    void setUp() throws IOException {
        etc = Files.createDirectory(tmp.resolve("etc"));
        former = etc.resolve("attachment-keys");
        target = tmp.resolve("attachment-keys");
    }

    private void formerKeys() throws IOException {
        Files.createDirectory(former);
        Files.write(former.resolve("key-1"), FIRST);
        Files.write(former.resolve("key-2"), SECOND);
    }

    private static void assertKeys(Path folder) throws IOException {
        try (var found = Files.list(folder)) {
            assertThat(found.map(file -> file.getFileName().toString())).containsExactlyInAnyOrder("key-1", "key-2");
        }
        assertThat(Files.readAllBytes(folder.resolve("key-1"))).isEqualTo(FIRST);
        assertThat(Files.readAllBytes(folder.resolve("key-2"))).isEqualTo(SECOND);
    }

    /** A target on another volume: the folder cannot be renamed there, only the finished staging folder beside it. */
    private class OtherVolume implements AttachmentKeyRelocation.FileOps {

        @Override
        public void rename(Path from, Path to) throws IOException {
            if (from.equals(former) || from.equals(target) && to.equals(former)) {
                throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), "another volume");
            }
            AttachmentKeyRelocation.FileOps.super.rename(from, to);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8343")
    @Test
    @DisplayName("the former key folder moves to the new one with every key unchanged, a second run does nothing, and undo moves it back")
    void movesTheFormerFolderOnce() throws IOException {
        formerKeys();

        var moved = AttachmentKeyRelocation.relocate(etc, target).orElseThrow();

        assertThat(former).doesNotExist();
        assertKeys(target);
        assertThat(AttachmentKeyRelocation.relocate(etc, target)).isEmpty();
        assertKeys(target);
        moved.undo();
        assertThat(target).doesNotExist();
        assertKeys(former);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8344")
    @Test
    @DisplayName("without a former key folder nothing is moved or made")
    void nothingToMove() throws IOException {
        assertThat(AttachmentKeyRelocation.relocate(etc, target)).isEmpty();

        assertThat(target).doesNotExist();
        assertThat(former).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8345")
    @Test
    @DisplayName("both key folders at once are refused and neither is changed, also when the new one is empty")
    void refusesBothFolders() throws IOException {
        formerKeys();
        Files.createDirectory(target);

        assertThatThrownBy(() -> AttachmentKeyRelocation.relocate(etc, target)).isInstanceOf(FileAlreadyExistsException.class)
                .hasMessageContaining(former.toString()).hasMessageContaining(target.toString());

        assertKeys(former);
        assertThat(target).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8346")
    @ParameterizedTest
    @ValueSource(strings = {"key-directory", "keyDirectory"})
    @DisplayName("a key folder that local.yaml names, the former one included, is the owner's: nothing is moved")
    void keepsTheOwnersSetting(String property) throws IOException {
        formerKeys();
        for (Path named : new Path[] {former, tmp.resolve("own-keys")}) {
            Files.writeString(etc.resolve("local.yaml"),
                    "ledger.attachments." + property + ": '" + named.toString().replace('\\', '/') + "'\n");

            assertThat(AttachmentKeyRelocation.relocate(etc, target)).isEmpty();

            assertKeys(former);
            assertThat(target).doesNotExist();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8347")
    @Test
    @DisplayName("across volumes the keys are copied through a staging folder, also over what an interrupted run left there")
    void copiesAcrossVolumes() throws IOException {
        formerKeys();
        Path staging = Files.createDirectory(tmp.resolve("attachment-keys.moving"));
        Files.writeString(staging.resolve("key-1"), "a part of a copy");

        var moved = AttachmentKeyRelocation.relocate(etc, target, new OtherVolume()).orElseThrow();

        assertKeys(target);
        assertThat(former).doesNotExist();
        assertThat(staging).doesNotExist();
        moved.undo();
        assertKeys(former);
        assertThat(target).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8432")
    @Test
    @DisplayName("across volumes the staging folder is private to its owner from the moment it is made")
    void theStagingFolderIsOwnerOnly() throws IOException {
        formerKeys();
        List<Boolean> ownerOnly = new ArrayList<>();

        AttachmentKeyRelocation.relocate(etc, target, new OtherVolume() {
            @Override
            public Path staging(Path above, String prefix) throws IOException {
                Path made = super.staging(above, prefix);
                ownerOnly.add(BroadAccess.ownerOnly(made));
                return made;
            }
        }).orElseThrow();

        assertThat(ownerOnly).containsExactly(true);
        assertKeys(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8348")
    @Test
    @DisplayName("a copy that fails at the second key leaves the former folder whole and no new or staging folder")
    void aFailedCopyLeavesTheFormerFolder() throws IOException {
        formerKeys();
        AtomicInteger copies = new AtomicInteger();

        assertThatThrownBy(() -> AttachmentKeyRelocation.relocate(etc, target, new OtherVolume() {
            @Override
            public void copy(Path source, Path to) throws IOException {
                if (copies.incrementAndGet() == 2) {
                    throw new IOException("disk full");
                }
                super.copy(source, to);
            }
        })).hasMessage("disk full");

        assertKeys(former);
        assertThat(target).doesNotExist();
        assertThat(staging()).isEmpty();
    }

    /** The staging folders beside the new place. */
    private List<Path> staging() throws IOException {
        try (var found = Files.list(tmp)) {
            return found.filter(file -> file.getFileName().toString().startsWith("attachment-keys.moving")).toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8396")
    @Test
    @DisplayName("a link at the new place of the keys or at a folder above it is refused before anything moves, and a key folder "
            + "of an earlier run that is a link is not taken")
    void aLinkOnTheWayIsRefused() throws IOException {
        formerKeys();
        Path elsewhere = Files.createDirectory(tmp.resolve("elsewhere"));
        Path linked = tmp.resolve("linked");
        DirectoryLinks.createDirectoryLink(linked, elsewhere);

        assertThatThrownBy(() -> AttachmentKeyRelocation.relocate(etc, linked.resolve("attachment-keys")))
                .isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> AttachmentKeyRelocation.relocate(etc, linked)).isInstanceOf(FileSystemException.class);
        assertKeys(former);
        try (var left = Files.list(elsewhere)) {
            assertThat(left).isEmpty();
        }

        // the keys of an earlier run sit behind a link: the settings are not pointed at them
        Files.write(elsewhere.resolve("key-1"), FIRST);
        Files.delete(former.resolve("key-1"));
        Files.delete(former.resolve("key-2"));
        Files.delete(former);
        Path settings = etc.resolve("application.yaml");
        String before = "ledger:\n  attachments:\n    key-directory: '" + former.toString().replace('\\', '/') + "'\n";
        Files.writeString(settings, before);
        assertThatThrownBy(() -> AttachmentKeyRelocation.relocateAndRepoint(etc, linked)).isInstanceOf(FileSystemException.class);
        assertThat(Files.readString(settings)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8397")
    @Test
    @DisplayName("undo of a host update names the former folder in application.yaml before it moves the keys back, so a failure "
            + "between the two leaves a state that the next update names again")
    void undoPutsTheSettingsBackFirst() throws IOException {
        formerKeys();
        Path settings = etc.resolve("application.yaml");
        String before = "ledger:\n  attachments:\n    key-directory: '" + former.toString().replace('\\', '/') + "'\n";
        Files.writeString(settings, before);
        var moved = AttachmentKeyRelocation.relocateAndRepoint(etc, target).orElseThrow();
        // the keys cannot go back: something holds the former place
        Files.createDirectory(former);

        assertThatThrownBy(moved::undo).isInstanceOf(FileAlreadyExistsException.class);

        assertThat(Files.readString(settings)).as("the settings were put back first").isEqualTo(before);
        assertKeys(target);
        Files.delete(former);
        assertThat(AttachmentKeyRelocation.relocateAndRepoint(etc, target)).isPresent();
        assertThat(Files.readString(settings)).contains(target.toString().replace('\\', '/'));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8349")
    @Test
    @DisplayName("when a former key cannot be removed after the copy, the former folder is restored and the new one removed")
    void aFailedRemovalRestoresTheFormerFolder() throws IOException {
        formerKeys();
        AtomicInteger removals = new AtomicInteger();

        assertThatThrownBy(() -> AttachmentKeyRelocation.relocate(etc, target, new OtherVolume() {
            @Override
            public void delete(Path path) throws IOException {
                if (removals.incrementAndGet() == 2) {
                    throw new IOException("in use");
                }
                super.delete(path);
            }
        })).hasMessage("in use");

        assertKeys(former);
        assertThat(target).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8350")
    @Test
    @DisplayName("during a host update the line of application.yaml that names the former folder names the new one, and undo puts both back")
    void repointsTheSharedSettings() throws IOException {
        formerKeys();
        Path settings = etc.resolve("application.yaml");
        String before = "ledger:\n  attachments:\n    key-directory: '" + former.toString().replace('\\', '/') + "'\n";
        Files.writeString(settings, before);

        var moved = AttachmentKeyRelocation.relocateAndRepoint(etc, target).orElseThrow();

        assertKeys(target);
        assertThat(Files.readString(settings)).isEqualTo(before.replace(former.toString().replace('\\', '/'),
                target.toString().replace('\\', '/')));
        moved.undo();
        assertKeys(former);
        assertThat(Files.readString(settings)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8383")
    @Test
    @DisplayName("a host update that runs again after it stopped between the move and the settings names the new folder, and undo puts both back")
    void repointsAfterAnInterruptedRun() throws IOException {
        formerKeys();
        Path settings = etc.resolve("application.yaml");
        String before = "ledger:\n  attachments:\n    key-directory: '" + former.toString().replace('\\', '/') + "'\n";
        Files.writeString(settings, before);
        AttachmentKeyRelocation.relocate(etc, target).orElseThrow();

        var moved = AttachmentKeyRelocation.relocateAndRepoint(etc, target).orElseThrow();

        assertKeys(target);
        String after = before.replace(former.toString().replace('\\', '/'), target.toString().replace('\\', '/'));
        assertThat(Files.readString(settings)).isEqualTo(after);
        assertThat(AttachmentKeyRelocation.relocateAndRepoint(etc, target)).isEmpty();
        assertThat(Files.readString(settings)).isEqualTo(after);
        moved.undo();
        assertKeys(former);
        assertThat(Files.readString(settings)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8351")
    @Test
    @DisplayName("a host update moves nothing when application.yaml names another folder or the settings folder is not the standard one")
    void leavesOtherInstallationsAlone() throws IOException {
        formerKeys();
        Files.writeString(etc.resolve("application.yaml"), "ledger:\n  attachments:\n    key-directory: '/srv/keys'\n");

        assertThat(AttachmentKeyRelocation.relocateAndRepoint(etc, target)).isEmpty();
        Path settings = Files.createDirectory(tmp.resolve("settings"));
        assertThat(AttachmentKeyRelocation.relocateOnUpdate("veridger", settings)).isEmpty();

        assertKeys(former);
        assertThat(target).doesNotExist();
    }
}
