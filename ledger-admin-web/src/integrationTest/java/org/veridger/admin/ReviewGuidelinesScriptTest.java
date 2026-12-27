// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.TestBrowser;
import tools.jackson.databind.JsonNode;

/**
 * The page of the review guidelines in a real browser engine (as {@link VerificationScriptTest}): the owner writes the text or takes
 * it from a file, and a file that is not UTF-8 or too long changes nothing and says so. A form that no script stops is recorded, not
 * sent.
 */
@VeridgerKind("UI")
@AdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class ReviewGuidelinesScriptTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.MODULES);
    private static final String BEFORE = """
            "use strict";
            window.awm = { posts: [], errors: [], bytes: null };
            // The bytes of the chosen file come from memory. The browser reads a file through another process in real time, which the
            // virtual time of the page does not wait for, so a scenario that waits by timers can look before the read has ended.
            File.prototype.arrayBuffer = () => Promise.resolve(window.awm.bytes.slice().buffer);
            window.addEventListener("error", (event) => { window.awm.errors.push(String(event.message)); });
            // a page from a file resolves the address of a form to a path that starts with the drive of the file on Windows
            const pathOf = (url) => new URL(String(url), window.location.href).pathname.replace(/^[/][A-Za-z]:/, "");
            window.fetch = (url, options) => {
              const body = options && options.body ? [...new URLSearchParams(options.body).entries()] : [];
              window.awm.posts.push({ path: pathOf(url),
                fields: body.map(([k, v]) => k + "=" + v) });
              return new Promise(() => {});
            };
            window.addEventListener("submit", (event) => {
              if (event.defaultPrevented) { return; }
              event.preventDefault();
              const form = event.target;
              window.awm.posts.push({ path: pathOf(form.action),
                fields: [...new FormData(form, event.submitter)].map(([k, v]) => k + "=" + v) });
            });
            window.awm.done = (results) => {
              const out = document.createElement("pre");
              out.id = "awm-results";
              out.textContent = JSON.stringify(Object.assign({ pageErrors: window.awm.errors }, results));
              document.body.appendChild(out);
            };
            """;
    private static final String SCENARIO = """
            setTimeout(async () => {
              try {
                const field = document.querySelector("#review-guidelines-file-field");
                const input = document.querySelector("#review-guidelines-file");
                const text = document.querySelector("#review-guidelines-text");
                const error = document.querySelector("#review-guidelines-file-error");
                const pick = async (bytes) => {
                  window.awm.bytes = bytes;
                  const files = new DataTransfer();
                  files.items.add(new File([bytes], "guidelines.md", { type: "text/markdown" }));
                  input.files = files.files;
                  input.dispatchEvent(new Event("change", { bubbles: true }));
                  await new Promise((resolve) => setTimeout(resolve, 300));
                };
                const shown = !field.hidden;
                await pick(new TextEncoder().encode("# 검수 지침\\n증거를 직접 연다.\\n"));
                const taken = text.value;
                const errorAfterUtf8 = !error.hidden;
                await pick(new Uint8Array([0x23, 0x20, 0xff, 0xfe, 0x41]));
                const notUtf8 = error.hidden ? "" : error.textContent;
                const told = document.activeElement === input
                    && input.getAttribute("aria-describedby").split(" ").includes(error.id);
                const keptAfterNotUtf8 = text.value;
                await pick(new TextEncoder().encode("x".repeat(text.maxLength + 1)));
                const tooLong = error.hidden ? "" : error.textContent;
                const keptAfterTooLong = text.value;
                document.querySelector("#review-guidelines-form").requestSubmit();
                await new Promise((resolve) => setTimeout(resolve, 100));
                // as long as the box allows once each CRLF is one line break
                await pick(new TextEncoder().encode("a\\r\\n".repeat(text.maxLength / 2)));
                const crlfTaken = error.hidden && text.value === "a\\n".repeat(text.maxLength / 2);
                window.awm.done({ crlfTaken, shown, taken, errorAfterUtf8, notUtf8, keptAfterNotUtf8, tooLong, keptAfterTooLong,
                  told, alert: error.getAttribute("role"), posts: window.awm.posts });
              } catch (failure) {
                window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
              }
            }, 100);
            """;

    private final MockMvc mvc;

    @RegisterExtension
    private final TestBrowser browser = TestBrowser.ofFiles(SCRIPTS);

    @VeridgerCase("PG_LEDGER_MCP-TC-UI-0157")
    @Test
    @DisplayName("the owner takes the text of a UTF-8 file into the box and sends it with the form; a file that is not UTF-8 or too "
            + "long leaves the box as it was and says why; without the script the file field stays hidden")
    void aFileFillsTheBox() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get("/reviews/guidelines")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(html).contains("id=\"review-guidelines-file-field\" class=\"form-field\" hidden");
        Files.writeString(browser.folder().resolve("before.js"), BEFORE);
        Files.writeString(browser.folder().resolve("scenario.js"), "\"use strict\";\n" + SCENARIO);
        String page = StaticAssets.relative(html).replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Path file = browser.folder().resolve("page.html");
        Files.writeString(file, page);

        JsonNode result = ScenarioResults.of(browser.get(), file, "awm-results", "the scenario", 1280, 800);

        String taken = "# 검수 지침\n증거를 직접 연다.\n";
        assertThat(result.path("scenarioError").isMissingNode()).as(result.toString()).isTrue();
        assertThat(result.path("pageErrors")).isEmpty();
        assertThat(result.path("shown").asBoolean()).isTrue();
        assertThat(result.path("taken").asString()).isEqualTo(taken);
        assertThat(result.path("errorAfterUtf8").asBoolean()).isFalse();
        assertThat(result.path("notUtf8").asString()).startsWith("The file is not UTF-8 text");
        assertThat(result.path("keptAfterNotUtf8").asString()).isEqualTo(taken);
        assertThat(result.path("tooLong").asString()).startsWith("The file has more than");
        assertThat(result.path("keptAfterTooLong").asString()).isEqualTo(taken);
        assertThat(result.path("told").asBoolean()).as("the focus is on the field that the sentence describes").isTrue();
        assertThat(result.path("alert").isNull()).as("the sentence is no alert of its own").isTrue();
        assertThat(result.path("crlfTaken").asBoolean()).as("a CRLF file is measured as the box counts it").isTrue();
        JsonNode post = result.path("posts").get(0);
        assertThat(post.path("path").asString()).isEqualTo("/reviews/guidelines");
        assertThat(post.path("fields").valueStream().map(JsonNode::asString)).contains("guidelines=" + taken);
    }
}
