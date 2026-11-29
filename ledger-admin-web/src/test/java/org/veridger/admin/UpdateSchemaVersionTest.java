// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.update.UpdateService;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/**
 * I-0108: the schema version of {@code /updates} is the one the product carries (its newest bundled schema file), not a
 * number kept by hand in a setting. A new {@code V{n}__*.sql} file must be followed without any other change.
 */
@AdminTest
class UpdateSchemaVersionTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UpdateService service;

    private static int newestBundledVersion() {
        List<MigrationFile> files = MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION);
        return files.get(files.size() - 1).version();
    }

    @Test
    @DisplayName("UPD-SCH-01: the update service reports the newest bundled schema version (V25 or later)")
    void serviceReportsTheBundledSchemaVersion() {
        int newest = newestBundledVersion();
        assertThat(newest).isGreaterThanOrEqualTo(25);
        assertThat(service.inspect().currentSchemaVersion()).isEqualTo(newest);
    }

    @Test
    @DisplayName("UPD-SCH-02: /updates shows the newest bundled schema version in both languages")
    void updatesPageShowsTheBundledSchemaVersion() throws Exception {
        String expected = "<dd class=\"code\">V" + newestBundledVersion() + "</dd>";
        Browser browser = Browser.signedIn(mvc);
        for (String language : List.of("en", "ko")) {
            String html = browser.perform(browser.get("/updates").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).contains(expected);
        }
    }
}
