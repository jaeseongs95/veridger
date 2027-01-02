// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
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

        assertThat(cacheOf(browser, script.group(1))).contains("max-age=31536000", "public", "immutable");
        assertThat(cacheOf(browser, "/app/theme-init.js")).contains("max-age=3600", "public").doesNotContain("immutable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWC05")
    @Test
    @DisplayName("every answer for a file named after its content names Accept-Encoding in Vary exactly once: compressed, as it "
            + "is and not modified")
    void everyAnswerForAnAssetVariesWithTheEncoding() throws Exception {
        Browser browser = new Browser(mvc);
        String document = browser.perform(browser.get("/login")).andReturn().getResponse().getContentAsString();
        Matcher script = Pattern.compile("<script type=\"module\" src=\"(/app/assets/[^\"]+)\"").matcher(document);
        assertThat(script.find()).as("the page names its script").isTrue();
        String address = script.group(1);

        for (String accepted : List.of("br", "identity")) {
            MockHttpServletResponse sent = browser.perform(browser.get(address).header(HttpHeaders.ACCEPT_ENCODING, accepted))
                    .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(variesWithTheEncoding(sent)).as(accepted).isEqualTo(1);

            MockHttpServletResponse kept = browser.perform(browser.get(address)
                    .header(HttpHeaders.ACCEPT_ENCODING, accepted)
                    .header(HttpHeaders.IF_MODIFIED_SINCE,
                            Objects.requireNonNull(sent.getHeader(HttpHeaders.LAST_MODIFIED))))
                    .andExpect(status().isNotModified()).andReturn().getResponse();
            assertThat(variesWithTheEncoding(kept)).as(accepted + ", not modified").isEqualTo(1);
        }
    }

    private static long variesWithTheEncoding(MockHttpServletResponse response) {
        return response.getHeaders(HttpHeaders.VARY).stream().flatMap(value -> Arrays.stream(value.split(",")))
                .filter(name -> name.strip().equalsIgnoreCase(HttpHeaders.ACCEPT_ENCODING)).count();
    }

    private String cacheOf(Browser browser, String address) throws Exception {
        return Objects.requireNonNull(browser.perform(browser.get(address)).andExpect(status().isOk()).andReturn()
                .getResponse().getHeader(HttpHeaders.CACHE_CONTROL), address);
    }
}
