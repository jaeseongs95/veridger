// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The symbolic links of the test fixture: only a host that refuses links makes a test skip; a mistake of the test is thrown. */
@VeridgerKind("UNIT")
class BroadAccessTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7247")
    @Test
    @DisplayName("a link is made, or refused by the host with nothing left behind; a link where a file is or in a missing folder is thrown")
    void onlyTheRefusalOfTheHostIsFalse(@TempDir Path temp) throws IOException {
        Path target = Files.createFile(temp.resolve("target"));

        Path fresh = temp.resolve("fresh");
        if (BroadAccess.link(fresh, target)) {
            assertThat(Files.isSymbolicLink(fresh)).isTrue();
        } else {
            assertThat(Files.exists(fresh, LinkOption.NOFOLLOW_LINKS)).as("a refused link leaves nothing").isFalse();
        }
        assertThatThrownBy(() -> BroadAccess.link(target, target)).isInstanceOf(UncheckedIOException.class)
                .hasCauseInstanceOf(FileAlreadyExistsException.class);
        assertThatThrownBy(() -> BroadAccess.link(temp.resolve("missing").resolve("link"), target))
                .isInstanceOf(UncheckedIOException.class).hasCauseInstanceOf(NoSuchFileException.class);
    }
}
