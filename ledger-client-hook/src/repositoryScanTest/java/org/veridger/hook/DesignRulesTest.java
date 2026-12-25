// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-044: the flags that the key store opens its files with. What the store does with them, such as leaving a key file alone that
 * another call made first, is covered by {@code KeyFileWriterTest} and the other tests of the {@code keys} package.
 */
@VeridgerKind("UNIT")
class DesignRulesTest {

    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    private static String source(String relative) {
        try {
            return Files.readString(MAIN_JAVA.resolve(relative));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1930")
    @Test
    @DisplayName("HK-044 the key file is opened for reading once and a link is followed (no NOFOLLOW_LINKS in the reader, no owner or permission check in the reader or the store), and it is created with CREATE_NEW, each in its own class")
    void openAndCreateKeepTheirFlags() {
        assertThat(source("org/veridger/hook/keys/KeyFileReader.java")).doesNotContain("NOFOLLOW_LINKS").doesNotContain("CREATE_NEW")
                .doesNotContain("requireOwnerOnly").doesNotContain("getOwner");
        assertThat(source("org/veridger/hook/keys/HostKeyStore.java")).doesNotContain("NOFOLLOW_LINKS")
                .doesNotContain("requireOwnerOnly");
        assertThat(source("org/veridger/hook/keys/KeyFileWriter.java")).contains("CREATE_NEW").doesNotContain("NOFOLLOW_LINKS");
    }
}
