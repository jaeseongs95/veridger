// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;

/** Which folders the file tools of the agents stay out of. */
@VeridgerKind("UNIT")
class PrivateFoldersTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7907")
    @Test
    @DisplayName("the key folder, the folder of the hook in the home folder and the state folder are private with everything below them, also what is not there yet; the folders beside them are not")
    void theFoldersOfTheKeysAndTheTokenArePrivate(@TempDir Path temp) throws IOException {
        Path keys = Files.createDirectory(temp.resolve("keys"));
        Path home = Files.createDirectory(temp.resolve("home"));
        Path hook = Files.createDirectories(home.resolve(".veridger").resolve("host-keys")).getParent();
        Path state = Files.createDirectory(temp.resolve("state"));
        Path link = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, keys);
        PrivateFolders folders = new PrivateFolders(new KeyStoreProperties(keys.toString(), home.toString()));

        for (Path secret : new Path[] {keys, keys.resolve("a.key"), link.resolve("a.key"), hook, hook.resolve("host-keys").resolve("a.key"),
                state.resolve("connection"), state.resolve("new").resolve("file")}) {
            assertThat(folders.hold(secret, state)).as(secret.toString()).isTrue();
        }
        for (Path other : new Path[] {temp, home, home.resolve("report.txt"), temp.resolve("keys-2").resolve("a.key")}) {
            assertThat(folders.hold(other, state)).as(other.toString()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8058")
    @Test
    @DisplayName("a key folder that is not made yet is private already, also through a link above it; the folders around it are not")
    void aMissingKeyFolderIsPrivate(@TempDir Path temp) throws IOException {
        Path there = Files.createDirectory(temp.resolve("there"));
        Path keys = there.resolve("new").resolve("keys");
        Path link = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, there);
        PrivateFolders folders = new PrivateFolders(new KeyStoreProperties(keys.toString(), temp.resolve("home").toString()));

        for (Path secret : new Path[] {keys, keys.resolve("a.key"), link.resolve("new").resolve("keys").resolve("a.key"),
                temp.resolve("home").resolve(".veridger").resolve("host-keys")}) {
            assertThat(folders.hold(secret, temp.resolve("state"))).as(secret.toString()).isTrue();
        }
        for (Path other : new Path[] {temp, there, there.resolve("a.key"), there.resolve("new"), there.resolve("new").resolve("keys-2")}) {
            assertThat(folders.hold(other, temp.resolve("state"))).as(other.toString()).isFalse();
        }
    }
}
