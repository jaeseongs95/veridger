// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;

/** How long a browser may keep the static files of the pages. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class AssetCachingTest {

    private final MockMvc mvc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10767")
    @Test
    @DisplayName("a file named after its content is kept for a year without asking again, and one of a fixed name for an hour")
    void cacheOfStaticFiles() throws Exception {
        Browser browser = new Browser(mvc);
        String document = browser.perform(browser.get("/login")).andReturn().getResponse().getContentAsString();
        Matcher script = Pattern.compile("<script type=\"module\" src=\"(/app/assets/[^\"]+)\"").matcher(document);
        assertThat(script.find()).as("the page names its script").isTrue();

        assertThat(cacheOf(browser, script.group(1))).contains("max-age=31536000", "private", "immutable");
        assertThat(cacheOf(browser, "/app/theme-init.js")).contains("max-age=3600", "private").doesNotContain("immutable");
    }

    private String cacheOf(Browser browser, String address) throws Exception {
        return Objects.requireNonNull(browser.perform(browser.get(address)).andExpect(status().isOk()).andReturn()
                .getResponse().getHeader(HttpHeaders.CACHE_CONTROL), address);
    }
}
