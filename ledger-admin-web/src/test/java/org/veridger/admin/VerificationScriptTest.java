// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.HeadlessBrowser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * VER-34 .. VER-35: the verification screens in a real browser engine (as {@link MilestoneDialogScriptTest}): the page the application
 * renders is saved with its scripts and styles and opened by a headless Chrome or Edge, which runs the scripts and a scenario of
 * the test. A form that no script stops is recorded, not sent.
 */
@AdminTest
class VerificationScriptTest {

    private static final List<String> SCRIPTS = List.of("theme-init.js", "local-time.js", "passkey.js", "admin-shell.js",
            "admin-ui.js", "admin-navigation.js");
    private static final List<String> STYLES = List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css",
            "utilities.css");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"awm-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BEFORE = """
            "use strict";
            window.awm = { posts: [], errors: [] };
            window.addEventListener("error", (event) => { window.awm.errors.push(String(event.message)); });
            window.fetch = (url, options) => {
              const body = options && options.body ? [...new URLSearchParams(options.body).entries()] : [];
              window.awm.posts.push({ method: (options && options.method) || "GET",
                path: new URL(String(url), window.location.href).pathname, fields: body.map(([k, v]) => k + "=" + v) });
              return new Promise(() => {});
            };
            window.addEventListener("submit", (event) => {
              if (event.defaultPrevented) { return; }
              event.preventDefault();
              const form = event.target;
              window.awm.posts.push({ method: form.method, path: new URL(form.action).pathname,
                fields: [...new FormData(form, event.submitter)].map(([k, v]) => k + "=" + v) });
            });
            window.awm.q = (selector) => document.querySelector(selector);
            window.awm.shown = (selector) => {
              const el = document.querySelector(selector);
              return !!el && !el.hidden && el.offsetParent !== null;
            };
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
    private GrantService grants;
    @Autowired
    private RecordVerificationService records;
    @Autowired
    private ProjectAttributeService attributes;
    @Autowired
    private MilestoneService milestones;
    @Autowired
    private TestSyncService testSync;
    @Autowired
    private BatchService batch;

    @TempDir
    private Path work;

    private Seeds.Seeded project() {
        Seeds.Seeded project = seeds.project();
        seeds.requireVerification(project);
        grants.grant(new GrantService.GrantCommand(Seeds.AUTHOR, project.project(), List.of("verification_record"), null,
                null), TestOwners.OWNER);
        return project;
    }

    private String record(Seeds.Seeded project, String task, String outcome) {
        return records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new RecordVerificationCommand.TargetInput("task", task)), "Ran the checks.",
                List.of(new RecordVerificationCommand.ItemInput("the check", null, null, null, outcome)), outcome,
                Seeds.REASON, null, null, null)).id();
    }

    @Test
    @DisplayName("VER-34: in the browser, the state panel warns only when the completion is chosen, shows the waiver field then, names the button after a waiver reason, and sends the reason with the form")
    void completionWarningAndWaiver() throws Exception {
        Seeds.Seeded project = project();
        String task = seeds.task(project, "Task to complete");
        record(project, task, "FAIL");

        JsonNode result = run("/tasks/detail?id=" + task, """
                const awm = window.awm;
                const r = {};
                awm.q("#status-open-sheet").click();
                const to = awm.q("#status-to");
                const choose = (value) => { to.value = value; to.dispatchEvent(new Event("change", { bubbles: true })); };
                r.noteAtStart = awm.shown("#status-verification-note");
                r.waiverAtStart = awm.shown("#status-waiver-field");
                choose("COMPLETED");
                r.noteOnCompletion = awm.shown("#status-verification-note");
                r.live = awm.q("#status-verification-note").getAttribute("aria-live");
                r.waiverOnCompletion = awm.shown("#status-waiver-field");
                r.labelWithoutReason = awm.q("#status-submit").textContent.trim();
                const waiver = awm.q("#status-waiver");
                waiver.value = "The bench is broken.";
                waiver.dispatchEvent(new Event("input", { bubbles: true }));
                r.labelWithReason = awm.q("#status-submit").textContent.trim();
                choose("CANCELLED");
                r.noteOnOther = awm.shown("#status-verification-note");
                r.waiverOnOther = awm.shown("#status-waiver-field");
                r.labelOnOther = awm.q("#status-submit").textContent.trim();
                choose("COMPLETED");
                awm.q("#status-reason").value = "the owner decided this at the console";
                awm.q("#status-submit").click();
                r.posts = awm.posts;
                r.card = awm.shown("#verification-card");
                r.status = awm.q("#verification-status").textContent.trim();
                awm.done(r);
                """);

        assertThat(result.get("noteAtStart").asBoolean()).isFalse();
        assertThat(result.get("waiverAtStart").asBoolean()).isFalse();
        assertThat(result.get("noteOnCompletion").asBoolean()).isTrue();
        assertThat(result.get("live").asString()).isEqualTo("polite");
        assertThat(result.get("waiverOnCompletion").asBoolean()).isTrue();
        assertThat(result.get("labelWithoutReason").asString()).isEqualTo("Change state");
        assertThat(result.get("labelWithReason").asString()).isEqualTo("Complete with waived verification");
        JsonNode post = result.get("posts").get(0);
        assertThat(post.get("path").asString()).endsWith("/tasks/status");
        assertThat(texts(post.get("fields"))).contains("to=COMPLETED", "verificationWaivedReason=The bench is broken.");
        assertThat(result.get("noteOnOther").asBoolean()).isFalse();
        assertThat(result.get("waiverOnOther").asBoolean()).isFalse();
        assertThat(result.get("labelOnOther").asString()).isEqualTo("Change state");
        assertThat(result.get("card").asBoolean()).isTrue();
        assertThat(result.get("status").asString()).isEqualTo("Verified: failed");
    }

    @Test
    @DisplayName("VER-35: in the browser, the menu item of the list is current, the waiver reason is a visible row under its completion that the result cell names, and the detail page opens the retraction dialog with a required reason")
    void listAndDetail() throws Exception {
        Seeds.Seeded project = project();
        String task = seeds.task(project, "Task to check");
        String id = record(project, task, "PASS");
        String other = seeds.task(project, "Task completed without a check");
        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.form("/tasks/status", Form.of("id", other, "version", "1", "to", "COMPLETED", "reason",
                "the owner decided this at the console", "verificationWaivedReason", "No bench this week."),
                owner.csrfOf("/tasks/detail?id=" + other))).andExpect(status().is3xxRedirection());

        JsonNode list = run("/verifications?project=" + project.project(), """
                const awm = window.awm;
                const r = {};
                r.current = awm.q("a[aria-current='page']").getAttribute("href");
                const row = awm.q(".waiver-row td");
                r.waiverShown = awm.shown(".waiver-row td");
                r.waiverText = row.textContent.replace(/\\s+/g, " ").trim();
                r.describedBy = awm.q("[data-verification-row='waiver'] td[aria-describedby]").getAttribute("aria-describedby");
                r.rowId = row.id;
                awm.done(r);
                """);
        assertThat(list.get("current").asString()).endsWith("/verifications");
        assertThat(list.get("waiverShown").asBoolean()).isTrue();
        assertThat(list.get("waiverText").asString()).contains("No bench this week.");
        assertThat(list.get("describedBy").asString()).isEqualTo(list.get("rowId").asString());

        JsonNode detail = run("/verifications/" + id, """
                const awm = window.awm;
                const r = {};
                r.dialogBefore = awm.q("#modal-verification-retract").open;
                awm.q("#verification-retract-open").click();
                r.dialogAfter = awm.q("#modal-verification-retract").open;
                r.required = awm.q("#retract-reason").required;
                r.minLength = awm.q("#retract-reason").minLength;
                awm.q("#retract-reason").value = "Recorded against the wrong task by mistake.";
                awm.q("#verification-retract-form button[type='submit']").click();
                r.posts = awm.posts;
                awm.done(r);
                """);
        assertThat(detail.get("dialogBefore").asBoolean()).isFalse();
        assertThat(detail.get("dialogAfter").asBoolean()).isTrue();
        assertThat(detail.get("required").asBoolean()).isTrue();
        assertThat(detail.get("minLength").asInt()).isEqualTo(10);
        assertThat(detail.get("posts").get(0).get("path").asString()).endsWith("/verifications/" + id + "/retract");
        assertThat(texts(detail.get("posts").get(0).get("fields")))
                .contains("reason=Recorded against the wrong task by mistake.");
    }

    @Test
    @DisplayName("Retraction 4xx failure automatically reopens the retraction dialog with error alert and preserved reason; retracted timestamp is localized")
    void retractFailureReopensModalAndLocalizesRetractedTimestamp() throws Exception {
        Seeds.Seeded project = project();
        String task = seeds.task(project, "Task for retract recovery");
        String id = record(project, task, "PASS");
        String uri = "/verifications/" + id;
        Browser owner = Browser.signedIn(mvc);

        String failedHtml = owner.perform(owner.form(uri + "/retract", Form.of("reason", "short"), owner.csrfOf(uri)))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        JsonNode recovery = runHtml(failedHtml, """
                const awm = window.awm;
                const dialog = awm.q("#modal-verification-retract");
                const alert = dialog ? dialog.querySelector("[role='alert']") : null;
                const reason = awm.q("#retract-reason");
                awm.done({
                  open: Boolean(dialog && dialog.open),
                  hasAlert: Boolean(alert && alert.textContent.trim().length > 0),
                  reasonValue: reason ? reason.value : null
                });
                """);
        assertThat(recovery.get("open").asBoolean()).isTrue();
        assertThat(recovery.get("hasAlert").asBoolean()).isTrue();
        assertThat(recovery.get("reasonValue").asString()).isEqualTo("short");

        owner.perform(owner.form(uri + "/retract",
                Form.of("reason", "Recorded against the wrong task by mistake.", "operationKey", UUID.randomUUID().toString()),
                owner.csrfOf(uri))).andExpect(status().is3xxRedirection());
        JsonNode retracted = run(uri, """
                const time = document.querySelector("#verification-retracted time[datetime]");
                window.awm.done({
                  hasTime: Boolean(time),
                  datetime: time ? time.getAttribute("datetime") : "",
                  title: time ? time.title : "",
                  text: time ? time.textContent.trim() : ""
                });
                """);
        assertThat(retracted.get("hasTime").asBoolean()).isTrue();
        assertThat(retracted.get("title").asString()).isEqualTo(retracted.get("datetime").asString());
        assertThat(retracted.get("text").asString()).isNotEmpty().isNotEqualTo(retracted.get("datetime").asString());
    }

    @Test
    @DisplayName("In the browser, the status panel warns about unmet tests only on completion, shows the test waiver field, updates the submit label, and posts testsWaivedReason")
    void testGateCompletionWarningAndWaiverInBrowser() throws Exception {
        Seeds.Seeded project = seeds.project();
        attributes.set(project.project(), List.of(
                new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantService.GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("test_sync", "test_scope"), null, null), TestOwners.OWNER);
        milestones.add(project.project(), "15.1.0", null);
        String msId = milestones.list(project.project(), true).getFirst().id();
        testSync.sync(Seeds.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), project.project(), null, null,
                null, List.of("15.1.0"), false,
                List.of(new CaseInput("UI", "ui::gate", "UI gate check", "Verify task test gate UI flow.",
                        null, null, null, "P1", "junit", null, null, false)),
                List.of(), "c1", Seeds.REASON));
        String task = seeds.task(project, "Task blocked by test gate");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.TestScope(project.project(), "task", task, "add", null, null, "INCLUDE", "PREFIX",
                        "ui::", null, Seeds.REASON)));

        JsonNode result = run("/tasks/detail?id=" + task, """
                const awm = window.awm;
                const r = {};
                awm.q("#status-open-sheet").click();
                const to = awm.q("#status-to");
                const choose = (value) => { to.value = value; to.dispatchEvent(new Event("change", { bubbles: true })); };
                r.noteAtStart = awm.shown("#status-tests-note");
                r.waiverAtStart = awm.shown("#status-tests-waiver-field");
                choose("COMPLETED");
                r.noteOnCompletion = awm.shown("#status-tests-note");
                r.waiverOnCompletion = awm.shown("#status-tests-waiver-field");
                r.labelWithoutReason = awm.q("#status-submit").textContent.trim();
                const waiver = awm.q("#status-tests-waiver");
                waiver.value = "Lab device offline";
                waiver.dispatchEvent(new Event("input", { bubbles: true }));
                r.labelWithReason = awm.q("#status-submit").textContent.trim();
                choose("CANCELLED");
                r.noteOnOther = awm.shown("#status-tests-note");
                r.waiverOnOther = awm.shown("#status-tests-waiver-field");
                choose("COMPLETED");
                awm.q("#status-reason").value = "the owner decided this at the console";
                awm.q("#status-submit").click();
                r.posts = awm.posts;
                awm.done(r);
                """);

        assertThat(result.get("noteAtStart").asBoolean()).isFalse();
        assertThat(result.get("waiverAtStart").asBoolean()).isFalse();
        assertThat(result.get("noteOnCompletion").asBoolean()).isTrue();
        assertThat(result.get("waiverOnCompletion").asBoolean()).isTrue();
        assertThat(result.get("labelWithoutReason").asString()).isEqualTo("Change state");
        assertThat(result.get("labelWithReason").asString()).isEqualTo("Complete with waived tests");
        JsonNode post = result.get("posts").get(0);
        assertThat(post.get("path").asString()).endsWith("/tasks/status");
        assertThat(texts(post.get("fields"))).contains("to=COMPLETED", "testsWaivedReason=Lab device offline");
        assertThat(result.get("noteOnOther").asBoolean()).isFalse();
        assertThat(result.get("waiverOnOther").asBoolean()).isFalse();
    }

    private JsonNode run(String uri, String scenario) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get(uri)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return runHtml(html, scenario);
    }

    private JsonNode runHtml(String html, String scenario) throws Exception {
        // every page of a test gets its own directory: a second page must not meet the files of the first
        Path dir = Files.createTempDirectory(work, "page");
        Files.createDirectories(dir.resolve("js"));
        Files.createDirectories(dir.resolve("css"));
        for (String script : SCRIPTS) {
            copy("static/js/" + script, dir.resolve("js").resolve(script));
        }
        for (String style : STYLES) {
            copy("static/css/" + style, dir.resolve("css").resolve(style));
        }
        Files.writeString(dir.resolve("before.js"), BEFORE);
        Files.writeString(dir.resolve("scenario.js"), "\"use strict\";\ntry {\n" + scenario + """
                } catch (failure) {
                  window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                """);
        String page = html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("src=\"js/admin-ui.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        Path file = dir.resolve("page.html");
        Files.writeString(file, page);
        JsonNode results = JSON.readTree(results(dir, file));
        assertThat(results.path("scenarioError").isMissingNode()).as("the scenario ran to its end: %s",
                results.path("scenarioError")).isTrue();
        assertThat(texts(results.get("pageErrors"))).as("errors of the scripts of the page").isEmpty();
        return results;
    }

    /**
     * Opens the page in the headless browser (its own empty profile in the temporary directory, no extension, no network
     * resource: every file is on the disk) and answers the text of the results the scenario wrote into the page. The run
     * stops the processes of the browser and removes the profile whatever its outcome ({@link HeadlessBrowser#run}).
     */
    private String results(Path dir, Path page) throws IOException, InterruptedException {
        Path out = dir.resolve("dom.html");
        Path err = dir.resolve("browser.log");
        // --no-sandbox: the page is the test's own file, and the sandbox of a headless browser is not available on every
        // runner (unprivileged user namespaces); nothing from the network is loaded.
        HeadlessBrowser.run(List.of(HeadlessBrowser.executable(), "--headless=new", "--no-sandbox", "--disable-gpu",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--user-data-dir=" + dir.resolve("profile"), "--virtual-time-budget=5000", "--dump-dom",
                page.toUri().toString()), out, err, dir.resolve("profile"), Duration.ofSeconds(120));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        assertThat(matcher.find()).as("the results of the scenario (log %s)", Files.readString(err, StandardCharsets.UTF_8))
                .isTrue();
        return matcher.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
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
}
