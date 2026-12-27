// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AttachmentFolders;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.BundleFile;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.TestBrowser;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The deliverables on the page of a record, in a real browser (as {@link VerificationScriptTest}). */
@VeridgerKind("INT")
@FullAdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class DeliverableGridScriptTest extends AttachmentFolders {

    private final MockMvc mvc;
    private final Seeds seeds;
    private final RecordDeliverableService deliverables;
    private final AttachmentStore store;

    /** Its folder holds the scripts and styles of the console and the page of the test that runs. */
    @RegisterExtension
    private final TestBrowser browser = TestBrowser.ofFiles(List.of(StaticAssets.THEME, StaticAssets.GRIDS, StaticAssets.MODULES));

    @BeforeEach
    void folders() {
        store.prepare();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10323")
    @ParameterizedTest
    @ValueSource(ints = {1600, 1280, 390})
    @DisplayName("The deliverables of a record are a grid, and the view button of an attached file opens the file in the dialog of the page")
    void theViewButtonOpensTheFile(int width) throws Exception {
        Seeds.Seeded project = seeds.project();
        String task = seeds.task(project, "Task with deliverables");
        String attachment = seeds.bundle(List.of(
                new BundleFile("closing-tasks.md", "text/markdown", "# Closed\n\nAll of them.".getBytes(StandardCharsets.UTF_8)),
                new BundleFile("docker-image.txt", "text/plain", "image".getBytes(StandardCharsets.UTF_8))));
        for (String reference : List.of("5ebe8183e407ec0fa1f3ff2ea89ff001aa2f7b07", "develop@8475d624c")) {
            deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "task", task,
                    "code_change", reference, Seeds.REASON, null, "Moved the round trip tests.", null, null, null, false,
                    attachment));
        }
        Browser owner = Browser.signedIn(mvc);
        String page = owner.perform(owner.get("/tasks/detail?id=" + task).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String view = owner.perform(owner.get("/attachments/" + attachment + "/view?seq=0").header("X-Veridger-Partial", "1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        JsonNode result = run(page, view, width);

        assertThat(result.get("grid").asBoolean()).isTrue();
        if (width >= 1280) {
            assertThat(result.get("columns").toString()).as("the columns of a grid %s wide", result.get("width"))
                    .doesNotContain(" none ");
        }
        assertThat(result.get("rows").asInt()).isEqualTo(2);
        assertThat(result.get("files").asInt()).as("a view and a download button for each file of each row").isEqualTo(4);
        assertThat(result.get("asked").asString()).endsWith("/attachments/" + attachment + "/view?seq=0");
        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("title").asString()).isEqualTo("closing-tasks.md");
        assertThat(result.get("content").asString()).contains("Closed", "All of them.");
        assertThat(result.get("sideways").asInt()).isLessThanOrEqualTo(0);
    }

    private JsonNode run(String html, String view, int width) throws Exception {
        Path folder = browser.folder();
        Files.writeString(folder.resolve("before.js"), """
                "use strict";
                const asked = [];
                const pageErrors = [];
                window.addEventListener("error", (event) => { pageErrors.push(String(event.message)); });
                window.fetch = async (url) => {
                  asked.push(String(url));
                  return new Response(%s, { headers: { "Content-Type": "text/html" } });
                };
                window.addEventListener("load", async () => {
                  const out = document.createElement("pre");
                  out.id = "grid-results";
                  const result = { pageErrors };
                  try {
                    while (!document.querySelector(".item-deliverables-table[data-vg-ready='true']")) {
                      await new Promise((resolve) => { setTimeout(resolve, 20); });
                    }
                    const grid = document.querySelector(".item-deliverables-table");
                    // the deliverables are one tab of the page; the grid draws its rows when its panel is shown
                    document.getElementById("task-deliverables-tab").click();
                    while (grid.querySelectorAll(".tabulator-row").length === 0) {
                      await new Promise((resolve) => { setTimeout(resolve, 20); });
                    }
                    await new Promise((resolve) => { requestAnimationFrame(() => requestAnimationFrame(resolve)); });
                    result.grid = grid.classList.contains("veridger-grid");
                    result.rows = grid.querySelectorAll(".tabulator-row").length;
                    result.files = [...grid.querySelectorAll(".attached-file")]
                      .filter((file) => file.querySelector("[data-attachment-details]") && file.querySelector("a[download]")).length;
                    result.columns = [...grid.querySelectorAll(".tabulator-col")].map((column) =>
                      column.textContent.trim() + " " + getComputedStyle(column).display + " " + column.getBoundingClientRect().width);
                    result.width = grid.getBoundingClientRect().width;
                    const dialog = document.getElementById("modal-history-attachment");
                    const shown = new Promise((resolve) => {
                      document.addEventListener("veridger:attachment", resolve, { once: true });
                    });
                    grid.querySelector("[data-attachment-details]").click();
                    await shown;
                    result.asked = asked[0];
                    result.open = dialog.open;
                    result.title = dialog.querySelector("h2").textContent;
                    result.content = dialog.querySelector(".attachment-viewer").textContent;
                    result.sideways = document.documentElement.scrollWidth - document.documentElement.clientWidth;
                  } catch (failure) {
                    result.scenarioError = String((failure && failure.stack) || failure);
                  }
                  out.textContent = JSON.stringify(result);
                  document.body.appendChild(out);
                });
                """.formatted(JsonMapper.shared().writeValueAsString(view)));
        Path file = folder.resolve("page.html");
        Files.writeString(file, StaticAssets.relative(html).replaceFirst("<head>", "<head><script src=\"before.js\"></script>"));
        // in real time: the grid draws the rows of the tab that is shown in a frame
        return ScenarioResults.inRealTime(browser.get(), file, "grid-results", "the scenario", width, 900);
    }
}
