// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.TestBrowser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The line under the list of prepared attachment locations, which shows the whole path that the narrow list cuts off. */
@VeridgerKind("UI")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class AttachmentChoiceLineScriptTest {

    /** A folder name as long as a location name may be, with no place where a line could break. */
    private static final String LONG_NAME = "e".repeat(63);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(390, 844);

    /** Two prepared places besides the folder of the installation, so that the page offers the list. */
    @DynamicPropertySource
    static void preparedPlaces(DynamicPropertyRegistry registry) {
        try {
            Path base = Files.createTempDirectory("ledger-admin-choice").toRealPath();
            Path first = Files.createDirectories(base.resolve(LONG_NAME + "1"));
            Path second = Files.createDirectories(base.resolve(LONG_NAME + "2"));
            registry.add("ledger.attachments.allowed-directories", () -> first + "," + second);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UI-0158")
    @Test
    @DisplayName("On a phone, the whole path of the chosen attachment location stays inside the screen and follows the choice")
    void theWholePathFitsAPhone() {
        DevToolsBrowser browser = chrome.get();
        String base = "http://127.0.0.1:" + port;
        browser.setViewport(390, 844, true);
        browser.open(base + "/login");
        browser.submit("(() => { const field = document.getElementById('token'); field.value = " + JSON.writeValueAsString(AdminTestSettings.TOKEN)
                + "; field.form.requestSubmit(); return true; })()");
        browser.open(base + "/attachments");

        browser.evaluate("""
                (() => {
                  const list = document.getElementById('attachment-storage-path');
                  list.selectedIndex = [...list.options].findIndex(option => option.value.endsWith('1'));
                  list.dispatchEvent(new Event('change', {bubbles: true}));
                  return true;
                })()""");
        browser.settle();
        JsonNode seen = browser.evaluate("""
                (() => {
                  const line = document.getElementById('attachment-storage-chosen');
                  return {chosen: document.getElementById('attachment-storage-path').value, line: line.textContent,
                    lineWidth: line.clientWidth, lineContent: line.scrollWidth, page: document.documentElement.scrollWidth};
                })()""");

        assertThat(seen.path("line").asString()).isEqualTo(seen.path("chosen").asString()).endsWith(LONG_NAME + "1");
        assertThat(seen.path("lineContent").asInt()).as("the line holds the whole path").isLessThanOrEqualTo(seen.path("lineWidth").asInt());
        assertThat(seen.path("page").asInt()).as("the page does not scroll sideways").isLessThanOrEqualTo(390);
    }
}
