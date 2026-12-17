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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.HeadlessBrowser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.domain.value.Patch;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * UIP-01 .. UIP-05: real-browser layout, geometry, regression, and pointer-cursor checks for the four console screens
 * ({@code /verifications}, {@code /projects}, {@code /grants}, {@code /oauth}) rendered by MockMvc and executed in
 * headless Chrome or Edge at desktop and mobile viewports.
 */
@AdminTest
class FourPagesUiScriptTest {

    private static final List<String> SCRIPTS = List.of("theme-init.js", "vendor/tabulator.min.js", "local-time.js",
            "passkey.js", "admin-shell.js", "admin-grid.js", "admin-ui.js", "admin-navigation.js");
    private static final List<String> STYLES = List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css",
            "utilities.css");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"uip-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private static final String BEFORE = """
            "use strict";
            window.uip = { errors: [] };
            window.addEventListener("error", (event) => {
              if (event.target && event.target !== window
                  && (event.target.tagName === "SCRIPT" || event.target.tagName === "LINK")) {
                window.uip.errors.push("resource-load-failed: "
                    + (event.target.src || event.target.href || event.target.tagName));
              } else if (event.message) {
                window.uip.errors.push(String(event.message));
              }
            }, true);
            window.fetch = () => new Promise(() => {});
            window.addEventListener("submit", (event) => { event.preventDefault(); });
            window.uip.done = (results) => {
              window.parent.postMessage(JSON.stringify(Object.assign({ pageErrors: window.uip.errors }, results)), "*");
            };
            """;

    private static final String OUTER = """
            <!DOCTYPE html><html><head><meta charset="utf-8"><script src="outer.js"></script></head><body style="margin:0">
            <iframe id="screen" src="page.html" style="border:0;width:%dpx;height:%dpx"></iframe>
            </body></html>
            """;

    private static final String OUTER_SCRIPT = """
            "use strict";
            window.addEventListener("message", (event) => {
              const out = document.createElement("pre");
              out.id = "uip-results";
              out.textContent = event.data;
              document.body.appendChild(out);
            });
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private GrantService grants;
    @Autowired
    private SessionAliasService aliases;
    @Autowired
    private ProjectService projects;
    @Autowired
    private RecordVerificationService verifications;
    @Autowired
    private SaveService saves;

    @TempDir
    private Path work;

    @Test
    @DisplayName("UIP-01: /verifications renders one timestamp per row, keeps targets in a real table-cell, aligns the latest checkbox horizontally in filter controls, marks the active count pill, and hides empty single-page pagers")
    void uip01_verificationsLayoutAndSingleTimestamp() throws Exception {
        Seeded project = seeds.project();
        seeds.requireVerification(project);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("verification_record"), null, null),
                TestOwners.OWNER);
        String firstTask = seeds.task(project, "Task one");
        String secondTask = seeds.task(project, "Task two");
        String verificationId = verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), project.project(),
                List.of(new TargetInput("task", firstTask), new TargetInput("task", secondTask)),
                "Checked both tasks.",
                List.of(new ItemInput("build check", "ran check", "pass", "pass", "PASS")),
                "PASS", Seeds.REASON, null, null, null)).id();
        String waivedTask = seeds.task(project, "Waived task");
        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.form("/tasks/status", Form.of("id", waivedTask, "version", "1", "to", "COMPLETED",
                "reason", "the owner decided this at the console", "verificationWaivedReason", "No bench today."),
                owner.csrfOf("/tasks/detail?id=" + waivedTask))).andExpect(status().is3xxRedirection());

        for (int[] size : List.of(new int[] {1440, 900}, new int[] {390, 844})) {
            String html = render(owner, "/verifications?project=" + project.project(), "ko");
            JsonNode res = run(html, size[0], size[1], """
                    const grid = document.querySelector(".verifications-table.veridger-grid.tabulator");
                    const recordRows = grid ? [...grid.querySelectorAll(".tabulator-row[data-verification-row='verification']")] : [];
                    const waiverRows = grid ? [...grid.querySelectorAll(".tabulator-row[data-verification-row='waiver']")] : [];
                    const wrap = document.querySelector(".table-wrap");
                    const tableScroll = wrap ? wrap.scrollWidth - wrap.clientWidth : 0;
                    const sheetTrigger = document.querySelector(".filter-sheet-trigger");
                    const compactMode = Boolean(sheetTrigger && getComputedStyle(sheetTrigger.closest(".filter-compact-bar")).display !== "none");
                    if (compactMode) { sheetTrigger.click(); }
                    const latestInput = document.getElementById("latest");
                    const latestLabel = document.querySelector("label[for='latest']");
                    const lr = latestInput.getBoundingClientRect();
                    const lb = latestLabel.getBoundingClientRect();
                    const targetCells = grid ? [...grid.querySelectorAll(".tabulator-row .cell-targets")] : [];
                    window.uip.done({
                      gridMounted: Boolean(grid),
                      colCount: grid ? grid.querySelectorAll(".tabulator-col").length : 0,
                      overflow: document.documentElement.scrollWidth - window.innerWidth,
                      tableScroll,
                      compactMode,
                      recordTimeCounts: recordRows.map((row) => row.querySelectorAll(".cell-time time").length),
                      recordIds: recordRows.map((row) => row.querySelector(".verification-link .verification-id")?.textContent.trim()),
                      waiverTimeCounts: waiverRows.map((row) => row.querySelectorAll(".cell-time time").length),
                      waiverHasLink: waiverRows.some((row) => row.querySelector("a.verification-link") !== null),
                      waiverHasInlineNote: waiverRows.every((row) => row.querySelector(".waiver-inline-note") !== null),
                      targetCellCount: targetCells.length,
                      targetCellsVisible: targetCells.length > 0 && targetCells.every((el) => {
                        const r = el.getBoundingClientRect();
                        return r.width > 0 && r.height > 0;
                      }),
                      latestInControls: Boolean(latestInput.closest(".filter-controls")),
                      latestInGrid: Boolean(latestInput.closest(".filter-grid")),
                      latestHorizontal: Math.abs((lr.top + lr.height / 2) - (lb.top + lb.height / 2)) <= 6 && lb.left >= lr.right
                    });
                    """);
            assertThat(res.get("gridMounted").asBoolean()).as("width %d Tabulator mounted", size[0]).isTrue();
            assertThat(res.get("colCount").asInt()).as("width %d Tabulator columns", size[0]).isEqualTo(6);
            assertThat(res.get("overflow").asInt()).as("width %d", size[0]).isLessThanOrEqualTo(0);
            assertThat(res.get("tableScroll").asInt()).as("width %d table scroll", size[0]).isLessThanOrEqualTo(0);
            assertThat(ints(res.get("recordTimeCounts"))).containsOnly(1);
            assertThat(texts(res.get("recordIds"))).contains(verificationId);
            assertThat(ints(res.get("waiverTimeCounts"))).containsOnly(1);
            assertThat(res.get("waiverHasLink").asBoolean()).isFalse();
            assertThat(res.get("waiverHasInlineNote").asBoolean()).isTrue();
            assertThat(res.get("targetCellCount").asInt()).isPositive();
            assertThat(res.get("targetCellsVisible").asBoolean()).isTrue();
            if (size[0] < 600) {
                assertThat(res.get("compactMode").asBoolean()).isTrue();
            }
            assertThat(res.get("latestInControls").asBoolean()).isTrue();
            assertThat(res.get("latestInGrid").asBoolean()).isFalse();
            assertThat(res.get("latestHorizontal").asBoolean()).isTrue();
        }

        String filteredPass = render(owner, "/verifications?project=" + project.project() + "&show=PASS", "ko");
        JsonNode activePill = run(filteredPass, 1440, 900, """
                const active = [...document.querySelectorAll("#verification-counts a[aria-current='true']")];
                window.uip.done({ count: active.length, href: active[0]?.getAttribute("href") || "" });
                """);
        assertThat(activePill.get("count").asInt()).isEqualTo(1);
        assertThat(activePill.get("href").asString()).contains("show=PASS");

        Seeded empty = seeds.project();
        String emptyHtml = render(owner, "/verifications?project=" + empty.project(), "ko");
        assertThat(emptyHtml).doesNotContain("class=\"pager\"");
    }

    @Test
    @DisplayName("UIP-02: /projects separates verification policy into its own column, keeps toggle buttons single-line inside their cells, and styles quick-links as a sibling button without nested card chrome")
    void uip02_projectsDedicatedVerificationColumnAndActions() throws Exception {
        Seeded required = seeds.project();
        seeds.requireVerification(required);
        Seeded optional = seeds.project();
        projects.setVerificationRequired(optional.project(), false, TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);

        for (int[] size : List.of(new int[] {1440, 900}, new int[] {390, 844})) {
            String html = render(owner, "/projects", "ko");
            JsonNode res = run(html, size[0], size[1], """
                    const grid = document.querySelector(".projects-table.veridger-grid.tabulator");
                    const headers = grid ? [...grid.querySelectorAll(".tabulator-col")].map((c) => c.textContent.trim()) : [];
                    const statusButtons = grid ? [...grid.querySelectorAll(".project-status-cell .project-toggle-btn")] : [];
                    const verifyButtons = grid ? [...grid.querySelectorAll(".project-verify-cell .project-toggle-btn")] : [];
                    const maxToggleHeight = Math.max(...statusButtons.concat(verifyButtons).map((b) => Math.round(b.getBoundingClientRect().height)));
                    const editBtn = grid ? grid.querySelector(".project-actions > button[data-modal-open='modal-project-edit']") : null;
                    const quickBtn = grid ? grid.querySelector(".project-actions > button[data-open-project-links]") : null;
                    const quickLinks = grid ? [...grid.querySelectorAll(".cell-actions .project-links-list a")].map((a) => a.getAttribute("href")) : [];
                    const editCloseSvg = Boolean(document.querySelector("#modal-project-edit .modal-close svg"));
                    const qStyle = getComputedStyle(quickBtn);
                    const eRect = editBtn.getBoundingClientRect();
                    const qRect = quickBtn.getBoundingClientRect();
                    quickBtn.click();
                    const linksModal = document.getElementById("modal-project-links");
                    const linksModalOpen = Boolean(linksModal && linksModal.open);
                    const modalLinksCount = linksModal ? linksModal.querySelectorAll("#modal-project-links-grid a").length : 0;
                    if (linksModal && linksModal.open) { linksModal.querySelector("[data-modal-close]")?.click(); }
                    window.uip.done({
                      gridMounted: Boolean(grid),
                      overflow: document.documentElement.scrollWidth - window.innerWidth,
                      headerCount: headers.length,
                      hasSeparateVerifyCells: statusButtons.length > 0 && statusButtons.length === verifyButtons.length,
                      maxToggleHeight,
                      quickBtnBorderStyle: qStyle.borderTopStyle,
                      heightDiff: Math.abs(Math.round(eRect.height - qRect.height)),
                      hasAdrQuickLink: quickLinks.some((h) => h && h.startsWith("/adrs?project=")),
                      hasVerificationQuickLink: quickLinks.some((h) => h && h.startsWith("/verifications?project=")),
                      linksModalOpen,
                      modalLinksCount,
                      editCloseSvg
                    });
                    """);
            assertThat(res.get("gridMounted").asBoolean()).as("width %d Tabulator mounted", size[0]).isTrue();
            assertThat(res.get("overflow").asInt()).as("width %d", size[0]).isLessThanOrEqualTo(0);
            assertThat(res.get("headerCount").asInt()).isEqualTo(6);
            assertThat(res.get("hasSeparateVerifyCells").asBoolean()).isTrue();
            assertThat(res.get("maxToggleHeight").asInt()).isLessThanOrEqualTo(40);
            assertThat(res.get("quickBtnBorderStyle").asString()).isEqualTo("solid");
            assertThat(res.get("heightDiff").asInt()).isLessThanOrEqualTo(2);
            assertThat(res.get("hasAdrQuickLink").asBoolean()).isTrue();
            assertThat(res.get("hasVerificationQuickLink").asBoolean()).isTrue();
            assertThat(res.get("linksModalOpen").asBoolean()).isTrue();
            assertThat(res.get("modalLinksCount").asInt()).isGreaterThanOrEqualTo(10);
            assertThat(res.get("editCloseSvg").asBoolean()).isTrue();
        }
    }

    @Test
    @DisplayName("UIP-03: /grants renders the filter fold summary as a button, aligns the permission label and dropdown trigger with sibling selects, and shows the detail placeholder heading")
    void uip03_grantsFilterSummaryButtonAndScopeAlignment() throws Exception {
        Seeded project = seeds.project();
        String host = "uip" + SEQUENCE.incrementAndGet();
        aliases.grant(new GrantCommand(host + ":s1", project.project(), List.of("issue"), null, null), "Alias One",
                TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String html = render(owner, "/grants?host=" + host, "ko");

        JsonNode res = run(html, 1440, 900, """
                const fold = document.querySelector(".grants-filter-fold");
                const summary = fold.querySelector("summary.button");
                const sStyle = getComputedStyle(summary);
                const sRectClosed = summary.getBoundingClientRect();
                fold.open = true;
                const projLabel = document.querySelector("label[for='grant-project-filter']");
                const scopeLabel = document.getElementById("grant-scope-label");
                const projSelect = document.getElementById("grant-project-filter");
                const scopeTrigger = document.querySelector(".scope-filter-trigger");
                const pLabelStyle = getComputedStyle(projLabel);
                const sLabelStyle = getComputedStyle(scopeLabel);
                const pSelectRect = projSelect.getBoundingClientRect();
                const sTriggerRect = scopeTrigger.getBoundingClientRect();
                const pSelectStyle = getComputedStyle(projSelect);
                const sTriggerStyle = getComputedStyle(scopeTrigger);
                const detailTitle = document.getElementById("session-detail-title");
                window.uip.done({
                  overflow: document.documentElement.scrollWidth - window.innerWidth,
                  summaryBorderStyle: sStyle.borderTopStyle,
                  summaryHeight: Math.round(sRectClosed.height),
                  labelFontSame: pLabelStyle.fontSize === sLabelStyle.fontSize && pLabelStyle.color === sLabelStyle.color,
                  triggerTopDiff: Math.abs(Math.round(pSelectRect.top - sTriggerRect.top)),
                  triggerHeightDiff: Math.abs(Math.round(pSelectRect.height - sTriggerRect.height)),
                  triggerRadiusSame: pSelectStyle.borderTopLeftRadius === sTriggerStyle.borderTopLeftRadius,
                  placeholderHeadingVisible: !detailTitle.classList.contains("sr-only") && detailTitle.getBoundingClientRect().height > 10
                });
                """);
        assertThat(res.get("overflow").asInt()).isLessThanOrEqualTo(0);
        assertThat(res.get("summaryBorderStyle").asString()).isEqualTo("solid");
        assertThat(res.get("summaryHeight").asInt()).isGreaterThanOrEqualTo(36);
        assertThat(res.get("labelFontSame").asBoolean()).isTrue();
        assertThat(res.get("triggerTopDiff").asInt()).isLessThanOrEqualTo(2);
        assertThat(res.get("triggerHeightDiff").asInt()).isLessThanOrEqualTo(2);
        assertThat(res.get("triggerRadiusSame").asBoolean()).isTrue();
        assertThat(res.get("placeholderHeadingVisible").asBoolean()).isTrue();

        String selectedHtml = render(owner, "/grants?host=" + host + "&session=" + host + ":s1", "ko");
        JsonNode selectedRes = run(selectedHtml, 1440, 900, """
                const identity = document.querySelector(".session-detail-head .session-identity");
                window.uip.done({
                  overflow: document.documentElement.scrollWidth - window.innerWidth,
                  identityDirection: getComputedStyle(identity).flexDirection
                });
                """);
        assertThat(selectedRes.get("overflow").asInt()).isLessThanOrEqualTo(0);
        assertThat(selectedRes.get("identityDirection").asString()).isEqualTo("row");

        JsonNode mobileList = run(html, 390, 844, """
                const summary = document.querySelector(".grants-filter-fold > summary.button");
                window.uip.done({
                  overflow: document.documentElement.scrollWidth - window.innerWidth,
                  summaryBorderStyle: getComputedStyle(summary).borderTopStyle
                });
                """);
        assertThat(mobileList.get("overflow").asInt()).as("/grants mobile list overflow").isLessThanOrEqualTo(0);
        assertThat(mobileList.get("summaryBorderStyle").asString()).isEqualTo("solid");

        JsonNode mobileSelected = run(selectedHtml, 390, 844, """
                const back = document.querySelector(".detail-back");
                window.uip.done({
                  overflow: document.documentElement.scrollWidth - window.innerWidth,
                  hasBackLink: Boolean(back && back.getBoundingClientRect().height > 0)
                });
                """);
        assertThat(mobileSelected.get("overflow").asInt()).as("/grants mobile detail overflow").isLessThanOrEqualTo(0);
        assertThat(mobileSelected.get("hasBackLink").asBoolean()).isTrue();

        String emptyGrantsHtml = render(owner, "/grants?host=" + host + "&q=no-such-session", "ko");
        assertThat(emptyGrantsHtml).doesNotContain("class=\"pager\"");
    }

    @Test
    @DisplayName("UIP-04: /oauth folds the OAuth-off enable steps so sections and the client list appear above the fold, renders section links as pills, and hides dead pagers on empty page 1")
    void uip04_oauthCompactStatusAndEmptyPagers() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = render(owner, "/oauth?clients=live&connections=live", "ko");
        JsonNode res = run(html, 1440, 900, """
                const enableFold = document.querySelector(".oauth-enable-fold");
                const sections = [...document.querySelectorAll(".oauth-section-pill")];
                const clientsHeading = document.getElementById("oauth-clients-heading");
                const closedOpen = enableFold.open;
                const headingBottom = Math.round(clientsHeading.getBoundingClientRect().bottom);
                enableFold.open = true;
                const stepsCount = enableFold.querySelectorAll("ol li").length;
                window.uip.done({
                  overflow: document.documentElement.scrollWidth - window.innerWidth,
                  closedAtStart: !closedOpen,
                  headingBottom,
                  stepsCount,
                  sectionPillCount: sections.length,
                  sectionPillBorder: sections.map((a) => getComputedStyle(a).borderTopStyle),
                  pagersWhenEmpty: document.querySelectorAll(".pager").length,
                  hasEmptyClients: Boolean(document.querySelector(".oauth-list .empty-state"))
                });
                """);
        assertThat(res.get("overflow").asInt()).isLessThanOrEqualTo(0);
        assertThat(res.get("closedAtStart").asBoolean()).isTrue();
        assertThat(res.get("headingBottom").asInt()).isLessThanOrEqualTo(900);
        assertThat(res.get("stepsCount").asInt()).isEqualTo(3);
        assertThat(res.get("sectionPillCount").asInt()).isEqualTo(2);
        assertThat(texts(res.get("sectionPillBorder"))).containsOnly("solid");
        if (res.get("hasEmptyClients").asBoolean()) {
            assertThat(res.get("pagersWhenEmpty").asInt()).isLessThanOrEqualTo(1);
        }

        JsonNode mobileOauth = run(html, 390, 844, """
                const enableFold = document.querySelector(".oauth-enable-fold");
                const sections = [...document.querySelectorAll(".oauth-section-pill")];
                window.uip.done({
                  overflow: document.documentElement.scrollWidth - window.innerWidth,
                  closedAtStart: !enableFold.open,
                  sectionPillCount: sections.length
                });
                """);
        assertThat(mobileOauth.get("overflow").asInt()).as("/oauth mobile overflow").isLessThanOrEqualTo(0);
        assertThat(mobileOauth.get("closedAtStart").asBoolean()).isTrue();
        assertThat(mobileOauth.get("sectionPillCount").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("UIP-05: interactive controls across /oauth, /grants, /projects, and /verifications use cursor:pointer while disabled controls use cursor:not-allowed")
    void uip05_interactiveElementsUsePointerCursorAndDisabledUseNotAllowed() throws Exception {
        Seeded project = seeds.project();
        seeds.requireVerification(project);
        String host = "cur" + SEQUENCE.incrementAndGet();
        aliases.grant(new GrantCommand(host + ":s1", project.project(), List.of("issue", "verification_record"), null, null),
                "Cursor Session", TestOwners.OWNER);
        String task = seeds.task(project, "Cursor task");
        verifications.recordVerification(host + ":s1", new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new TargetInput("task", task)), "Checked.",
                List.of(new ItemInput("c1", "how", "exp", "act", "PASS")), "PASS", Seeds.REASON, null, null, null));
        Browser owner = Browser.signedIn(mvc);

        JsonNode oauthCursors = run(render(owner, "/oauth", "ko"), 1440, 900, """
                document.getElementById("modal-register-client").showModal();
                window.uip.done({
                  select: getComputedStyle(document.getElementById("oauth-clients-filter")).cursor,
                  howtoSummary: getComputedStyle(document.querySelector(".oauth-howto > summary")).cursor,
                  enableSummary: getComputedStyle(document.querySelector(".oauth-enable-fold > summary")).cursor,
                  sectionLink: getComputedStyle(document.querySelector(".oauth-section-pill")).cursor,
                  radioOption: getComputedStyle(document.querySelector(".radio-option")).cursor,
                  radioInput: getComputedStyle(document.querySelector(".radio-option input[type='radio']")).cursor,
                  disabledSubmit: getComputedStyle(document.querySelector("#modal-revoke-client [data-confirm-submit]")).cursor
                });
                """);
        assertThat(oauthCursors.get("select").asString()).isEqualTo("pointer");
        assertThat(oauthCursors.get("howtoSummary").asString()).isEqualTo("pointer");
        assertThat(oauthCursors.get("enableSummary").asString()).isEqualTo("pointer");
        assertThat(oauthCursors.get("sectionLink").asString()).isEqualTo("pointer");
        assertThat(oauthCursors.get("radioOption").asString()).isEqualTo("pointer");
        assertThat(oauthCursors.get("radioInput").asString()).isEqualTo("pointer");
        assertThat(oauthCursors.get("disabledSubmit").asString()).isEqualTo("not-allowed");

        JsonNode grantsCursors = run(render(owner, "/grants?host=" + host, "ko"), 1440, 900, """
                document.querySelector(".grants-filter-fold").open = true;
                document.getElementById("grant-scope-filter").open = true;
                window.uip.done({
                  filterSummary: getComputedStyle(document.querySelector(".grants-filter-fold > summary")).cursor,
                  hostSelect: getComputedStyle(document.getElementById("grant-host-filter")).cursor,
                  scopeTrigger: getComputedStyle(document.querySelector(".scope-filter-trigger")).cursor,
                  scopeCheckbox: getComputedStyle(document.querySelector(".scope-filter-option input[type='checkbox']")).cursor,
                  scopeOption: getComputedStyle(document.querySelector(".scope-filter-option")).cursor,
                  summaryPill: getComputedStyle(document.querySelector(".list-summary a.count-pill")).cursor,
                  sessionLink: getComputedStyle(document.querySelector("a.session-link")).cursor,
                  disabledDelete: getComputedStyle(document.querySelector("#modal-delete-session [data-confirm-submit]")).cursor
                });
                """);
        assertThat(grantsCursors.get("filterSummary").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("hostSelect").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("scopeTrigger").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("scopeCheckbox").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("scopeOption").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("summaryPill").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("sessionLink").asString()).isEqualTo("pointer");
        assertThat(grantsCursors.get("disabledDelete").asString()).isEqualTo("not-allowed");

        JsonNode projectsCursors = run(render(owner, "/projects", "ko"), 1440, 900, """
                document.getElementById("modal-project-edit").showModal();
                window.uip.done({
                  activeSwitch: getComputedStyle(document.querySelector("label.toggle-switch")).cursor,
                  rowToggle: getComputedStyle(document.querySelector(".project-toggle-btn")).cursor,
                  verifyToggle: getComputedStyle(document.querySelector(".project-verify-cell .project-toggle-btn")).cursor,
                  quickLinksSummary: getComputedStyle(document.querySelector(".project-actions > button[data-open-project-links]")).cursor,
                  editActiveSelect: getComputedStyle(document.getElementById("edit-project-active")).cursor
                });
                """);
        assertThat(projectsCursors.get("activeSwitch").asString()).isEqualTo("pointer");
        assertThat(projectsCursors.get("rowToggle").asString()).isEqualTo("pointer");
        assertThat(projectsCursors.get("verifyToggle").asString()).isEqualTo("pointer");
        assertThat(projectsCursors.get("quickLinksSummary").asString()).isEqualTo("pointer");
        assertThat(projectsCursors.get("editActiveSelect").asString()).isEqualTo("pointer");

        JsonNode verificationsCursors = run(render(owner, "/verifications?project=" + project.project(), "ko"), 1440, 900, """
                const latest = document.getElementById("latest");
                const latestLabel = document.querySelector("label[for='latest']");
                const enabledLabelCursor = getComputedStyle(latestLabel).cursor;
                latest.disabled = true;
                const disabledCheckboxLabelCursor = getComputedStyle(latestLabel).cursor;
                latest.disabled = false;
                const radio = document.createElement("input");
                radio.type = "radio";
                radio.id = "uip-disabled-radio";
                radio.disabled = true;
                const radioLabel = document.createElement("label");
                radioLabel.htmlFor = "uip-disabled-radio";
                radioLabel.textContent = "Disabled radio";
                document.body.append(radio, radioLabel);
                const disabledRadioLabelCursor = getComputedStyle(radioLabel).cursor;
                window.uip.done({
                  countPill: getComputedStyle(document.querySelector("#verification-counts a.count-pill")).cursor,
                  projectSelect: getComputedStyle(document.getElementById("project")).cursor,
                  latestCheckbox: getComputedStyle(latest).cursor,
                  latestLabel: enabledLabelCursor,
                  disabledCheckboxLabelCursor,
                  disabledRadioLabelCursor,
                  verificationLink: getComputedStyle(document.querySelector("a.verification-link")).cursor
                });
                """);
        assertThat(verificationsCursors.get("countPill").asString()).isEqualTo("pointer");
        assertThat(verificationsCursors.get("projectSelect").asString()).isEqualTo("pointer");
        assertThat(verificationsCursors.get("latestCheckbox").asString()).isEqualTo("pointer");
        assertThat(verificationsCursors.get("latestLabel").asString()).isEqualTo("pointer");
        assertThat(verificationsCursors.get("disabledCheckboxLabelCursor").asString()).isEqualTo("not-allowed");
        assertThat(verificationsCursors.get("disabledRadioLabelCursor").asString()).isEqualTo("not-allowed");
        assertThat(verificationsCursors.get("verificationLink").asString()).isEqualTo("pointer");
    }

    @Test
    @DisplayName("Criteria milestone links never nest details/summary inside anchors even for 80-character milestone names")
    void criteriaLongMilestoneLinkHasNoNestedDetails() throws Exception {
        Seeded project = seeds.project();
        String longMilestone = "Release 2026 Q4 Extended Acceptance Milestone Verification Gate Pipeline 80chars";
        assertThat(longMilestone.length()).isGreaterThan(48).isLessThanOrEqualTo(100);
        seeds.milestone(project, longMilestone);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", project.project());
        fields.put("milestone_name", longMilestone);
        fields.put("code", "GATE-01");
        fields.put("goal_label", "Readiness");
        fields.put("criterion_text", "Long milestone name renders without interactive nesting.");
        saves.save(Seeds.AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "criterion",
                project.code() + "-C-0001", 0L, criterionFields(fields), Seeds.REASON));

        Browser owner = Browser.signedIn(mvc);
        String html = render(owner, "/criteria?project=" + project.project(), "ko");
        JsonNode res = run(html, 1440, 900, """
                const grid = document.querySelector(".criteria-table.veridger-grid.tabulator");
                const link = grid ? grid.querySelector(".tabulator-row a.criterion-milestone-link") : null;
                link.focus();
                let clickedHref = null;
                link.addEventListener("click", (event) => {
                  event.preventDefault();
                  clickedHref = link.getAttribute("href");
                });
                link.click();
                const enterEvent = new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true });
                link.dispatchEvent(enterEvent);
                window.uip.done({
                  gridMounted: Boolean(grid),
                  nestedDetailsInAnchor: document.querySelectorAll("a details, a summary").length,
                  hasLink: Boolean(link),
                  focused: document.activeElement === link,
                  title: link ? link.getAttribute("title") : "",
                  text: link ? link.textContent.trim() : "",
                  clickedHref: clickedHref || "",
                  detailsOpenCount: grid ? grid.querySelectorAll(".tabulator-row details[open]").length : -1
                });
                """);
        assertThat(res.get("gridMounted").asBoolean()).isTrue();
        assertThat(res.get("nestedDetailsInAnchor").asInt()).isZero();
        assertThat(res.get("hasLink").asBoolean()).isTrue();
        assertThat(res.get("focused").asBoolean()).isTrue();
        assertThat(res.get("title").asString()).isEqualTo(longMilestone);
        assertThat(res.get("text").asString()).isEqualTo(longMilestone);
        assertThat(res.get("clickedHref").asString()).contains("/criteria?project=" + project.project());
        assertThat(res.get("detailsOpenCount").asInt()).isZero();
    }

    @Test
    @DisplayName("passkey.js respects prefers-reduced-motion: reduce when scrolling the status banner into view")
    void passkeyRespectsReducedMotionPreference() throws Exception {
        String baseHtml = """
                <!DOCTYPE html>
                <html lang="en"><head><meta charset="utf-8"></head><body>
                <p id="passkey-status" data-failed="Failed" data-unsupported="Unsupported" tabindex="-1" hidden></p>
                <button id="passkey-signin" type="button">Sign in</button>
                <script src="/js/passkey.js" defer></script>
                </body></html>
                """;
        for (boolean reduced : List.of(true, false)) {
            String stub = """
                    <script>
                    window.__scrollBehaviors = [];
                    window.matchMedia = (q) => ({ matches: %s && q.includes("prefers-reduced-motion"), media: q });
                    Object.defineProperty(window, "PublicKeyCredential", { value: undefined, configurable: true });
                    Element.prototype.scrollIntoView = function (opts) {
                      window.__scrollBehaviors.push(opts && opts.behavior);
                    };
                    </script>
                    """.formatted(reduced);
            String html = baseHtml.replace("<head>", "<head>" + stub);
            JsonNode res = run(html, 1024, 768, """
                    window.uip.done({
                      behaviors: window.__scrollBehaviors,
                      statusHidden: document.getElementById("passkey-status").hidden
                    });
                    """);
            assertThat(res.get("statusHidden").asBoolean()).isFalse();
            assertThat(texts(res.get("behaviors"))).containsExactly(reduced ? "auto" : "smooth");
        }
    }

    private static FieldsInput criterionFields(Map<String, String> raw) {
        return new FieldsInput(patch(raw, "project_id"), null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, patch(raw, "milestone_name"), patch(raw, "goal_label"), patch(raw, "code"),
                patch(raw, "criterion_text"));
    }

    private static Patch<String> patch(Map<String, String> raw, String key) {
        return raw.containsKey(key) ? Patch.set(raw.get(key)) : null;
    }

    private String render(Browser owner, String uri, String language) throws Exception {
        return owner.perform(owner.get(uri).header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private JsonNode run(String html, int width, int height, String scenario) throws Exception {
        Path dir = Files.createDirectories(work.resolve("uip" + SEQUENCE.incrementAndGet()));
        Files.createDirectories(dir.resolve("js"));
        Files.createDirectories(dir.resolve("css"));
        for (String script : SCRIPTS) {
            copy("static/js/" + script, dir.resolve("js").resolve(script));
        }
        for (String style : STYLES) {
            copy("static/css/" + style, dir.resolve("css").resolve(style));
        }
        Files.writeString(dir.resolve("before.js"), BEFORE);
        Files.writeString(dir.resolve("scenario.js"), "\"use strict\";\nwindow.addEventListener(\"load\", async () => {\ntry {\n"
                + "if (window.VeridgerGrid && typeof window.VeridgerGrid.ready === \"function\") { await window.VeridgerGrid.ready(); }\n"
                + "void document.documentElement.offsetHeight;\n"
                + scenario + """
                } catch (failure) {
                  window.uip.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                });
                """);
        String page = html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Files.writeString(dir.resolve("page.html"), page);
        Files.writeString(dir.resolve("outer.js"), OUTER_SCRIPT);
        Path outer = dir.resolve("outer.html");
        Files.writeString(outer, OUTER.formatted(width, height));
        Path out = dir.resolve("dom.html");
        Path err = dir.resolve("browser.log");
        HeadlessBrowser.run(List.of(HeadlessBrowser.executable(), "--headless=new", "--no-sandbox", "--disable-gpu",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--window-size=1500,1000", "--user-data-dir=" + dir.resolve("profile"), "--virtual-time-budget=5000",
                "--dump-dom", outer.toUri().toString()), out, err, dir.resolve("profile"), Duration.ofSeconds(120));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        assertThat(matcher.find()).as("the results of the scenario (log %s)", Files.readString(err, StandardCharsets.UTF_8))
                .isTrue();
        JsonNode results = JSON.readTree(matcher.group(1).replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&amp;", "&"));
        assertThat(results.path("scenarioError").isMissingNode()).as("scenario completed: %s",
                results.path("scenarioError")).isTrue();
        assertThat(texts(results.get("pageErrors"))).as("page script errors").isEmpty();
        return results;
    }

    private static void copy(String resource, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            Files.copy(in, target);
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private static List<Integer> ints(JsonNode array) {
        List<Integer> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asInt()));
        return values;
    }
}
