// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.update.UpdateService;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/**
 * the schema version of {@code /updates} is the one the product carries (its newest bundled schema file), not a
 * number kept by hand in a setting. A new {@code V{n}__*.sql} file must be followed without any other change.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class UpdateSchemaVersionTest {

    private final MockMvc mvc;

    private final UpdateService service;

    private static int newestBundledVersion() {
        List<MigrationFile> files = MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION);
        return files.getLast().version();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7919")
    @Test
    @DisplayName("UPD-SCH-01: the update service reports the newest bundled schema version (V25 or later)")
    void serviceReportsTheBundledSchemaVersion() {
        int newest = newestBundledVersion();
        assertThat(newest).isGreaterThanOrEqualTo(25);
        assertThat(service.inspect().currentSchemaVersion()).isEqualTo(newest);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7920")
    @Test
    @DisplayName("UPD-SCH-02: /updates is told the newest bundled schema version in both languages")
    void updatesPageShowsTheBundledSchemaVersion() throws Exception {
        int newest = newestBundledVersion();
        Browser browser = Browser.signedIn(mvc);
        for (String language : List.of("en", "ko")) {
            Page page = Page.of(browser.perform(browser.get("/updates").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                    .andExpect(status().isOk()));
            assertThat(page.text("/app/locale")).isEqualTo(language);
            assertThat(page.at("/update/currentSchemaVersion").asInt()).isEqualTo(newest);
        }
    }
}
