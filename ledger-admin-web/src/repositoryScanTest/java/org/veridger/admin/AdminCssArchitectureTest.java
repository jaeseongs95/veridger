// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What the document of a page loads before anything is drawn. */
@VeridgerKind("UNIT")
class AdminCssArchitectureTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5981")
    @Test
    @DisplayName("the head sets the theme with a script that blocks before any style sheet loads, so no page shows the other theme first")
    void theThemeIsSetBeforeAnySheet() throws IOException {
        String source = document();
        assertThat(source).contains("viewport-fit=cover");

        int themeInit = source.indexOf("<script src=\\\"/app/theme-init.js\\\"></script>");
        assertThat(themeInit).as("synchronous theme-init.js without defer").isGreaterThanOrEqualTo(0);
        assertThat(source.indexOf("<link rel=\\\"stylesheet\\\"")).as("style sheets after theme-init.js").isGreaterThan(themeInit);
    }

    /** The source that writes the document a page starts with. */
    private static String document() throws IOException {
        return Files.readString(Path.of("src", "main", "java", "org", "veridger", "admin", "page", "PageAssets.java"),
                StandardCharsets.UTF_8);
    }
}
