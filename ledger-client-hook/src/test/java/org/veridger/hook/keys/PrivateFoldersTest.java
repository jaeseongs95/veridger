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
}
