// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.TestBrowser;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * VER-34 and VER-35: the verification screens in a real browser engine (as {@link MilestoneDialogScriptTest}): the page the application
 * renders is saved with its scripts and styles and opened by a headless Chrome or Edge, which runs the scripts and a scenario of
 * the test. A form that no script stops is recorded, not sent.
 */
@VeridgerKind("INT")
@AdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class VerificationScriptTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.MODULES);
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

    private final MockMvc mvc;
    private final Seeds seeds;
    private final GrantService grants;
    private final RecordVerificationService records;
    private final ProjectAttributeService attributes;
    private final MilestoneService milestones;
    private final BatchService batch;

    /** Its folder holds the scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    @RegisterExtension
    private final TestBrowser browser = TestBrowser.ofFiles(SCRIPTS);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7930")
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
                awm.q("#card-verification-open").click();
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7931")
    @Test
    @DisplayName("VER-35: in the browser, the menu item of the list is current, the waiver reason is a visible row under its completion that the result cell names, and the detail page opens the retraction dialog with a required reason")
    void listAndDetail() throws Exception {
        Seeds.Seeded project = project();
        String task = seeds.task(project, "Task to check");
        String id = record(project, task, "PASS");
        String other = seeds.task(project, "Task completed without a check");
        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.form("/tasks/status", Form.of("id", other, "version", "1", "to", "COMPLETED", "reason",
                "the owner decided this at the console", "verificationWaivedReason", "No bench this week.",
                "operationKey", UUID.randomUUID().toString()),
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7932")
    @Test
    @DisplayName("Retraction 4xx failure automatically reopens the retraction dialog with error alert and preserved reason; retracted timestamp is localized")
    void retractFailureReopensModalAndLocalizesRetractedTimestamp() throws Exception {
        Seeds.Seeded project = project();
        String task = seeds.task(project, "Task for retract recovery");
        String id = record(project, task, "PASS");
        String uri = "/verifications/" + id;
        Browser owner = Browser.signedIn(mvc);

        String failedHtml = owner.perform(owner.form(uri + "/retract", Form.of("reason", "short", "operationKey",
                UUID.randomUUID().toString()), owner.csrfOf(uri)))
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7933")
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
        String gateCase = seeds.testCase(project, "UI", "UI gate check", "15.1.0");
        String task = seeds.task(project, "Task blocked by test gate");
        milestones.changeItemLink(project.project(), msId, HistoryEntity.TASK, task, true);
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.TestLink(project.project(), "task", task, "add", null, null, "INCLUDE", "CASE",
                        gateCase, null, null, Seeds.REASON)));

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10321")
    @ParameterizedTest
    @ValueSource(ints = {1600, 1280, 390})
    @DisplayName("The page of a record with many targets shows each target in a row of its own, its ID and title beside its own state, and the actions beside the heading, without a sideways scroll")
    void manyTargetsAreReadRowByRow(int width) throws Exception {
        Seeds.Seeded project = project();
        List<String> tasks = IntStream.rangeClosed(1, 17)
                .mapToObj(no -> seeds.task(project, "Task to check with the title number " + no)).toList();
        String id = records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), tasks.stream().map(task -> new RecordVerificationCommand.TargetInput("task", task)).toList(),
                "Ran the checks.", List.of(new RecordVerificationCommand.ItemInput("the check", null, null, null, "PASS")),
                "PASS", Seeds.REASON, null, "bench 2", null)).id();

        JsonNode page = runHtml(html("/verifications/" + id), """
                const awm = window.awm;
                const box = (el) => el.getBoundingClientRect();
                const overlap = (a, b) => box(a).top < box(b).bottom && box(b).top < box(a).bottom;
                awm.q("#verification-targets-tab").click();
                const rows = [...document.querySelectorAll("#verification-targets li")];
                const actions = box(awm.q(".page-header-actions"));
                awm.done({
                  rows: rows.map((row) => row.textContent.replace(/\\s+/g, " ").trim()),
                  apart: rows.every((row, i) => i === 0 || box(row).top >= box(rows[i - 1]).bottom),
                  together: rows.every((row) => overlap(row.querySelector("a"), row.querySelector("[data-state]"))),
                  actionsBesideHeading: actions.top >= box(awm.q("h1")).top - 1
                      && actions.bottom <= box(awm.q(".verification-head")).bottom + 1,
                  sideways: document.documentElement.scrollWidth > document.documentElement.clientWidth
                });
                """, width);

        List<String> rows = texts(page.get("rows"));
        assertThat(rows).hasSameSizeAs(tasks);
        assertThat(tasks).allSatisfy(task -> assertThat(rows)
                .filteredOn(row -> row.contains(task + " Task to check with the title number " + (tasks.indexOf(task) + 1) + " "))
                .hasSize(1));
        assertThat(page.get("apart").asBoolean()).isTrue();
        assertThat(page.get("together").asBoolean()).isTrue();
        assertThat(page.get("sideways").asBoolean()).isFalse();
        // on a phone the actions go below the heading
        assertThat(page.get("actionsBesideHeading").asBoolean()).isEqualTo(width > 390);
    }

    private JsonNode run(String uri, String scenario) throws Exception {
        return runHtml(html(uri), scenario);
    }

    private String html(String uri) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        return owner.perform(owner.get(uri)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private JsonNode runHtml(String html, String scenario) throws Exception {
        return runHtml(html, scenario, 1280);
    }

    private JsonNode runHtml(String html, String scenario, int width) throws Exception {
        Files.writeString(browser.folder().resolve("before.js"), BEFORE);
        Files.writeString(browser.folder().resolve("scenario.js"), "\"use strict\";\ntry {\n" + scenario + """
                } catch (failure) {
                  window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("type=\"module\" src=\"js/admin/main.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        Path file = browser.folder().resolve("page.html");
        Files.writeString(file, page);
        return ScenarioResults.of(browser.get(), file, "awm-results", "the scenario", width, 800);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
