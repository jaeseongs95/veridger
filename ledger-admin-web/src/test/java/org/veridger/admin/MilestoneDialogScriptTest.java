// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.MilestoneService;
import org.veridger.domain.rule.HistoryEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The script of the milestone page ({@code admin-ui.js}) run in a real browser engine on the page the application renders: the
 * page is rendered by the application (MockMvc, an owner session), saved with the scripts and styles of the application next to
 * it, and opened from the disk by a headless Chrome or Edge, which runs every script of the page and then a scenario of the test,
 * and prints the page with the results of the scenario ({@code --dump-dom}). The requests the scripts would send are recorded,
 * not sent: {@code fetch} answers nothing, and a form that the scripts do not stop is stopped and recorded. What the server
 * does with the requests is tested in {@link MilestoneWorkspaceTest}.
 *
 * <p>The browser is looked up at the usual places of Chrome, Chromium and Edge (the GitHub runners and the development PCs have
 * one); the test fails, it is not skipped, when there is none.
 */
@AdminTest
class MilestoneDialogScriptTest {

    private static final List<String> SCRIPTS = List.of("local-time.js", "passkey.js", "admin-shell.js", "admin-ui.js",
            "admin-navigation.js");
    private static final List<String> STYLES = List.of("tokens.css", "admin.css");
    private static final List<String> BROWSERS = List.of(
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
            "/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser",
            "/snap/bin/chromium", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"awm-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Runs before every script of the page: records what would be sent ({@code fetch}, and a form submission that no script
     * stopped) and gives the scenario its helpers.
     */
    private static final String BEFORE = """
            "use strict";
            window.awm = { posts: [], errors: [] };
            window.addEventListener("error", (event) => { window.awm.errors.push(String(event.message)); });
            window.fetch = (url, options) => {
              const body = options && options.body ? [...new URLSearchParams(options.body).entries()] : [];
              window.awm.posts.push({ via: "fetch", method: (options && options.method) || "GET",
                path: new URL(String(url), window.location.href).pathname, fields: body.map(([k, v]) => k + "=" + v) });
              return new Promise(() => {});
            };
            window.addEventListener("submit", (event) => {
              if (event.defaultPrevented) { return; }
              event.preventDefault();
              const form = event.target;
              window.awm.posts.push({ via: "form", method: form.method, path: new URL(form.action).pathname,
                fields: [...new FormData(form, event.submitter)].map(([k, v]) => k + "=" + v) });
            });
            window.awm.q = (selector) => document.querySelector(selector);
            window.awm.checked = () => [...document.querySelectorAll("input.milestone-select-box")]
              .filter((box) => box.checked).map((box) => box.value);
            window.awm.toast = () => [...document.querySelectorAll("#ui-toast .toast")].map((item) => item.textContent);
            window.awm.dialog = () => {
              const q = window.awm.q;
              const group = (state) => {
                const section = q(`[data-ms-group="${state}"]`);
                return section.hidden ? null : [...section.querySelectorAll("[data-ms-group-list] li")].map((li) => li.textContent);
              };
              return { open: q("#modal-milestone-lifecycle").open, force: q("[data-ms-modal-force]").value,
                status: q("[data-ms-modal-status]").value, forceNotice: !q("[data-ms-force-notice]").hidden,
                action: q("#milestone-lifecycle-modal-form").getAttribute("action"),
                ready: group("READY_TO_CLOSE"), empty: group("EMPTY"), blocked: group("BLOCKED"),
                inputs: [...document.querySelectorAll("[data-ms-modal-inputs] input")].map((i) => i.name + "=" + i.value) };
            };
            window.awm.close = () => window.awm.q("#modal-milestone-lifecycle [data-modal-close]").click();
            window.awm.done = (results) => {
              const out = document.createElement("pre");
              out.id = "awm-results";
              out.textContent = JSON.stringify(Object.assign({ pageErrors: window.awm.errors }, results));
              document.body.appendChild(out);
            };
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private MilestoneService milestones;
    @Autowired
    private JdbcClient jdbc;

    @TempDir
    private Path work;

    @Test
    @DisplayName("AWM-13: in the browser, the bulk dialog groups the selection by readiness and asks for force only when a milestone that is not ready is in it: the ready selection sends force=false without the notice; empty and blocked ones send force=true with the notice and both groups; confirming posts the bulk form with every identifier")
    void awm13_bulkDialogComputesForceAndGroups() throws Exception {
        var project = seeds.project();
        String ready = readyMilestone(project, "r-ready");
        List<String> others = new ArrayList<>();
        for (String name : List.of("e-empty-1", "e-empty-2", "e-empty-3")) {
            others.add(milestone(project, name));
        }
        String blocked = blockedMilestone(project, "b-blocked");
        others.add(blocked);

        JsonNode result = run(project, others, """
                const awm = window.awm;
                const r = {};
                awm.q("[data-milestone-select='READY_TO_CLOSE']").click();
                r.readyChecked = awm.checked();
                r.count = awm.q("[data-milestone-selected-count]").textContent.trim();
                awm.q("[data-milestone-bulk-action='CLOSED']").click();
                r.readyDialog = awm.dialog();
                awm.close();
                r.closedByCancel = !awm.q("#modal-milestone-lifecycle").open;
                awm.q("[data-milestone-select='CLEAR']").click();
                for (const id of awm.input) {
                  [...document.querySelectorAll("input.milestone-select-box")].find((box) => box.value === id).click();
                }
                awm.q("[data-milestone-bulk-action='CLOSED']").click();
                r.mixedDialog = awm.dialog();
                r.postsBeforeConfirm = awm.posts.length;
                awm.q("[data-ms-modal-submit]").click();
                r.posts = awm.posts;
                awm.done(r);
                """);

        assertThat(texts(result.get("readyChecked"))).containsExactly(ready);
        assertThat(result.get("count").asString()).isEqualTo("1 / 50 selected");
        JsonNode readyDialog = result.get("readyDialog");
        assertThat(readyDialog.get("open").asBoolean()).isTrue();
        assertThat(readyDialog.get("force").asString()).isEqualTo("false");
        assertThat(readyDialog.get("forceNotice").asBoolean()).isFalse();
        assertThat(texts(readyDialog.get("ready"))).containsExactly("r-ready");
        assertThat(readyDialog.get("empty").isNull()).isTrue();
        assertThat(result.get("closedByCancel").asBoolean()).isTrue();
        JsonNode mixed = result.get("mixedDialog");
        assertThat(mixed.get("force").asString()).isEqualTo("true");
        assertThat(mixed.get("status").asString()).isEqualTo("CLOSED");
        assertThat(mixed.get("forceNotice").asBoolean()).isTrue();
        assertThat(mixed.get("ready").isNull()).isTrue();
        assertThat(texts(mixed.get("empty"))).containsExactlyInAnyOrder("e-empty-1", "e-empty-2", "e-empty-3");
        assertThat(texts(mixed.get("blocked"))).containsExactly("b-blocked");
        assertThat(mixed.get("action").asString()).isEqualTo("/milestones/status/bulk");
        assertThat(texts(mixed.get("inputs"))).containsExactlyInAnyOrderElementsOf(
                others.stream().map(id -> "milestoneIds=" + id).toList());
        assertThat(result.get("postsBeforeConfirm").asInt()).isZero();
        JsonNode post = result.get("posts").get(0);
        assertThat(result.get("posts").size()).isEqualTo(1);
        assertThat(post.get("path").asString()).endsWith("/milestones/status/bulk");
        assertThat(texts(post.get("fields"))).contains("force=true", "status=CLOSED", "project=" + project.project())
                .containsAll(others.stream().map(id -> "milestoneIds=" + id).toList());
    }

    @Test
    @DisplayName("AWM-14: in the browser, the quick selection checks at most the cap of the page and says so; a box checked beyond the cap is unchecked again with the same message")
    void awm14_quickSelectionStopsAtTheCap() throws Exception {
        var project = seeds.project();
        for (int i = 0; i <= MilestoneService.MAX_BULK_STATUS; i++) {
            milestones.add(project.project(), "empty-" + i, null);
        }

        JsonNode result = run(project, List.of(), """
                const awm = window.awm;
                const r = {};
                awm.q("[data-milestone-select='EMPTY']").click();
                r.selected = awm.checked().length;
                r.count = awm.q("[data-milestone-selected-count]").textContent.trim();
                r.toastsAfterQuickSelect = awm.toast();
                const left = [...document.querySelectorAll("input.milestone-select-box")].find((box) => !box.checked);
                if (left) { left.click(); }
                r.leftChecked = left ? left.checked : null;
                r.selectedAfterClick = awm.checked().length;
                r.toastsAfterClick = awm.toast().length;
                awm.done(r);
                """);

        assertThat(result.get("selected").asInt()).isEqualTo(MilestoneService.MAX_BULK_STATUS);
        assertThat(result.get("count").asString()).isEqualTo("50 / 50 selected");
        assertThat(texts(result.get("toastsAfterQuickSelect")))
                .containsExactly("You can select up to 50 milestones at once.");
        assertThat(result.get("leftChecked").asBoolean()).isFalse();
        assertThat(result.get("selectedAfterClick").asInt()).isEqualTo(MilestoneService.MAX_BULK_STATUS);
        assertThat(result.get("toastsAfterClick").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("AWM-15: in the browser, closing one milestone that is not ready opens the confirmation (the single action, its identifier, force=true) and sends nothing, also after the page script is set up again as the in-page navigation does after it replaces the page; a ready milestone is sent at once")
    void awm15_singleCloseOfABlockedMilestoneIsIntercepted() throws Exception {
        var project = seeds.project();
        String blocked = blockedMilestone(project, "b-blocked");
        String ready = readyMilestone(project, "r-ready");

        JsonNode result = run(project, List.of(blocked, ready), """
                const awm = window.awm;
                const [blocked, ready] = awm.input;
                const closeButton = (id) => [...document.querySelectorAll("form[data-milestone-single-form]")]
                  .find((form) => form.dataset.milestoneId === id && form.dataset.targetStatus === "CLOSED")
                  .querySelector("button[type='submit']");
                const r = { rounds: [] };
                for (let round = 0; round < 2; round++) {
                  if (round === 1) { document.dispatchEvent(new Event("veridger:page")); }
                  closeButton(blocked).click();
                  r.rounds.push({ dialog: awm.dialog(), posts: awm.posts.length });
                  awm.close();
                }
                closeButton(ready).click();
                r.posts = awm.posts;
                awm.done(r);
                """);

        for (JsonNode round : result.get("rounds")) {
            assertThat(round.get("posts").asInt()).isZero();
            JsonNode dialog = round.get("dialog");
            assertThat(dialog.get("open").asBoolean()).isTrue();
            assertThat(dialog.get("action").asString()).isEqualTo("/milestones/status");
            assertThat(texts(dialog.get("inputs"))).containsExactly("milestoneId=" + blocked);
            assertThat(dialog.get("force").asString()).isEqualTo("true");
            assertThat(texts(dialog.get("blocked"))).containsExactly("b-blocked");
        }
        assertThat(result.get("rounds").size()).isEqualTo(2);
        assertThat(result.get("posts").size()).isEqualTo(1);
        JsonNode post = result.get("posts").get(0);
        assertThat(post.get("path").asString()).endsWith("/milestones/status");
        assertThat(texts(post.get("fields"))).contains("milestoneId=" + ready, "status=CLOSED", "force=false");
    }

    /** Renders the milestone page of the project, runs the page with the scenario in the browser and answers its results. */
    private JsonNode run(Seeds.Seeded project, List<String> input, String scenario) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get("/milestones?project=" + project.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Files.createDirectories(work.resolve("js"));
        Files.createDirectories(work.resolve("css"));
        for (String script : SCRIPTS) {
            copy("static/js/" + script, work.resolve("js").resolve(script));
        }
        for (String style : STYLES) {
            copy("static/css/" + style, work.resolve("css").resolve(style));
        }
        Files.writeString(work.resolve("before.js"), BEFORE + "window.awm.input = " + JSON.writeValueAsString(input) + ";\n");
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\ntry {\n" + scenario + """
                } catch (failure) {
                  window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                """);
        String page = html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("src=\"js/admin-ui.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        Path file = work.resolve("milestones.html");
        Files.writeString(file, page);
        JsonNode results = JSON.readTree(results(file));
        assertThat(results.path("scenarioError").isMissingNode()).as("the scenario ran to its end: %s",
                results.path("scenarioError")).isTrue();
        assertThat(texts(results.get("pageErrors"))).as("errors of the scripts of the page").isEmpty();
        return results;
    }

    /**
     * Opens the page in the headless browser (its own empty profile in the temporary directory, no extension, no network
     * resource: every file is on the disk) and answers the text of the results the scenario wrote into the page.
     */
    private String results(Path page) throws IOException, InterruptedException {
        String browser = BROWSERS.stream().filter(candidate -> Files.isExecutable(Path.of(candidate))).findFirst()
                .orElseThrow(() -> new AssertionError("no Chrome, Chromium or Edge at " + BROWSERS
                        + ": the script tests of the admin web need one"));
        Path out = work.resolve("dom.html");
        Path err = work.resolve("browser.log");
        // --no-sandbox: the page is the test's own file, and the sandbox of a headless browser is not available on every
        // runner (unprivileged user namespaces); nothing from the network is loaded.
        Process process = new ProcessBuilder(browser, "--headless=new", "--no-sandbox", "--disable-gpu", "--no-first-run",
                "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--user-data-dir=" + work.resolve("profile"), "--virtual-time-budget=5000", "--dump-dom",
                page.toUri().toString())
                .redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        // The browser starts helper processes that outlive it for a moment and keep files of the profile open; they are
        // collected while it runs and waited for, so the temporary directory can be removed after the test.
        Set<ProcessHandle> helpers = new HashSet<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
            process.descendants().forEach(helpers::add);
            if (System.nanoTime() > deadline) {
                helpers.forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("the browser did not finish within 120 seconds");
            }
        }
        for (ProcessHandle helper : helpers) {
            helper.onExit().completeOnTimeout(helper, 30, TimeUnit.SECONDS).join();
            helper.destroyForcibly();
        }
        deleteProfile(work.resolve("profile"));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        assertThat(matcher.find()).as("the results of the scenario (exit %d, log %s)", process.exitValue(),
                Files.readString(err, StandardCharsets.UTF_8)).isTrue();
        return matcher.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
    }

    /**
     * Removes the profile of the browser. On Windows the browser gives its cache folders an access list for its sandboxed
     * network process only, without the user; the owner of a file may still change its access list, so the owner takes full
     * control back before it lists and deletes the folder. A link is deleted as a link, never followed.
     */
    private static void deleteProfile(Path path) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl != null && !Files.isSymbolicLink(path)) {
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) {
                    deleteProfile(child);
                }
            }
        }
        Files.delete(path);
    }

    private static void copy(String resource, Path target) throws IOException {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            Files.copy(in, target);
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private String milestone(Seeds.Seeded project, String name) {
        milestones.add(project.project(), name, null);
        return milestones.list(project.project(), true).stream().filter(m -> Objects.equals(name, m.name())).findFirst()
                .orElseThrow().id();
    }

    /** A milestone with one open task. */
    private String blockedMilestone(Seeds.Seeded project, String name) {
        String id = milestone(project, name);
        milestones.changeItemLink(project.project(), id, HistoryEntity.TASK, seeds.task(project, "open work of " + name), true);
        return id;
    }

    /** A milestone whose one task is cancelled: every item is closed, so it is ready to close. */
    private String readyMilestone(Seeds.Seeded project, String name) {
        String id = milestone(project, name);
        String task = seeds.task(project, "finished work of " + name);
        milestones.changeItemLink(project.project(), id, HistoryEntity.TASK, task, true);
        jdbc.sql("UPDATE task SET state = 'CANCELLED' WHERE project_id = :project AND id = :id")
                .param("project", project.project()).param("id", task).update();
        return id;
    }
}
