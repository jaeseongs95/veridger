// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.application.admin.MilestoneService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The script of the milestone page ({@code admin/milestones.js}) run in a real browser engine on the page the application renders:
 * the
 * page is rendered by the application (MockMvc, an owner session), saved with the scripts and styles of the application next to
 * it, and opened from the disk by a headless Chrome or Edge, which runs every script of the page and then a scenario of the test,
 * and prints the page with the results of the scenario ({@code --dump-dom}). The requests the scripts would send are recorded,
 * not sent: {@code fetch} answers nothing, and a form that the scripts do not stop is stopped and recorded. What the server
 * does with the requests is tested in {@link MilestoneWorkspaceTest}.
 *
 * <p>The browser is looked up at the usual places of Chrome, Chromium and Edge of the operating system ({@link DevToolsBrowser};
 * the GitHub runners and the development PCs have one); the test fails, it is not skipped, when there is none.
 */
@VeridgerKind("INT")
@AdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class MilestoneDialogScriptTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.MODULES);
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
              if (window.awm.answer !== undefined) {
                const page = window.awm.answer;
                window.awm.answer = undefined;
                return Promise.resolve({ url: window.location.href, redirected: true, text: () => Promise.resolve(page) });
              }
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
            window.awm.dialog = () => {
              const q = window.awm.q;
              const text = (part) => (part.hidden ? null : part.textContent);
              const group = (state) => {
                const section = q(`[data-ms-group="${state}"]`);
                return section.hidden ? null : [...section.querySelectorAll("[data-ms-group-list] li")].map((li) => li.textContent);
              };
              const several = !q("[data-ms-many]").hidden;
              return { open: q("#modal-milestone-lifecycle").open, force: q("[data-ms-modal-force]").value,
                title: q("#modal-milestone-lifecycle-title").textContent, submit: q("[data-ms-modal-submit]").textContent,
                status: q("[data-ms-modal-status]").value, left: text(q("[data-ms-left]")), hidden: text(q("[data-ms-hidden]")),
                unverified: text(q("[data-ms-unverified]")), several,
                action: q("#milestone-lifecycle-modal-form").getAttribute("action"),
                ready: several ? group("READY_TO_CLOSE") : null, empty: several ? group("EMPTY") : null,
                blocked: several ? group("BLOCKED") : null,
                inputs: [...document.querySelectorAll("[data-ms-modal-inputs] input")].map((i) => i.name + "=" + i.value) };
            };
            window.awm.single = (id, target) => [...document.querySelectorAll("form[data-milestone-single-form]")]
              .find((form) => form.elements.milestoneId.value === id && form.dataset.targetStatus === target)
              .querySelector("button[type='submit']");
            window.awm.close = () => window.awm.q("#modal-milestone-lifecycle [data-modal-close]").click();
            window.awm.done = (results) => {
              const out = document.createElement("pre");
              out.id = "awm-results";
              out.textContent = JSON.stringify(Object.assign({ pageErrors: window.awm.errors }, results));
              document.body.appendChild(out);
            };
            """;

    private final MockMvc mvc;
    private final Seeds seeds;
    private final MilestoneService milestones;
    private final JdbcClient jdbc;

    /** The scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    private Path work;
    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private DevToolsBrowser browser;

    @BeforeAll
    void startTheBrowser(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, SCRIPTS, StaticAssets.STYLES);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 1280, 800);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7749")
    @Test
    @DisplayName("AWM-13: in the browser, the bulk dialog groups the selection by readiness and asks for force only when a milestone that is not ready is in it: the ready selection sends force=false; empty and blocked ones send force=true, each in its group with what stays open; confirming posts the bulk form with every identifier")
    void awm13_bulkDialogComputesForceAndGroups() throws Exception {
        var project = seeds.project();
        String ready = readyMilestone(project);
        List<String> others = new ArrayList<>();
        for (String name : List.of("e-empty-1", "e-empty-2", "e-empty-3")) {
            others.add(milestone(project, name));
        }
        String blocked = blockedMilestone(project);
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
        assertThat(result.get("count").asString()).isEqualTo("1 selected");
        JsonNode readyDialog = result.get("readyDialog");
        assertThat(readyDialog.get("open").asBoolean()).isTrue();
        assertThat(readyDialog.get("force").asString()).isEqualTo("false");
        assertThat(readyDialog.get("submit").asString()).isEqualTo("Close 1");
        assertThat(texts(readyDialog.get("ready"))).containsExactly("r-ready");
        assertThat(readyDialog.get("empty").isNull()).isTrue();
        assertThat(result.get("closedByCancel").asBoolean()).isTrue();
        JsonNode mixed = result.get("mixedDialog");
        assertThat(mixed.get("force").asString()).isEqualTo("true");
        assertThat(mixed.get("status").asString()).isEqualTo("CLOSED");
        assertThat(mixed.get("title").asString()).isEqualTo("Close 4 milestones?");
        assertThat(mixed.get("submit").asString()).isEqualTo("Close 4 with 1 left");
        assertThat(mixed.get("ready").isNull()).isTrue();
        assertThat(texts(mixed.get("empty"))).containsExactlyInAnyOrder("e-empty-1 — nothing is linked",
                "e-empty-2 — nothing is linked", "e-empty-3 — nothing is linked");
        assertThat(texts(mixed.get("blocked"))).containsExactly("b-blocked — 1 stay open");
        assertThat(mixed.get("action").asString()).isEqualTo("/milestones/status/bulk");
        // every milestone goes with the version that the page shows of it
        assertThat(texts(mixed.get("inputs"))).containsExactlyInAnyOrderElementsOf(
                others.stream().flatMap(id -> Stream.of("milestoneIds=" + id, "versions=0")).toList());
        assertThat(result.get("postsBeforeConfirm").asInt()).isZero();
        JsonNode post = result.get("posts").get(0);
        assertThat(result.get("posts").size()).isEqualTo(1);
        assertThat(post.get("path").asString()).endsWith("/milestones/status/bulk");
        assertThat(texts(post.get("fields"))).contains("force=true", "status=CLOSED", "project=" + project.project())
                .containsAll(others.stream().map(id -> "milestoneIds=" + id).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10110")
    @Test
    @DisplayName("in the browser, the edit dialog of a milestone sends the version that the page shows of that milestone in the list")
    void theEditDialogSendsTheVersionOfItsMilestone() throws Exception {
        var project = seeds.project();
        String other = milestone(project, "other");
        String changed = milestone(project, "changed");
        milestones.update(project.project(), seeds.readMilestone(project, changed), "changed", "a description");

        // the rows fill the same dialog one after the other, and its form is sent for the last
        JsonNode result = run(project, List.of(changed, other, changed), """
                const awm = window.awm;
                const dialog = awm.q("#modal-milestone-edit");
                const filled = awm.input.map((id) => {
                  const row = [...document.querySelectorAll("[data-milestone]")].find((part) => JSON.parse(part.dataset.milestone).id === id);
                  row.querySelector("[data-modal-open='modal-milestone-edit']").click();
                  const { milestoneId, version, name } = dialog.querySelector("form").elements;
                  const values = [milestoneId.value, version.value, name.value].join(" ");
                  dialog.close();
                  return values;
                });
                dialog.querySelector("form").requestSubmit();
                awm.done({ filled, posts: awm.posts });
                """);

        assertThat(texts(result.get("filled"))).containsExactly(changed + " 1 changed", other + " 0 other", changed + " 1 changed");
        assertThat(texts(result.get("posts").get(0).get("fields"))).contains("milestoneId=" + changed, "version=1", "name=changed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7750")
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
                r.limitAfterQuickSelect = awm.q("[data-milestone-limit]").textContent;
                const left = [...document.querySelectorAll("input.milestone-select-box")].find((box) => !box.checked);
                if (left) { left.click(); }
                r.leftChecked = left ? left.checked : null;
                r.selectedAfterClick = awm.checked().length;
                r.limitAfterClick = awm.q("[data-milestone-limit]").textContent;
                [...document.querySelectorAll("input.milestone-select-box")].find((box) => box.checked).click();
                r.limitAfterFewer = awm.q("[data-milestone-limit]").textContent;
                awm.done(r);
                """);

        assertThat(result.get("selected").asInt()).isEqualTo(MilestoneService.MAX_BULK_STATUS);
        assertThat(result.get("count").asString()).isEqualTo("50 selected");
        String limit = "Up to 50 milestones can be changed at once, so no more were selected.";
        assertThat(result.get("limitAfterQuickSelect").asString()).isEqualTo(limit);
        assertThat(result.get("leftChecked").asBoolean()).isFalse();
        assertThat(result.get("selectedAfterClick").asInt()).isEqualTo(MilestoneService.MAX_BULK_STATUS);
        assertThat(result.get("limitAfterClick").asString()).isEqualTo(limit);
        assertThat(result.get("limitAfterFewer").asString()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7751")
    @Test
    @DisplayName("AWM-15: in the browser, closing one milestone that is not ready opens the confirmation (the single action, its identifier, force=true) and sends nothing, also after the page script is set up again as the in-page navigation does after it replaces the page; a ready milestone is sent at once")
    void awm15_singleCloseOfABlockedMilestoneIsIntercepted() throws Exception {
        var project = seeds.project();
        String blocked = blockedMilestone(project);
        String ready = readyMilestone(project);

        JsonNode result = run(project, List.of(blocked, ready), """
                const awm = window.awm;
                const [blocked, ready] = awm.input;
                const r = { rounds: [] };
                for (let round = 0; round < 2; round++) {
                  if (round === 1) { document.dispatchEvent(new Event("veridger:page")); }
                  awm.single(blocked, "CLOSED").click();
                  r.rounds.push({ dialog: awm.dialog(), posts: awm.posts.length });
                  awm.close();
                }
                awm.single(ready, "CLOSED").click();
                r.posts = awm.posts;
                awm.done(r);
                """);

        for (JsonNode round : result.get("rounds")) {
            assertThat(round.get("posts").asInt()).isZero();
            JsonNode dialog = round.get("dialog");
            assertThat(dialog.get("open").asBoolean()).isTrue();
            assertThat(dialog.get("action").asString()).isEqualTo("/milestones/status");
            assertThat(texts(dialog.get("inputs"))).containsExactly("milestoneId=" + blocked, "version=0");
            assertThat(dialog.get("force").asString()).isEqualTo("true");
            assertThat(dialog.get("title").asString()).isEqualTo("Close milestone b-blocked?");
            assertThat(dialog.get("left").asString()).startsWith("1 are not done yet.");
        }
        assertThat(result.get("rounds").size()).isEqualTo(2);
        assertThat(result.get("posts").size()).isEqualTo(1);
        JsonNode post = result.get("posts").get(0);
        assertThat(post.get("path").asString()).endsWith("/milestones/status");
        assertThat(texts(post.get("fields"))).contains("milestoneId=" + ready, "version=0", "status=CLOSED", "force=false");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9757")
    @Test
    @DisplayName("in the browser, closing a ready milestone with items that were closed without verification asks first and tells"
            + " their number, without force; a selection tells the sum, and activating a milestone tells nothing")
    void itemsClosedWithoutVerificationAreToldBeforeClosing() throws Exception {
        var project = seeds.project();
        String first = milestoneWithClosedTask(project, "u-first", "CANCELLED");
        String second = milestoneWithClosedTask(project, "u-second", "CANCELLED");
        String ready = readyMilestone(project);
        String closed = milestoneWithClosedTask(project, "u-closed", "CANCELLED");
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, closed)), MilestoneStatus.CLOSED, true, TestOwners.OWNER);

        JsonNode result = run("/milestones?project=" + project.project() + "&status=ALL",
                List.of(first, second, ready, closed), """
                const awm = window.awm;
                const [first, second, ready, closed] = awm.input;
                const boxes = () => [...document.querySelectorAll("input.milestone-select-box")];
                const select = (ids) => {
                  awm.q("[data-milestone-select='CLEAR']").click();
                  ids.forEach((id) => boxes().find((box) => box.value === id).click());
                };
                const r = { badges: [...document.querySelectorAll(".cell-done .milestone-line")].map((line) => line.textContent.trim()) };
                awm.single(first, "CLOSED").click();
                r.single = awm.dialog();
                r.posts = awm.posts.length;
                awm.close();
                select([first, second, ready]);
                awm.q("[data-milestone-bulk-action='CLOSED']").click();
                r.several = awm.dialog();
                awm.close();
                select([closed]);
                awm.q("[data-milestone-bulk-action='ACTIVE']").click();
                r.activate = awm.dialog();
                awm.close();
                select([ready]);
                awm.q("[data-milestone-bulk-action='CLOSED']").click();
                r.verified = awm.dialog();
                awm.done(r);
                """, null);

        assertThat(texts(result.get("badges"))).hasSize(3).containsOnly("1 of them closed without verification");
        assertThat(result.get("posts").asInt()).isZero();
        assertThat(result.get("single").get("open").asBoolean()).isTrue();
        assertThat(result.get("single").get("force").asString()).isEqualTo("false");
        assertThat(result.get("single").get("unverified").asString()).startsWith("1 of the done items were closed without verification");
        assertThat(result.get("several").get("unverified").asString()).startsWith("2 of the done items were closed without verification");
        assertThat(result.get("activate").get("unverified").isNull()).isTrue();
        assertThat(result.get("verified").get("unverified").isNull()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7752")
    @Test
    @DisplayName("AWF-05: in the browser, closing or archiving one empty milestone opens the confirmation (force=true, nothing is linked) and sends nothing, as for a blocked one; the warning that archiving hides release criteria shows only for archiving a milestone with a criterion not met, alone or in a selection; archiving one ready milestone is sent at once")
    void awf05_singleChangesOfEmptyMilestonesAreConfirmedAndArchiveWarns() throws Exception {
        var project = seeds.project();
        String empty = milestone(project, "e-empty");
        String hiding = milestone(project, "h-hiding");
        String criterion = seeds.criterion(project, "H1", "h-hiding", "H1");
        jdbc.sql("UPDATE milestone_criterion SET state = 'NOT_MET' WHERE project_id = :project AND id = :id")
                .param("project", project.project()).param("id", criterion).update();
        String ready = readyMilestone(project);

        JsonNode result = run(project, List.of(empty, hiding, ready), """
                const awm = window.awm;
                const [empty, hiding, ready] = awm.input;
                const single = awm.single;
                const select = (ids) => {
                  awm.q("[data-milestone-select='CLEAR']").click();
                  for (const id of ids) {
                    [...document.querySelectorAll("input.milestone-select-box")].find((box) => box.value === id).click();
                  }
                };
                const r = {};
                const confirmations = [["emptyClose", empty, "CLOSED"], ["emptyArchive", empty, "ARCHIVED"],
                  ["hidingArchive", hiding, "ARCHIVED"], ["hidingClose", hiding, "CLOSED"]];
                for (const [label, id, target] of confirmations) {
                  single(id, target).click();
                  r[label] = Object.assign(awm.dialog(), { posts: awm.posts.length });
                  awm.close();
                }
                select([hiding, ready]);
                awm.q("[data-milestone-bulk-action='ARCHIVED']").click();
                r.bulkHiding = awm.dialog();
                awm.close();
                select([ready]);
                awm.q("[data-milestone-bulk-action='ARCHIVED']").click();
                r.bulkReady = awm.dialog();
                awm.close();
                single(ready, "ARCHIVED").click();
                r.posts = awm.posts;
                awm.done(r);
                """);

        for (String label : List.of("emptyClose", "emptyArchive")) {
            JsonNode dialog = result.get(label);
            assertThat(dialog.get("posts").asInt()).as(label).isZero();
            assertThat(dialog.get("open").asBoolean()).as(label).isTrue();
            assertThat(dialog.get("action").asString()).as(label).isEqualTo("/milestones/status");
            assertThat(dialog.get("force").asString()).as(label).isEqualTo("true");
            assertThat(dialog.get("left").asString()).as(label).isEqualTo("No issues, tasks, specs or release gates are linked.");
            assertThat(texts(dialog.get("inputs"))).as(label).containsExactly("milestoneId=" + empty, "version=0");
            assertThat(dialog.get("hidden").isNull()).as(label).isTrue();
        }
        assertThat(result.get("emptyClose").get("status").asString()).isEqualTo("CLOSED");
        assertThat(result.get("emptyArchive").get("status").asString()).isEqualTo("ARCHIVED");
        assertThat(result.get("hidingArchive").get("posts").asInt()).isZero();
        String hides = "1 release gate(s) (";
        assertThat(result.get("hidingArchive").get("hidden").asString()).startsWith(hides);
        assertThat(result.get("hidingClose").get("hidden").isNull()).isTrue();
        assertThat(texts(result.get("bulkHiding").get("blocked"))).singleElement().asString().startsWith("h-hiding").contains(hides);
        assertThat(texts(result.get("bulkReady").get("ready"))).containsExactly("r-ready");
        assertThat(result.get("bulkReady").get("force").asString()).isEqualTo("false");
        assertThat(result.get("posts").size()).isEqualTo(1);
        JsonNode post = result.get("posts").get(0);
        assertThat(post.get("path").asString()).endsWith("/milestones/status");
        assertThat(texts(post.get("fields"))).contains("milestoneId=" + ready, "version=0", "status=ARCHIVED", "force=false");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7753")
    @Test
    @DisplayName("AWF-06: in the browser, after a status change from the bottom of a long milestone list (one milestone, and a selection through the confirmation), the page keeps its place and the result of the change is shown in view in the live region of the page, which keeps its node and announces the text of the result")
    void awf06_aChangeThatKeepsThePlaceShowsItsResultInView() throws Exception {
        var project = seeds.project();
        for (int i = 0; i < 30; i++) {
            milestones.add(project.project(), String.format(Locale.ROOT, "m-%02d", i), null);
        }
        List<String> archived = new ArrayList<>();
        for (String name : List.of("z-archived-1", "z-archived-2", "z-archived-3")) {
            archived.add(milestone(project, name));
        }
        milestones.changeStatuses(project.project(), archived.stream().map(id -> seeds.readMilestone(project, id)).toList(),
                MilestoneStatus.ARCHIVED, true, TestOwners.OWNER);
        String page = "/milestones?project=" + project.project() + "&status=ALL";
        String scenario = """
                (async () => {
                  try {
                    const r = {};
                    const region = awm.q("#ui-toast");
                    r.regionBefore = region.textContent;
                    r.live = [];
                    new MutationObserver(() => r.live.push(region.textContent))
                      .observe(region, { childList: true, subtree: true, characterData: true });
                    window.scrollTo(0, document.documentElement.scrollHeight);
                    const replaced = new Promise((resolve) => document.addEventListener("veridger:page",
                      () => window.setTimeout(resolve, 0), { once: true }));
                    awm.change(awm.input);
                    r.before = window.scrollY;
                    await replaced;
                    r.after = window.scrollY;
                    r.end = document.documentElement.scrollHeight - window.innerHeight;
                    r.regionKept = region.isConnected && region === awm.q("#ui-toast");
                    r.politeness = region.getAttribute("aria-live");
                    const inView = (element) => {
                      const box = element.getBoundingClientRect();
                      return box.height > 0 && box.top >= 0 && box.bottom <= window.innerHeight;
                    };
                    const toasts = [...region.querySelectorAll(".toast")];
                    r.toasts = toasts.map((toast) => toast.textContent);
                    r.toastsInView = toasts.map(inView);
                    const alert = document.querySelector(".global-alerts .alert-success");
                    r.alert = alert ? alert.textContent : null;
                    r.alertInView = alert ? inView(alert) : null;
                    r.posts = awm.posts.length;
                    awm.done(r);
                  } catch (failure) {
                    awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                  }
                })();
                """;
        String single = """
                const awm = window.awm;
                awm.change = ([id]) => [...document.querySelectorAll("form")]
                  .find((form) => form.querySelector("input[name='milestoneId']")?.value === id
                    && form.querySelector("input[name='status']").value === "ACTIVE")
                  .querySelector("button[type='submit']").click();
                """;
        String bulk = """
                const awm = window.awm;
                awm.change = (ids) => {
                  for (const id of ids) {
                    [...document.querySelectorAll("input.milestone-select-box")].find((box) => box.value === id).click();
                  }
                  awm.q("[data-milestone-bulk-action='ACTIVE']").click();
                  awm.q("[data-ms-modal-submit]").click();
                };
                """;

        JsonNode one = run(page, List.of(archived.get(2)), single + scenario,
                () -> answer(page, "/milestones/status", Form.of("project", project.project(), "milestoneId",
                        archived.get(2), "version", "1", "status", "ACTIVE", "force", "false", "tab", "ALL")));
        var selection = Form.of("project", project.project(), "status", "ACTIVE", "force", "false", "tab", "ALL");
        selection.add("milestoneIds", archived.get(0));
        selection.add("versions", "1");
        selection.add("milestoneIds", archived.get(1));
        selection.add("versions", "1");
        JsonNode several = run(page, archived.subList(0, 2), bulk + scenario,
                () -> answer(page, "/milestones/status/bulk", selection));

        for (var outcome : List.of(Map.entry(one, "Milestone status updated."),
                Map.entry(several, "Activated 2 milestones."))) {
            JsonNode result = outcome.getKey();
            assertThat(result.get("posts").asInt()).isEqualTo(1);
            assertThat(result.get("before").asDouble()).as("the list is longer than the window").isGreaterThan(1000);
            assertThat(result.get("after").asDouble()).as("the place is kept, or the end of a page that became shorter")
                    .isEqualTo(Math.min(result.get("before").asDouble(), result.get("end").asDouble()));
            assertThat(result.get("alert").asString()).isEqualTo(outcome.getValue());
            assertThat(result.get("alertInView").asBoolean()).as("the result at the top of the page is out of view").isFalse();
            assertThat(texts(result.get("toasts"))).containsExactly(outcome.getValue());
            assertThat(result.get("toastsInView").get(0).asBoolean()).as("the result in the live region is in view").isTrue();
            assertThat(result.get("regionBefore").asString()).isEmpty();
            assertThat(result.get("regionKept").asBoolean()).isTrue();
            assertThat(result.get("politeness").asString()).isEqualTo("polite");
            assertThat(texts(result.get("live"))).contains(outcome.getValue());
        }
    }

    /** What the browser is sent to after the form is posted: the page of the redirect, with the result of the change. */
    private String answer(String page, String action, MultiValueMap<String, String> fields) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        var sent = owner.perform(owner.form(action, fields, owner.csrfOf(page)))
                .andExpect(status().is3xxRedirection()).andReturn();
        return owner.perform(owner.get(Objects.requireNonNull(sent.getResponse().getRedirectedUrl())).flashAttrs(sent.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** Renders the milestone page of the project, runs the page with the scenario in the browser and answers its results. */
    private JsonNode run(Seeds.Seeded project, List<String> input, String scenario) throws Exception {
        return run("/milestones?project=" + project.project(), input, scenario, null);
    }

    /**
     * Renders the page, runs it with the scenario in the browser and answers its results. With an answer, the page that the
     * answer gives after the page was rendered (it may change the ledger) is what the first request of the scripts receives,
     * as a browser receives the page a saved form is redirected to; without one, no request of the scripts is answered.
     */
    private JsonNode run(String path, List<String> input, String scenario, @Nullable Callable<String> answer)
            throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get(path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String answered = answer == null ? "" : "window.awm.answer = " + JSON.writeValueAsString(answer.call()) + ";\n";
        Files.writeString(work.resolve("before.js"), BEFORE + "window.awm.input = " + JSON.writeValueAsString(input) + ";\n"
                + answered);
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\ntry {\n" + scenario + """
                } catch (failure) {
                  window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("type=\"module\" src=\"js/admin/main.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        Path file = work.resolve("milestones.html");
        Files.writeString(file, page);
        return ScenarioResults.of(browser, file, "awm-results", "the scenario", 1280, 800);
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

    /** The milestone b-blocked with one open task. */
    private String blockedMilestone(Seeds.Seeded project) {
        String name = "b-blocked";
        String id = milestone(project, name);
        milestones.changeItemLink(project.project(), id, HistoryEntity.TASK, seeds.task(project, "open work of " + name), true);
        return id;
    }

    /** The milestone r-ready whose one task is verified: every item is closed, so it is ready to close. */
    private String readyMilestone(Seeds.Seeded project) {
        return milestoneWithClosedTask(project, "r-ready", "VERIFIED");
    }

    private String milestoneWithClosedTask(Seeds.Seeded project, String name, String state) {
        String id = milestone(project, name);
        String task = seeds.task(project, "finished work of " + name);
        milestones.changeItemLink(project.project(), id, HistoryEntity.TASK, task, true);
        jdbc.sql("UPDATE task SET state = :state WHERE project_id = :project AND id = :id").param("state", state)
                .param("project", project.project()).param("id", task).update();
        return id;
    }
}
