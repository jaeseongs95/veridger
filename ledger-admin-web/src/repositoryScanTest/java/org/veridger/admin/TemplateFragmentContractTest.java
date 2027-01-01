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

/** What the server writes into the frame of every page. */
@VeridgerKind("UNIT")
class TemplateFragmentContractTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7889")
    @Test
    @DisplayName("the document of every page names its language")
    void theDocumentNamesItsLanguage() throws IOException {
        assertThat(document()).contains("<html lang=\\\"\").append(locale.toLanguageTag())");
    }

    /** The source that writes the document a page starts with. */
    private static String document() throws IOException {
        return Files.readString(Path.of("src", "main", "java", "org", "veridger", "admin", "page", "PageAssets.java"),
                StandardCharsets.UTF_8);
    }
}
