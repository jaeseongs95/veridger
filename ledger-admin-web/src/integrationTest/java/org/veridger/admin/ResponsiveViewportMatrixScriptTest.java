// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.Paging;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.TestBrowser;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantPresetService;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.GrantPresetService.DeleteCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.CiTokenService.IssueCommand;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.ci.OidcTrustService.SavePolicyCommand;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.PartInput;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;

/**
 * Automated real-browser verification across fifteen responsive viewports (Compact 320/360/390/412, Medium 768/820,
 * Expanded 1024, Desktop 1280x720, 1280x800, 1366x768, 1440x900, 1536x864, 1920x930, 1920x1080, 2560x1440) and every
 * admin screen: horizontal overflow, non-matrix table scroll, text cut off in table cells, desktop sidebar/topbar
 * alignment, touch targets of 44px on a coarse pointer and of 24px on a desktop, 16px form inputs, first-fold
 * detail visibility, drawer/bottom-nav transitions, full-screen compact dialogs, top-layer toasts, dirty-close & IME
 * guards, 200% text zoom, focus non-obscuration, dark-theme first paint, strict CSP violation detection, and Tabulator
 * v6 interactive behavior.
 */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class ResponsiveViewportMatrixScriptTest {

    /** The pages of the browser on which checks run at the same time ({@link #sideBySide}). */
    private static final int PAGES_SIDE_BY_SIDE = 4;

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";

    private record Viewport(String name, int width, int height, boolean mobile) {
    }

    private static final Viewport PHONE = new Viewport("390x844", 390, 844, true);
    private static final Viewport TABLET = new Viewport("1024x768", 1024, 768, false);
    private static final Viewport LAPTOP = new Viewport("1280x800", 1280, 800, false);
    private static final List<Viewport> VIEWPORTS = List.of(
            new Viewport("320x568", 320, 568, true),
            new Viewport("360x780", 360, 780, true),
            PHONE,
            new Viewport("412x915", 412, 915, true),
            new Viewport("768x1024", 768, 1024, false),
            new Viewport("820x1180", 820, 1180, false),
            TABLET,
            new Viewport("1280x720", 1280, 720, false),
            LAPTOP,
            new Viewport("1366x768", 1366, 768, false),
            new Viewport("1440x900", 1440, 900, false),
            new Viewport("1536x864", 1536, 864, false),
            new Viewport("1920x930", 1920, 930, false),
            new Viewport("1920x1080", 1920, 1080, false),
            new Viewport("2560x1440", 2560, 1440, false));

    /**
     * The function {@code cutText(root, right)}: the texts shown in {@code root} that a person cannot read to their end,
     * because they reach past {@code right} or an element up to {@code root} cuts them off. A text that can be scrolled to is
     * readable, and so is one shortened on purpose by an element inside {@code root} (an ellipsis or a number of lines) when a
     * person without a mouse gets to the whole text, too: it is a link or the summary that leads to it, or a button beside it
     * copies it. For the body of a function: each check has the function for itself.
     */
    private static final String CUT_TEXT = """
            const cutText = (root, right) => {
              const cut = [];
              const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
              for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                const parent = node.parentElement;
                if (!node.data.trim() || !parent.checkVisibility({ visibilityProperty: true })) continue;
                if (parent.closest(".sr-only, script, style, template, option")) continue;
                const range = document.createRange();
                range.selectNodeContents(node);
                const rects = [...range.getClientRects()].filter((r) => r.width > 0 && r.height > 0);
                if (rects.length === 0) continue;
                const end = Math.max(...rects.map((r) => r.right));
                const bottom = Math.max(...rects.map((r) => r.bottom));
                let readable = false;
                let over = 0;
                for (let el = parent; el; el = el.parentElement) {
                  const style = getComputedStyle(el);
                  const box = el.getBoundingClientRect();
                  const scrolls = [style.overflowX, style.overflowY].some((value) => value === "auto" || value === "scroll");
                  const shortened = el !== root && style.display !== "inline"
                      && (style.textOverflow === "ellipsis" || style.webkitLineClamp !== "none");
                  const reached = el.closest("a[href], button, summary") || el.parentElement.querySelector("[data-copy]");
                  if (scrolls || shortened && reached) { readable = true; break; }
                  if (style.display !== "inline" && ["hidden", "clip"].includes(style.overflowX)) {
                    over = Math.max(over, end - box.right);
                  }
                  if (style.display !== "inline" && ["hidden", "clip"].includes(style.overflowY)) {
                    over = Math.max(over, bottom - box.bottom - 3);
                  }
                  if (el === root) break;
                }
                if (!readable) { over = Math.max(over, end - right); }
                if (over > 1.5) {
                  cut.push(node.data.trim().slice(0, 40) + "(over=" + Math.round(over) + ")");
                }
              }
              return cut;
            };
            """;

    /**
     * The function {@code smallTargets(least)}: the links and controls of the page that are smaller than {@code least} in either
     * direction. A click on its label ticks a box, so the label is the target of the box. A link in a sentence has the height of
     * its line (WCAG 2.2, 2.5.8). For the body of a function.
     */
    private static final String SMALL_TARGETS = """
            const smallTargets = (least) => {
              const inSentence = (el) => {
                if (!el.matches("a") || getComputedStyle(el).display !== "inline") return false;
                let block = el.parentElement;
                while (getComputedStyle(block).display === "inline") block = block.parentElement;
                const rest = block.cloneNode(true);
                for (const other of rest.querySelectorAll("a, button, .cell-label, .sr-only")) other.remove();
                return /[\\p{L}\\p{N}]/u.test(rest.textContent);
              };
              const small = [];
              for (const el of document.querySelectorAll("a[href], button, summary, select, textarea, input:not([type=hidden]), "
                  + "[role=menuitem], [tabindex='0'][role]:not([role=region])")) {
                if (!el.checkVisibility({ visibilityProperty: true }) || el.closest(".sr-only")) continue;
                const box = el.matches("[type=checkbox], [type=radio]") && el.labels[0] || el;
                const rect = box.getBoundingClientRect();
                if (rect.width === 0 || rect.height === 0 || inSentence(el)) continue;
                if (rect.height < least - 0.5 || rect.width < least - 0.5) {
                  small.push(el.outerHTML.replace(/\\s+/g, " ").slice(0, 100) + " " + Math.round(rect.width) + "x"
                      + Math.round(rect.height));
                }
              }
              return small;
            };
            """;

    private static final String AUDIT_SCRIPT = """
            ((mobile, isDetail, isOverview) => {
            """ + CUT_TEXT + SMALL_TARGETS + """
              const problems = [];
              const vw = document.documentElement.clientWidth;
              const vh = window.innerHeight;
              const docOverflow = document.documentElement.scrollWidth - vw;
              if (docOverflow > 1) {
                let culprit = "";
                let maxRight = vw;
                for (const el of document.querySelectorAll("body *")) {
                  const style = getComputedStyle(el);
                  if (style.display === "none" || style.visibility === "hidden") continue;
                  const r = el.getBoundingClientRect();
                  if (r.width === 0 || r.height === 0) continue;
                  if (r.right > maxRight + 1) {
                    maxRight = r.right;
                    culprit = el.tagName.toLowerCase() + (el.id ? "#" + el.id : "")
                        + (el.className && typeof el.className === "string"
                            ? "." + el.className.trim().split(/\\s+/).join(".") : "");
                  }
                }
                problems.push("doc-overflow: scrollWidth=" + document.documentElement.scrollWidth
                    + " > clientWidth=" + vw + (culprit ? " culprit=" + culprit + " right=" + Math.round(maxRight) : ""));
              }

              // Non-matrix .table-wrap must never scroll horizontally and must use adaptive-table (or session-table)
              for (const wrap of document.querySelectorAll(".table-wrap:not(.table-wrap--matrix)")) {
                const style = getComputedStyle(wrap);
                if (style.display === "none" || style.visibility === "hidden") continue;
                const tbl = wrap.querySelector(":scope > table");
                if (tbl && !tbl.classList.contains("adaptive-table") && !tbl.classList.contains("session-table")) {
                  problems.push("non-adaptive-table: " + (tbl.className || "(no class)"));
                }
                if (wrap.clientWidth > 0 && wrap.scrollWidth > wrap.clientWidth + 1) {
                  const wr = wrap.getBoundingClientRect();
                  const cols = [...wrap.querySelectorAll("thead th, .tabulator-col")]
                    .filter((th) => getComputedStyle(th).display !== "none")
                    .map((th) => th.textContent.trim() + "=" + Math.round(th.getBoundingClientRect().width));
                  let culprit = "";
                  for (const el of wrap.querySelectorAll("*")) {
                    const st = getComputedStyle(el);
                    if (st.display === "none" || st.visibility === "hidden") continue;
                    const r = el.getBoundingClientRect();
                    if (r.right > wr.right + 0.5) {
                      culprit = el.tagName.toLowerCase() + "." + String(el.className || "").trim().replace(/\\s+/g, ".")
                        + "(w=" + Math.round(r.width) + ",over=" + Math.round(r.right - wr.right) + ")";
                    }
                  }
                  problems.push("table-wrap-scroll: scrollWidth=" + wrap.scrollWidth + " > clientWidth=" + wrap.clientWidth
                      + " cols=[" + cols.join(", ") + "]" + (culprit ? " culprit=" + culprit : ""));
                }
              }

              // Every text of a table cell can be read to its end, in a table, a grid and a card
              for (const cell of document.querySelectorAll(".table-wrap :is(td, th, .tabulator-cell, .tabulator-col)")) {
                if (!cell.checkVisibility({ visibilityProperty: true })) continue;
                for (const text of cutText(cell, cell.getBoundingClientRect().right)) {
                  problems.push("cell-text-cut: " + text);
                }
              }

              // All visible text/select/textarea controls must have computed font-size >= 16px
              for (const field of document.querySelectorAll("input, select, textarea")) {
                if (field.type === "hidden" || field.type === "checkbox" || field.type === "radio") continue;
                const style = getComputedStyle(field);
                if (style.display === "none" || style.visibility === "hidden") continue;
                const rect = field.getBoundingClientRect();
                if (rect.width === 0 || rect.height === 0) continue;
                const fs = parseFloat(style.fontSize);
                if (fs < 15.9) {
                  problems.push("input-font-small: " + field.tagName + "#" + (field.id || field.name) + " fontSize=" + fs);
                }
              }

              // Every link and control is large enough for the pointer
              if (mobile && !window.matchMedia("(pointer: coarse)").matches) {
                problems.push("coarse-emulation-inactive");
              }
              for (const target of smallTargets(mobile ? 44 : 24)) {
                problems.push("target-small: " + target);
              }

              // The items of a menu belong to it: what stands between them, such as the form of an item, has no role of its own
              for (const item of document.querySelectorAll("[role=menu] [role=menuitem]")) {
                for (let at = item.parentElement; !at.matches("[role=menu]"); at = at.parentElement) {
                  if (at.getAttribute("role") !== "none") { problems.push("menu-item-inside: " + at.outerHTML.slice(0, 80)); }
                }
              }

              // A row of a table holds cells alone: anything else in it is not read with the row
              for (const row of document.querySelectorAll("[role=table] [role=row]")) {
                for (const child of row.children) {
                  if (child.checkVisibility() && !/^(cell|rowheader|columnheader|none)$/.test(child.getAttribute("role"))
                      && !child.matches("td, th")) {
                    problems.push("no-cell-in-row: " + child.outerHTML.slice(0, 80));
                  }
                }
              }

              // Compact 390x844 checks: first-fold h1, detail status button, adaptive table ARIA + cell labels
              if (vw === 390 && vh === 844) {
                const h1 = document.querySelector("main h1");
                if (h1) {
                  const r = h1.getBoundingClientRect();
                  if (r.bottom > vh) {
                    problems.push("h1-below-fold: bottom=" + Math.round(r.bottom));
                  }
                }
                if (isDetail) {
                  const badge = document.querySelector(".page-header .badge");
                  const statusBtn = document.getElementById("status-open-sheet");
                  if (!badge || badge.getBoundingClientRect().bottom > vh) {
                    problems.push("detail-badge-below-fold");
                  }
                  if (statusBtn && statusBtn.getBoundingClientRect().bottom > vh) {
                    problems.push("status-btn-below-fold: bottom=" + Math.round(statusBtn.getBoundingClientRect().bottom));
                  }
                }
                for (const tbl of document.querySelectorAll(".table-wrap:not(.table-wrap--matrix) > table.adaptive-table")) {
                  if (tbl.getAttribute("role") !== "table") {
                    problems.push("adaptive-table-missing-role");
                  }
                  const firstRow = tbl.querySelector("tbody tr");
                  if (firstRow && firstRow.getAttribute("role") !== "row") {
                    problems.push("adaptive-row-missing-role");
                  }
                  if (firstRow) {
                    for (const td of firstRow.querySelectorAll("td")) {
                      const tdStyle = getComputedStyle(td);
                      if (tdStyle.display === "none") continue;
                      if (td.getAttribute("role") !== "cell") {
                        problems.push("adaptive-cell-missing-role");
                        break;
                      }
                      const lbl = td.querySelector(".cell-label");
                      if (lbl && getComputedStyle(lbl).display === "none") {
                        problems.push("adaptive-cell-label-hidden");
                        break;
                      }
                    }
                  }
                }
              }

              // Desktop fixed sidebar ergonomics, zero-collapse Tabulator grids, and topbar-to-main alignment (>= 1200px)
              if (vw >= 1200) {
                const sidebar = document.getElementById("sidebar");
                if (sidebar && getComputedStyle(sidebar).display !== "none"
                    && getComputedStyle(sidebar).visibility !== "hidden") {
                  const oy = getComputedStyle(sidebar).overflowY;
                  if (oy !== "auto" && oy !== "scroll") {
                    problems.push("sidebar-not-scrollable: overflowY=" + oy);
                  }
                  const navLink = sidebar.querySelector(".nav-list a");
                  if (navLink) {
                    const navFs = parseFloat(getComputedStyle(navLink).fontSize);
                    const navH = navLink.getBoundingClientRect().height;
                    if (navFs < 14.9) {
                      problems.push("sidebar-font-small: fontSize=" + navFs);
                    }
                    if (navH < 35.5) {
                      problems.push("sidebar-item-short: height=" + Math.round(navH));
                    }
                  }
                  if (vh >= 930 && sidebar.scrollHeight > sidebar.clientHeight) {
                    problems.push("sidebar-scrolls: scrollH=" + sidebar.scrollHeight + " clientH=" + sidebar.clientHeight);
                  }
                  const activeNav = sidebar.querySelector('.nav-list a[aria-current="page"]');
                  if (activeNav) {
                    const sr = sidebar.getBoundingClientRect();
                    const ar = activeNav.getBoundingClientRect();
                    if (ar.height > 0 && (ar.top < sr.top - 2 || ar.bottom > sr.bottom + 2)) {
                      problems.push("sidebar-active-item-clipped: top=" + Math.round(ar.top) + " bottom=" + Math.round(ar.bottom));
                    }
                  }
                }
                for (const grid of document.querySelectorAll(".veridger-grid")) {
                  if (grid.getAttribute("role") !== "table") {
                    problems.push("grid-role-not-table: " + grid.getAttribute("role"));
                  }
                  const badHolder = grid.querySelector(".tabulator-tableholder[tabindex]");
                  if (badHolder) {
                    problems.push("grid-tableholder-has-tabindex");
                  }
                  for (const col of grid.querySelectorAll(".tabulator-col")) {
                    if (getComputedStyle(col).display === "none") {
                      problems.push("desktop-tabulator-hidden-col: " + (col.textContent || "").trim().slice(0, 40));
                      break;
                    }
                  }
                }
                for (const collapse of document.querySelectorAll(".tabulator-responsive-collapse")) {
                  if (collapse.querySelector("table")) {
                    problems.push("collapse-contains-nested-table");
                  }
                  if (collapse.textContent && collapse.textContent.trim().length > 0
                      && getComputedStyle(collapse).display !== "none") {
                    problems.push("desktop-tabulator-collapse: " + collapse.textContent.trim().slice(0, 60));
                    break;
                  }
                }
                const topbarInner = document.querySelector(".topbar-inner");
                const mainEl = document.querySelector("main");
                if (topbarInner && mainEl) {
                  const ir = topbarInner.getBoundingClientRect();
                  const mr = mainEl.getBoundingClientRect();
                  if (ir.width > 0 && mr.width > 0) {
                    const leftDiff = Math.abs(Math.round(ir.left - mr.left));
                    const rightDiff = Math.abs(Math.round(ir.right - mr.right));
                    if (mainEl.classList.contains("narrow")) {
                      if (Math.abs(leftDiff - rightDiff) > 2) {
                        problems.push("narrow-main-not-centered: leftDiff=" + leftDiff + " rightDiff=" + rightDiff);
                      }
                    } else if (leftDiff > 32 || rightDiff > 32) {
                      problems.push("topbar-main-misaligned: leftDiff=" + leftDiff + " rightDiff=" + rightDiff);
                    }
                  }
                }
              }

              // Overview must have no nested vertical scroll regions
              if (isOverview) {
                for (const sel of [".version-readiness-grid", ".rollup-grid"]) {
                  const el = document.querySelector(sel);
                  if (el) {
                    const oy = getComputedStyle(el).overflowY;
                    if (oy === "auto" || oy === "scroll") {
                      problems.push("nested-scroll: " + sel + " overflowY=" + oy);
                    }
                  }
                }
              }

              if (problems.length > 0) {
                const main = document.querySelector("main");
                problems.push("diag: innerW=" + vw + " bodyW=" + Math.round(document.body.getBoundingClientRect().width)
                    + " bodyPadL=" + getComputedStyle(document.body).paddingLeft
                    + " mainW=" + (main ? Math.round(main.getBoundingClientRect().width) : -1)
                    + " m75=" + window.matchMedia("(min-width: 75rem)").matches
                    + " ctrlH=" + getComputedStyle(document.documentElement).getPropertyValue("--control-h").trim());
              }
              return problems;
            })(%s, %s, %s)""";

    private static final String CONTRAST_SCRIPT = """
            ((theme) => {
              const problems = [];
              const seen = new Set();
              const pushProblem = (msg) => {
                if (problems.length < 20 && !seen.has(msg)) {
                  seen.add(msg);
                  problems.push(msg);
                }
              };
              const parseColor = (raw) => {
                if (!raw) return null;
                const m = raw.match(/rgba?\\(\\s*([\\d.]+)[,\\s]+([\\d.]+)[,\\s]+([\\d.]+)(?:[,/\\s]+([\\d.]+))?\\s*\\)/i);
                if (!m) {
                  pushProblem("unknown color: " + raw);
                  return null;
                }
                return { r: Number(m[1]), g: Number(m[2]), b: Number(m[3]), a: m[4] === undefined ? 1 : Number(m[4]) };
              };
              const composite = (src, dst) => {
                const a = src.a + dst.a * (1 - src.a);
                if (a <= 0) return { r: 255, g: 255, b: 255, a: 1 };
                return {
                  r: (src.r * src.a + dst.r * dst.a * (1 - src.a)) / a,
                  g: (src.g * src.a + dst.g * dst.a * (1 - src.a)) / a,
                  b: (src.b * src.a + dst.b * dst.a * (1 - src.a)) / a,
                  a
                };
              };
              const lum = (c) => {
                const ch = (v) => {
                  const s = v / 255;
                  return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
                };
                return 0.2126 * ch(c.r) + 0.7152 * ch(c.g) + 0.0722 * ch(c.b);
              };
              const ratio = (a, b) => {
                const la = lum(a);
                const lb = lum(b);
                return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
              };
              const canvasBg = theme === "dark" ? { r: 11, g: 15, b: 23, a: 1 } : { r: 255, g: 255, b: 255, a: 1 };
              const fade = (color, op) => ({ ...color, a: color.a * op });
              const opacityOf = (el) => parseFloat(getComputedStyle(el).opacity || "1");
              // What is seen of ink in el and of the ground beside it, once for each color of a gradient under it. An element is
              // drawn with all that is in it before its opacity fades it, so the ink and the ground come closer together.
              const drawn = (el, ink) => {
                const path = [];
                for (let cur = el; cur && cur.nodeType === 1; cur = cur.parentElement) { path.unshift(getComputedStyle(cur)); }
                const draw = (i, under) => {
                  if (i === path.length) { return [{ ink: composite(ink, under), ground: under }]; }
                  const base = composite(parseColor(path[i].backgroundColor) || fade(under, 0), under);
                  const stops = path[i].backgroundImage.includes("linear-gradient")
                    ? [...path[i].backgroundImage.matchAll(/rgba?\\([^)]+\\)/gi)].map((m) => parseColor(m[0])).filter(Boolean)
                    : [fade(base, 0)];
                  const op = parseFloat(path[i].opacity || "1");
                  return stops.flatMap((stop) => draw(i + 1, composite(stop, base))).map((shown) =>
                    ({ ink: composite(fade(shown.ink, op), under), ground: composite(fade(shown.ground, op), under) }));
                };
                return draw(0, canvasBg);
              };
              const worstOf = (el, ink) => drawn(el, ink).map((shown) => ({ ...shown, ratio: ratio(shown.ink, shown.ground) }))
                .reduce((worst, shown) => shown.ratio < worst.ratio ? shown : worst);
              const describe = (el) => el.tagName.toLowerCase() + (el.id ? "#" + el.id : "")
                + (typeof el.className === "string" && el.className.trim()
                  ? "." + el.className.trim().split(/\\s+/).slice(0, 3).join(".") : "");
              const isHiddenByClosedDetails = (el) => {
                for (let cur = el.closest("details:not([open])"); cur; cur = cur.parentElement?.closest("details:not([open])") || null) {
                  const summary = cur.querySelector(":scope > summary");
                  if (!summary || !summary.contains(el)) {
                    return true;
                  }
                }
                return false;
              };
              const fmtRgb = (c) => "rgb(" + Math.round(c.r) + "," + Math.round(c.g) + "," + Math.round(c.b) + ")";
              const checkedTextEls = new Set();
              const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
              for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                if (!node.data || !node.data.trim()) continue;
                const el = node.parentElement;
                if (!el || checkedTextEls.has(el)) continue;
                checkedTextEls.add(el);
                if (el.closest(".sr-only, [hidden], dialog:not([open]), script, style, template, option, :disabled, [aria-disabled='true']")) continue;
                if (isHiddenByClosedDetails(el)) continue;
                const cs = getComputedStyle(el);
                if (cs.display === "none" || cs.visibility === "hidden") continue;
                const rect = el.getBoundingClientRect();
                if (rect.width <= 0 || rect.height <= 0) continue;
                if (!el.checkVisibility({ opacityProperty: true })) continue;
                const color = parseColor(cs.color);
                if (!color) continue;
                const { ratio: worst, ink, ground } = worstOf(el, color);
                const fs = parseFloat(cs.fontSize);
                const fw = parseInt(cs.fontWeight, 10) || 400;
                const min = (fs >= 24 || (fs >= 18.66 && fw >= 700)) ? 3.0 : 4.5;
                if (worst < min - 0.01) {
                  const kind = el.closest(".badge") ? "badge"
                    : el.closest("[data-vg-selected], .session-row.is-selected") ? "selected-row"
                    : "text";
                  pushProblem(theme + " " + kind + "-contrast: " + describe(el)
                    + " ratio=" + worst.toFixed(2) + " (< " + min.toFixed(1) + ")"
                    + " fg=" + fmtRgb(ink) + " bg=" + fmtRgb(ground)
                    + " text=" + JSON.stringify(node.data.trim().slice(0, 24)));
                }
              }
              // a link among the words of a sentence shows by more than its color (WCAG 1.4.1)
              for (const link of document.querySelectorAll("p a[href]")) {
                const cs = getComputedStyle(link);
                if (cs.display !== "inline" || !link.checkVisibility() || link.closest("dialog:not([open])")) continue;
                const words = [...link.parentElement.childNodes].filter((node) => node !== link && !node.matches?.("a, .sr-only"))
                  .map((node) => node.textContent).join("");
                if (!/\\p{L}/u.test(words) || cs.textDecorationLine.includes("underline")) continue;
                const [own, around] = [parseColor(cs.color), parseColor(getComputedStyle(link.parentElement).color)];
                if (own && around && ratio(own, around) < 3) {
                  pushProblem(theme + " link-in-text: " + describe(link) + " in " + describe(link.parentElement)
                    + " ratio=" + ratio(own, around).toFixed(2) + " (< 3.0) and no underline");
                }
              }
              for (const track of document.querySelectorAll(".toggle-track")) {
                if (track.closest("[hidden], dialog:not([open]), :disabled, [aria-disabled='true']")) continue;
                const tr = track.getBoundingClientRect();
                if (tr.width <= 0 || tr.height <= 0) continue;
                for (const part of [track, track.querySelector(".toggle-thumb")]) {
                  const color = part && parseColor(getComputedStyle(part).backgroundColor);
                  if (!color) continue;
                  const r = worstOf(part.parentElement, fade(color, opacityOf(part))).ratio;
                  if (r < 2.99) {
                    pushProblem(theme + (part === track ? " toggle-track-contrast: " : " toggle-thumb-contrast: ") + describe(part)
                      + " ratio=" + r.toFixed(2) + " (< 3.0)");
                  }
                }
              }
              for (const field of document.querySelectorAll("input, select, textarea")) {
                if (field.type === "hidden" || field.type === "checkbox" || field.type === "radio") continue;
                if (field.closest(".sr-only, [hidden], dialog:not([open]), details:not([open])")) continue;
                const cs = getComputedStyle(field);
                if (cs.display === "none" || cs.visibility === "hidden") continue;
                const rect = field.getBoundingClientRect();
                if (rect.width <= 0 || rect.height <= 0) continue;
                const typed = parseColor(cs.color);
                const typedRatio = typed ? worstOf(field, typed).ratio : Infinity;
                if (typedRatio < 4.49) {
                  pushProblem(theme + " field-text-contrast: " + describe(field) + " ratio=" + typedRatio.toFixed(2) + " (< 4.5)");
                }
                if (parseFloat(cs.borderTopWidth) > 0 && cs.borderTopStyle !== "none") {
                  const border = parseColor(cs.borderTopColor);
                  if (border && border.a > 0) {
                    const minBorder = worstOf(field.parentElement, fade(border, opacityOf(field))).ratio;
                    if (minBorder < 2.99) {
                      pushProblem(theme + " control-border-contrast: " + describe(field)
                        + " ratio=" + minBorder.toFixed(2) + " (< 3.0)");
                    }
                  }
                }
              }
              return problems;
            })(%s)""";

    @LocalServerPort
    private int port;

    private final Seeds seeds;

    private final AdrService adrs;

    private final RecordDeliverableService deliverables;

    private final RecordVerificationService verifications;

    private final OAuthAdminService oauthAdmin;

    private final GrantService grants;

    private final GrantPresetService grantPresets;

    private final ProjectAttributeService attributes;

    private final TestSyncService testSync;

    private final CiTokenService ciTokens;

    private final OidcTrustService oidcTrusts;

    private final WorkRuleReadService workRulesRead;

    private final WorkRuleDraftService workRuleDrafts;

    private final WorkRulePublishService workRulePublish;

    private final WorkRuleSetService workRuleSets;

    private final WorkRuleWriteService workRuleWrites;

    private final LinkService links;

    private final ItemStatusService statuses;

    private final TestSql jdbc;

    private final Clock clock;

    /** The browser of the English pages. */
    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1440, 900);

    /** The one browser of the Korean pages, from the first of them on ({@link #koreanPage}). */
    private @Nullable DevToolsBrowser korean;

    /** The records of {@link #allScreens}, from the first test that opens them on. */
    private @Nullable SeededData screenData;

    @AfterAll
    void closeTheKoreanBrowser() throws Exception {
        if (korean != null) {
            korean.close();
        }
    }

    /**
     * A page in Korean, in a browser that was started in Korean: the language of what the browser itself draws in a page (the
     * parts of a date field) is the one it was started with, and the emulated locale of a page changes only its scripts.
     */
    private DevToolsBrowser koreanPage() throws Exception {
        String locale = "ko-KR";
        String acceptLanguage = "ko-KR,ko;q=0.9,en;q=0.5";
        if (korean == null) {
            korean = DevToolsBrowser.start(chrome.folder().resolve("ko"), 1440, 900, locale, acceptLanguage);
        }
        DevToolsBrowser page = korean.page(1440, 900);
        page.setLanguage(locale, acceptLanguage);
        return page;
    }

    /** What the screens show, made once: the tests that open them find the records by their ids. */
    private SeededData allScreens() throws Exception {
        if (screenData == null) {
            screenData = seedAllScreens();
        }
        return screenData;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9774")
    @Test
    @DisplayName("the sign-in page passes the fifteen-viewport checks for a visitor who is not signed in")
    void theSignInPagePassesTheViewportMatrix() throws Exception {
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            String base = "http://127.0.0.1:" + port;
            assertAll(step(browser, "/login", () -> auditScreen(browser, base, "/login", false, false)),
                    step(browser, "/login with its folds open", () -> verifyExpandedDetailsNoClipping(browser, base, List.of("/login"))));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7863")
    @Test
    @DisplayName("all admin screens pass the fifteen-viewport responsive, CSP, accessibility, zoom, and Tabulator interaction checks")
    void allScreensPassViewportMatrixCspAndInteractions() throws Exception {
        SeededData data = allScreens();
        String base = "http://127.0.0.1:" + port;
        String project = data.project().project();

        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signInAsOwner(browser, base);

            // Every step opens its own pages, so one run tells what is wrong in all of them.
            // 1. Audit every authenticated screen across all viewports. These steps only read, so they run side by side.
            List<ThrowingConsumer<DevToolsBrowser>> audits = new ArrayList<>();
            Map<String, String> screens = new LinkedHashMap<>();
            screens.put("overview", "/?project=" + data.project().project());
            screens.put("issues", "/issues?project=" + data.project().project());
            screens.put("issue-detail", "/issues/" + encode(data.issueId()));
            screens.put("specs", "/specs?project=" + data.project().project());
            screens.put("spec-detail", "/specs/detail?id=" + encode(data.specId()));
            screens.put("tasks", "/tasks?project=" + data.project().project());
            screens.put("task-detail", "/tasks/detail?id=" + encode(data.taskId()));
            screens.put("milestones", "/milestones?project=" + data.project().project());
            screens.put("milestone-workspace", "/milestones/workspace?milestoneId="
                    + encode(data.milestoneId()) + "&project=" + encode(data.project().project()));
            screens.put("milestone-none-match", "/milestones/workspace?q=no-such-item&milestoneId="
                    + encode(data.milestoneId()) + "&project=" + encode(data.project().project()));
            screens.put("deliverables", "/deliverables?project=" + data.project().project());
            screens.put("deliverable-detail", "/deliverables/" + data.deliverableId());
            screens.put("verifications", "/verifications?project=" + data.project().project());
            screens.put("reviews", "/reviews?project=" + data.project().project());
            screens.put("review-guidelines", "/reviews/guidelines");
            screens.put("coverage", "/coverage?project=" + data.project().project() + "&milestone=1.0.0");
            screens.put("coverage-project", "/coverage?project=" + data.project().project());
            screens.put("purposes", "/purposes?project=" + data.project().project() + "&milestone=1.0.0");
            screens.put("verifications-waiver", "/verifications?show=WAIVED&project=" + projectWithAWaiver());
            screens.put("verification-detail", "/verifications/" + encode(data.verificationId()));
            screens.put("adrs", "/adrs?project=" + data.project().project());
            screens.put("adr-detail", "/adrs/" + encode(data.adrId()));
            screens.put("history", "/history?project=" + data.project().project());
            screens.put("projects", "/projects");
            screens.put("project-attributes", "/project-attributes?project=" + data.project().project());
            screens.put("project-ci", "/projects/" + encode(data.project().project()) + "/ci");
            screens.put("codes", "/codes");
            screens.put("grants", "/grants");
            screens.put("grants-detail", "/grants?author=" + encode(Seeds.AUTHOR));
            screens.put("oauth", "/oauth");
            screens.put("oauth-keys", "/oauth?tab=keys");
            screens.put("oauth-ci", "/oauth?tab=ci");
            screens.put("oauth-audit", "/oauth?tab=audit");
            screens.put("oauth-consent", data.consentPath());
            screens.put("tests", "/tests?project=" + data.project().project());
            screens.put("tests-new", "/tests/new?project=" + data.project().project());
            screens.put("tests-case", "/tests/" + encode(data.testCaseId()));
            screens.put("tests-tags", "/tests?manageTags=true&project=" + data.project().project());
            screens.put("milestone-tests", "/milestones/workspace?kind=test_case&milestoneId="
                    + encode(data.milestoneId()) + "&project=" + encode(data.project().project()));
            screens.put("milestone-runs", "/milestones/workspace?kind=test_run&milestoneId="
                    + encode(data.milestoneId()) + "&project=" + encode(data.project().project()));
            screens.put("tests-run", "/tests/runs/" + encode(data.testRunId()));
            screens.put("project-rules", "/projects/" + encode(data.project().project()) + "/rules?tab=rules");
            screens.put("project-rules-publish", "/projects/" + encode(data.project().project()) + "/rules?tab=publish");
            screens.put("project-rules-revisions", "/projects/" + encode(data.project().project()) + "/rules?tab=revisions");
            screens.put("project-rules-proposals", "/projects/" + encode(data.project().project()) + "/rules?tab=proposals");
            screens.put("project-rules-acks", "/projects/" + encode(data.project().project()) + "/rules?tab=acknowledgements");
            screens.put("project-rules-violations", "/projects/" + encode(data.project().project()) + "/rules?tab=violations");
            screens.put("rule-sets", "/rule-sets");
            screens.put("rule-set-revisions", "/rule-sets/" + encode(data.sharedRuleSetCode()) + "?tab=revisions");
            screens.put("attachments", "/attachments");
            screens.put("driver", "/driver");
            screens.put("passkeys", "/passkeys");
            screens.put("sessions", "/sessions");
            screens.put("updates", "/updates");

            screens.forEach((name, path) -> {
                boolean isDetail = name.endsWith("-detail")
                        && !List.of("deliverable-detail", "verification-detail", "grants-detail").contains(name);
                audits.add(page -> step(page, name, () -> auditScreen(page, base, path, isDetail, "overview".equals(name))).execute());
            });

            // 2. The 404 error page across all viewports (the log entry of its 404 answer is expected)
            audits.add(page -> refusedStep(page, "error page",
                    () -> auditScreen(page, base, "/no-such-admin-page", false, false)).execute());
            List<Executable> steps = new ArrayList<>(sideBySide(() -> chrome.get().page(1440, 900), base, audits));

            // 2b. Live DOM invariants on /oauth (Step-Up), /projects (EN attributes), and /codes (impact confirm)
            steps.add(step(browser, "live DOM controls", () -> verifyLiveDomControlsOnOAuthProjectsAndCodes(browser, base)));

            // 3. Drawer boundary (1199px drawer vs 1200px fixed rail) + inert + scroll-lock + focus restore + IME Escape
            steps.add(step(browser, "drawer boundary", () -> verifyDrawerBoundary(browser, base, project)));

            // 4. Compact bottom tab bar (5 tabs >= 44px, aria-current, hidden when input focused, Menu opens drawer)
            steps.add(step(browser, "compact bottom tab bar", () -> verifyCompactBottomNav(browser, base, project)));

            // 5. Compact full-screen/bottom-sheet dialog, top-layer toast, dirty-close confirmation, IME guards
            steps.add(step(browser, "compact dialog", () -> verifyCompactDialogAndGuards(browser, base, data.issueId())));

            // 6. Compact filter sheet + URL preservation + removable active filter chips + IME search Enter guard
            steps.add(step(browser, "compact filter sheet", () -> verifyCompactFilterSheetAndChips(browser, base, project)));

            // 8. WCAG 2.4.11 focus not obscured by sticky topbar or bottom tab bar
            steps.add(step(browser, "focus not obscured", () -> verifyFocusNotObscured(browser, base, project, data.issueId())));

            // 8b. The focus after a dialog that was opened from a row of a long page
            steps.add(step(browser, "focus after a dialog", () -> verifyFocusReturnsToTheRow(browser, base)));

            // 9. Dark theme first-paint without white flash (localStorage and system prefers-color-scheme)
            steps.add(step(browser, "dark theme", () -> verifyDarkThemeFirstPaint(browser, base, project)));

            // 10. History Tabulator grid stays free of horizontal scroll and cell clipping under wider Linux font metrics
            //     and opens the JSON diff modal from promoted cells
            steps.add(step(browser, "history with a wide font", () -> verifyHistoryWideFontFitsAt1280(browser, base, project)));

            // 11. Desktop 720p modal footer visibility, ultrawide topbar alignment, promoted project Work rules action,
            //     and custom Grant Preset interactive flows (/grants + OAuth consent)
            steps.add(step(browser, "720p and grant presets", () -> verifyDesktop720pAndGrantPresets(browser, base, data)));

            // 12. Tabulator v6 interactions under strict CSP: sort row order & keyboard sort, column move & resize,
            //     responsive collapse/re-show preserving live CSRF forms, hidden-grid unhide redraw, default project
            //     selection, overview inline attention drilldown & error recovery, and safe internal href validation
            steps.add(step(browser, "Tabulator and inline attention", () -> {
                boolean unset;
                try {
                    verifyTabulatorDefaultProjectAndInlineAttention(browser, base, data);
                } finally {
                    unset = unsetDefaultProject(browser, base, project);
                }
                assertThat(unset).as("the project was the default one and is no longer").isTrue();
            }));

            // 12b. Additional regression depth: SPA active nav scroll visibility, the linking of all cases to a milestone with the mouse, 80+ char unbroken title wrapping at 390px/200% zoom, and
            //      a <select> changed with the keyboard, which keeps its value and the typed values without reloading
            steps.add(step(browser, "active link of the sidebar", () -> verifySpaActiveNavScrollVisibility(browser, base)));
            steps.add(step(browser, "cases of a milestone", () -> verifyCasesOfAMilestone(browser, base, data)));
            steps.add(step(browser, "long unbroken title", () -> verifyLongUnbrokenTitleWrapping(browser, base)));
            steps.add(step(browser, "select changed with the keyboard", () -> {
                attributes.set(seeds.project().project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                        TestOwners.OWNER);
                verifyKeyboardSelectNoAutoReload(browser, base, data);
            }));

            // 12c. A refused edit of a test case (the log entries of its 400 and 409 answers are expected)
            steps.add(refusedStep(browser, "refused edit of a test case",
                    () -> verifyRefusedCaseEditKeepsTheTypedValues(browser, base, data)));

            // 13. Positive control: prove the preload CSP violation detector catches an intentionally blocked inline script
            steps.add(step(browser, "CSP violation detector",
                    () -> verifyCspViolationDetectorCatchesBlockedScript(browser, base)));

            // 14. What only reads, with the records that the steps above have added, side by side: 200% text zoom (root font-size
            //     32px) at 1280x800 and 390x844, rendered WCAG 2.2 AA contrast across light and dark themes (including badges,
            //     selected rows, toggle tracks/thumbs, overview gradient, and enabled form control borders), and the clipping of
            //     expanded <details>
            List<ThrowingConsumer<DevToolsBrowser>> last = new ArrayList<>();
            last.add(page -> step(page, "200% text zoom", () -> verify200PercentZoom(page, base, data)).execute());
            last.add(page -> step(page, "rendered contrast", () -> verifyRenderedContrastLightAndDark(page, base, data)).execute());
            pagesWithDetails(data).forEach(path -> last.add(page -> step(page, "expanded details of " + path,
                    () -> verifyExpandedDetailsNoClipping(page, base, List.of(path))).execute()));
            steps.add(() -> assertAll("side by side", sideBySide(() -> chrome.get().page(1440, 900), base, last)));

            assertAll("admin screens", steps);
        }
    }

    /**
     * A check that opens its own pages. What the browser reports meanwhile is a failure of this step and is not left to the
     * next one, which runs whether or not this one passes.
     */
    private static Executable step(DevToolsBrowser browser, String name, Executable check) {
        return refusedStep(browser, name, () -> assertAll(check,
                () -> assertThat(browser.consoleErrors()).as("%s: console errors", name).isEmpty()));
    }

    /** A {@link #step} in which the server refuses a request, which the browser writes to its log as an error. */
    private static Executable refusedStep(DevToolsBrowser browser, String name, Executable check) {
        return () -> assertAll(name, check,
                () -> assertThat(browser.cspViolations()).as("%s: CSP violations", name).isEmpty(),
                () -> assertThat(browser.runtimeExceptions()).as("%s: runtime exceptions", name).isEmpty(),
                browser::clearObservedErrors);
    }

    /**
     * Runs checks that change nothing on a few signed-in pages at the same time, each check on one page alone, and answers the
     * result of every check. A check waits for its page most of the time, so the pages do not take the processors from each other.
     */
    private static List<Executable> sideBySide(Callable<DevToolsBrowser> opening, String base,
            List<ThrowingConsumer<DevToolsBrowser>> checks) throws Exception {
        List<DevToolsBrowser> pages = new ArrayList<>();
        try {
            // one after another: they are made over the one connection to the browser
            for (int page = 0; page < Math.min(PAGES_SIDE_BY_SIDE, checks.size()); page++) {
                pages.add(opening.call());
                signInAsOwner(pages.getLast(), base);
            }
            BlockingQueue<DevToolsBrowser> free = new LinkedBlockingQueue<>(pages);
            List<Callable<Boolean>> work = checks.stream().map(check -> (Callable<Boolean>) () -> {
                DevToolsBrowser page = free.take();
                try {
                    assertAll(() -> check.accept(page));
                    return true;
                } finally {
                    free.add(page);
                }
            }).toList();
            try (ExecutorService workers = Executors.newFixedThreadPool(pages.size())) {
                return workers.invokeAll(work).stream().map(done -> (Executable) done::get).toList();
            }
        } finally {
            for (DevToolsBrowser page : pages) {
                page.close();
            }
        }
    }

    private void auditScreen(DevToolsBrowser browser, String base, String path, boolean isDetail, boolean isOverview) {
        List<String> failures = new ArrayList<>();
        auditPageAcrossViewports(browser, base, path, isDetail, isOverview, failures);
        assertThat(failures).as("viewport matrix layout/touch/input/alignment audit of %s", path).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9775")
    @Test
    @DisplayName("the lists of a project with hundreds of records of mixed lengths and languages stay readable: full first pages "
            + "with a next page, no overflow and no text cut off, on a phone, a laptop, a wide screen and at a zoom of 200%, in "
            + "English and in Korean; nothing hides the focus on the page of a milestone with as many rows")
    void listsOfAProjectOfRealisticSizeStayReadable() throws Exception {
        Seeded project = seedProjectOfRealisticSize();
        String base = "http://127.0.0.1:" + port;
        String query = "?project=" + project.project();
        String milestone = "/milestones/workspace" + query + "&kind=test_case&milestoneId="
                + encode(seeds.milestoneId(project, "2026.12"));
        Viewport wide = new Viewport("1920x930", 1920, 930, false);
        Viewport zoomed = new Viewport("640x400 (200% zoom)", 640, 400, false);
        List<Executable> lists = new ArrayList<>(sideBySide(() -> chrome.get().page(1440, 900), base,
                Stream.of(PHONE, LAPTOP, wide, zoomed).<ThrowingConsumer<DevToolsBrowser>>map(
                        viewport -> page -> auditFullLists(page, base, query, milestone, viewport)).toList()));
        lists.addAll(sideBySide(this::koreanPage, base,
                Stream.of(PHONE, LAPTOP, wide, zoomed).<ThrowingConsumer<DevToolsBrowser>>map(viewport -> page -> {
                    auditFullLists(page, base, query, milestone, viewport);
                    assertThat(page.evaluate("document.documentElement.lang").asString()).as("the language").isEqualTo("ko");
                }).toList()));
        assertAll("lists of a full project", lists);
    }

    /** The numbers of the rows that take more than one line, and the times (a date and a time of day) that take more than two. */
    private static final String LINES_OF_IDS_AND_TIMES_SCRIPT = """
            (() => {
              const lines = (element) => {
                const range = document.createRange();
                range.selectNodeContents(element);
                return new Set([...range.getClientRects()].map((rect) => Math.round(rect.top))).size;
              };
              const shown = (selector) =>
                [...document.querySelectorAll(selector)].filter((element) => element.getClientRects().length > 0);
              const ids = shown(".tabulator-row .cell-id a");
              const times = shown(".tabulator-row time[datetime]");
              return { ids: ids.length,
                broken: [...ids.filter((id) => lines(id) > 1), ...times.filter((time) => lines(time) > 2)]
                  .map((element) => element.textContent.trim()) };
            })()""";

    private static void auditFullLists(DevToolsBrowser browser, String base, String query, String milestone, Viewport vp) {
        List<String> failures = new ArrayList<>();
        browser.setViewport(vp.width(), vp.height(), vp.mobile());
        for (String list : List.of("/issues", "/specs", "/tasks", "/history", "/tests")) {
            browser.open(base + list + query);
            String label = list + " @ " + vp.name();
            JsonNode size = browser.evaluate("""
                    ({ rows: Math.max(document.querySelectorAll(".table-wrap tbody tr").length,
                         document.querySelectorAll(".table-wrap .tabulator-table > .tabulator-row").length),
                       next: Boolean(document.querySelector('.pager a[rel="next"]')) })""");
            assertThat(size.path("rows").asInt()).as("%s: rows of the first page", label)
                    .isGreaterThanOrEqualTo(Paging.DEFAULT_LIMIT);
            assertThat(size.path("next").asBoolean()).as("%s: a next page", label).isTrue();
            if (!"/history".equals(list) && vp.width() >= LAPTOP.width()) {
                List<Integer> widths = new ArrayList<>();
                browser.evaluate("[...document.querySelectorAll('.tabulator-col')].map((col) => col.offsetWidth)")
                        .forEach(width -> widths.add(width.asInt()));
                // the number comes first and the title after it
                assertThat(widths.get(1)).as("%s: the title is the widest column of %s", label, widths)
                        .isGreaterThan(Collections.max(widths.subList(2, widths.size()))).isGreaterThan(widths.getFirst());
                JsonNode lines = browser.evaluate(LINES_OF_IDS_AND_TIMES_SCRIPT);
                assertThat(lines.path("ids").asInt()).as("%s: numbers in the rows", label).isPositive();
                for (JsonNode broken : lines.path("broken")) {
                    failures.add(label + ": a number on two lines or a time on more than two: " + broken.asString());
                }
            }
            for (JsonNode problem : browser.evaluate(AUDIT_SCRIPT.formatted(vp.mobile(), false, false))) {
                failures.add(label + ": " + problem.asString());
            }
        }
        for (String page : List.of("/", "/deliverables", "/verifications", "/adrs", "/milestones", "/grants", "/oauth")) {
            browser.open(base + page + query);
            for (JsonNode problem : browser.evaluate(AUDIT_SCRIPT.formatted(vp.mobile(), false, "/".equals(page)))) {
                failures.add(page + " @ " + vp.name() + ": " + problem.asString());
            }
        }
        // the page of a milestone: on a tablet, too, whose window has room for the table but not for the longest word of a title
        for (Viewport size : vp.equals(LAPTOP) ? List.of(TABLET, vp) : List.of(vp)) {
            browser.open(base + milestone, size.width(), size.height(), size.mobile());
            for (JsonNode problem : browser.evaluate(AUDIT_SCRIPT.formatted(size.mobile(), false, false))) {
                failures.add("the page of a milestone @ " + size.name() + ": " + problem.asString());
            }
            for (JsonNode kind : browser.evaluate("""
                    [...document.querySelectorAll(".milestone-table .cell-kind > span:last-child")]
                      .filter((kind) => kind.getClientRects().length > 1).map((kind) => kind.textContent)""")) {
                failures.add("the page of a milestone @ " + size.name() + ": a kind of one word on two lines: " + kind.asString());
            }
        }
        assertThat(failures).as("layout of the lists of a full project").isEmpty();
        assertThat(browser.evaluate("document.querySelectorAll('.milestone-table tbody tr').length").asInt())
                .as("rows of the milestone, enough to scroll").isGreaterThan(20);
        verifyFocusStaysInSight(browser, "the page of a milestone @ " + vp.name());
        assertThat(browser.runtimeExceptions()).as("runtime exceptions").isEmpty();
        assertThat(browser.consoleErrors()).as("console errors").isEmpty();
    }

    /** A name as long as the names of releases get, one word of it longer than a column of a phone. */
    private static final String LONG_MILESTONE = "2026.12 확장 승인 검증 관문 파이프라인 "
            + "release-candidate-verification-and-publication-pipeline";

    /** A project with more records of each kind than a page holds, whose titles have the lengths and languages of real ones. */
    private Seeded seedProjectOfRealisticSize() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "verification_record", "adr_create"),
                null, null), TestOwners.OWNER);
        List<String> titles = List.of("Fix login", "검수 반려된 작업의 완료 조건을 다시 확인하고 산출물과 검증 기록을 연결한다",
                "The nightly import stops after the first unreadable row and leaves the remaining rows of the file without a "
                        + "result, so the person who started it cannot tell which ones to send again",
                "org.example.ledger.application.write.ConcurrentTransitionServiceIntegrationTest#keepsTheFirstFailure",
                "릴리스 노트 링크 오류", "Rename the export column");
        seeds.milestone(project, "2026.12");
        seeds.milestone(project, LONG_MILESTONE);
        List<BatchOpInput> records = new ArrayList<>();
        for (int number = 1; number <= Paging.DEFAULT_LIMIT + 1; number++) {
            String title = titles.get(number % titles.size()) + " " + number;
            records.add(Seeds.newIssue(project, title));
            records.add(Seeds.newSpec(project, title));
            records.add(Seeds.newTask(project, title));
            records.add(Seeds.newTestCase(project, "UNIT", title, "2026.12"));
        }
        seeds.saveAll(records);
        String issue = seeds.issue(project, titles.get(1));
        String unbroken = titles.get(3);
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue", issue,
                "code_change", "b".repeat(40), Seeds.REASON, "https://example.org/commits/2", titles.get(2), "https://example.org/ci/2",
                "passed", null, false, seeds.archivedAttachment()));
        verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(), project.project(),
                List.of(new TargetInput("issue", issue)), titles.get(2),
                List.of(new ItemInput(titles.get(1), unbroken, unbroken, unbroken, "PASS")), "PASS", Seeds.REASON, null,
                titles.get(1), null));
        adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(), unbroken, titles.get(1),
                titles.get(1), titles.get(1), titles.get(1), Seeds.AUTHOR, null, "ACCEPTED", null, null, null, Seeds.REASON));
        return project;
    }

    private static void signInAsOwner(DevToolsBrowser browser, String base) {
        browser.setViewport(1440, 900, false);
        browser.open(base + "/login");
        browser.submit("""
                (() => {
                  const field = document.getElementById("token");
                  field.value = %s;
                  field.form.requestSubmit();
                  return true;
                })()""".formatted(quoted(AdminTestSettings.TOKEN)));
        assertThat(browser.evaluate("location.pathname").asString()).as("signed in").isNotEqualTo("/login");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9776")
    @Test
    @DisplayName("the owner writes a test case, copies its number, links and unlinks a specification, finds the case among those "
            + "without a test until a test carries its number, and makes the numbers of a project required")
    void aCaseGetsItsNumberItsSpecificationAndItsTest() throws Exception {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync"), null, null), TestOwners.OWNER);
        String spec = seeds.spec(project, "Amounts are stored as they were typed");
        String base = "http://127.0.0.1:" + port;
        String withoutTest = base + "/tests?project=" + project.project() + "&withoutTest=true";

        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signInAsOwner(browser, base);
            browser.open(base + "/tests/new?project=" + project.project());
            waitForPage(browser, () -> browser.evaluate("""
                    (() => {
                      const form = document.getElementById("case-title").form;
                      form.elements.kind.value = "UNIT";
                      form.elements.title.value = "An amount is stored";
                      form.elements.purpose.value = "A typed amount must not change.";
                      form.elements.inputs.value = "amount = 10";
                      form.requestSubmit();
                    })()"""));
            String number = browser.evaluate("document.querySelector('.breadcrumb .code').textContent.trim()").asString();
            assertThat(number).startsWith(project.code() + "-TC-UNIT-");
            assertThat(browser.evaluate("document.getElementById('main').textContent.includes('amount = 10')").asBoolean())
                    .isTrue();

            browser.evaluate("navigator.clipboard.writeText = (text) => { window.copiedText = text; return Promise.resolve(); }");
            clickOn(browser, ".page-header-actions [data-copy]");
            assertThat(browser.evaluate("window.copiedText").asString()).as("the copied number").isEqualTo(number);

            String linked = "[...document.querySelectorAll('main .version-links a')].map((a) => a.textContent.trim()).join()";
            clickOn(browser, "#case-specs-tab");
            browser.evaluate("document.getElementById('link-spec').value = " + quoted(spec));
            waitForPage(browser, () -> clickOn(browser, "form:has(#link-spec) button[type=submit]"));
            assertThat(browser.evaluate(linked).asString()).isEqualTo(spec + " - Amounts are stored as they were typed");
            waitForPage(browser, () -> clickOn(browser, "form:has(input[name=specId][type=hidden]) button[type=submit]"));
            assertThat(browser.evaluate(linked).asString()).as("the specification is unlinked").isEmpty();

            browser.open(base + "/tests?project=" + project.project());
            waitForPage(browser, () -> browser.evaluate("""
                    (() => {
                      const box = document.getElementById("withoutTest");
                      box.checked = true;
                      box.form.requestSubmit();
                    })()"""));
            String listed = "document.getElementById('main').textContent.includes(" + quoted(number) + ")";
            assertThat(browser.evaluate(listed).asBoolean()).as("listed as a case without a test").isTrue();
            seeds.syncSuite(project, "backend", new TestInput("org.example.AmountTest#isStored", "UNIT", List.of(number),
                    "junit", "src/test/java/org/example/AmountTest.java", false));
            browser.open(withoutTest);
            assertThat(browser.evaluate(listed).asBoolean()).as("a test carries the number now").isFalse();
            browser.open(base + "/tests/" + encode(number));
            assertThat(browser.evaluate("document.getElementById('case-test').textContent").asString())
                    .contains("org.example.AmountTest#isStored", "backend", "src/test/java/org/example/AmountTest.java");

            browser.open(base + "/projects");
            clickOn(browser, "[data-modal-open='modal-project-edit'][data-project='" + project.project() + "']");
            JsonNode setting = browser.evaluate("""
                    (() => {
                      const dialog = document.getElementById("modal-project-edit");
                      const required = dialog.querySelector("[data-attr-name='test_case_id_required']");
                      const cases = dialog.querySelector("[data-attr-name='test_cases'] select");
                      const choose = (value) => {
                        cases.value = value;
                        cases.dispatchEvent(new Event("change", { bubbles: true }));
                        return required.checkVisibility();
                      };
                      return { withCases: required.checkVisibility(), withoutCases: choose("N"), again: choose("Y") };
                    })()""");
            assertThat(setting.path("withCases").asBoolean()).as("shown for a project with test cases").isTrue();
            assertThat(setting.path("withoutCases").asBoolean()).as("hidden without test cases").isFalse();
            assertThat(setting.path("again").asBoolean()).isTrue();
            waitForPage(browser, () -> browser.evaluate("""
                    (() => {
                      const select = document.querySelector("#modal-project-edit [data-attr-name='test_case_id_required'] select");
                      select.value = "Y";
                      select.form.requestSubmit();
                    })()"""));
        }
        assertThat(attributes.of(project.project()).testCaseIdRequired()).as("the setting is saved").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9777")
    @Test
    @DisplayName("Korean (ko-KR) locale renders key screens without overflow, touch/font issues, or contrast failures")
    void koreanLocaleRendersWithoutOverflowOrContrastDefects() throws Exception {
        SeededData data = allScreens();
        String base = "http://127.0.0.1:" + port;

        try (DevToolsBrowser koBrowser = koreanPage()) {
            koBrowser.setViewport(1440, 900, false);
            koBrowser.open(base + "/login");
            assertThat(koBrowser.evaluate("document.documentElement.lang").asString()).as("ko-KR login lang").isEqualTo("ko");
            koBrowser.submit("""
                    (() => {
                      const field = document.getElementById("token");
                      field.value = %s;
                      field.form.requestSubmit();
                      return true;
                    })()""".formatted(quoted(AdminTestSettings.TOKEN)));
            List<String> layoutFailures = new ArrayList<>();
            List<String> contrastFailures = new ArrayList<>();
            List<String> koScreens = List.of(
                    "/?project=" + data.project().project(),
                    "/issues?project=" + data.project().project(),
                    "/issues/" + encode(data.issueId()),
                    "/tests?project=" + data.project().project(),
                    "/milestones/workspace?project=" + data.project().project() + "&milestoneId=" + encode(data.milestoneId()),
                    "/projects",
                    "/oauth",
                    "/history?project=" + data.project().project(),
                    "/driver",
                    "/passkeys");
            for (String path : koScreens) {
                boolean isDetail = path.startsWith("/issues/") && !path.contains("?");
                boolean isOverview = path.startsWith("/?");
                for (Viewport vp : List.of(new Viewport("390x844", 390, 844, true),
                        new Viewport("1280x800", 1280, 800, false))) {
                    koBrowser.open(base + path, vp.width(), vp.height(), vp.mobile());
                    assertThat(koBrowser.evaluate("document.documentElement.lang").asString())
                            .as("ko lang on %s", path).isEqualTo("ko");
                    for (JsonNode problem : koBrowser.evaluate(AUDIT_SCRIPT.formatted(vp.mobile(), isDetail, isOverview))) {
                        layoutFailures.add(path + " @ " + vp.name() + " (ko): " + problem.asString());
                    }
                }
                auditContrastThemes(koBrowser, path, contrastFailures);
            }
            assertThat(layoutFailures).as("ko-KR layout/touch/alignment failures").isEmpty();
            assertThat(contrastFailures).as("ko-KR light/dark contrast failures").isEmpty();
            assertThat(koBrowser.cspViolations()).as("ko-KR CSP violations").isEmpty();
            assertThat(koBrowser.runtimeExceptions()).as("ko-KR runtime exceptions").isEmpty();
        }
    }

    private void verifyTabulatorDefaultProjectAndInlineAttention(DevToolsBrowser browser, String base, SeededData data) {
        browser.setViewport(1440, 900, false);

        // 12a. Verify the shared isSafeInternalHref rejects unsafe URLs and accepts internal paths
        browser.open(base + "/projects");
        JsonNode hrefCheck = browser.evaluate("""
                (async () => {
                  const { isSafeInternalHref } = await import("/js/admin/dom.js");
                  return {
                    backslashHost: isSafeInternalHref("/\\\\evil.com"),
                    controlCharTab: isSafeInternalHref("/\\t/evil.com"),
                    protocolRelative: isSafeInternalHref("//evil.com"),
                    javascriptScheme: isSafeInternalHref("javascript:alert(1)"),
                    externalOrigin: isSafeInternalHref("https://evil.com/issues"),
                    validIssuePath: isSafeInternalHref("/issues/P-I-0001")
                  };
                })()""");
        assertThat(hrefCheck.get("backslashHost").asBoolean()).as("reject /\\evil.com").isFalse();
        assertThat(hrefCheck.get("controlCharTab").asBoolean()).as("reject /\\t/evil.com").isFalse();
        assertThat(hrefCheck.get("protocolRelative").asBoolean()).as("reject //evil.com").isFalse();
        assertThat(hrefCheck.get("javascriptScheme").asBoolean()).as("reject javascript: URL").isFalse();
        assertThat(hrefCheck.get("externalOrigin").asBoolean()).as("reject external origin").isFalse();
        assertThat(hrefCheck.get("validIssuePath").asBoolean()).as("accept internal path").isTrue();

        // 12b. /projects Tabulator mount, hidden-grid unhide redraw, and responsive collapse/re-show preserving CSRF forms
        JsonNode projCheck = browser.evaluate("""
                (() => {
                  const grid = document.querySelector(".table-wrap .veridger-grid.tabulator");
                  const cols = grid ? grid.querySelectorAll(".tabulator-col").length : 0;
                  const rows = grid ? grid.querySelectorAll(".tabulator-row").length : 0;
                  const quickRuleLink = Boolean(document.querySelector(".project-actions a[href*='/rules']"));
                  return { mounted: Boolean(grid), cols, rows, quickRuleLink };
                })()""");
        assertThat(projCheck.get("mounted").asBoolean()).as("Tabulator mounted on /projects").isTrue();
        assertThat(projCheck.get("cols").asInt()).isEqualTo(6);
        assertThat(projCheck.get("rows").asInt()).isPositive();
        assertThat(projCheck.get("quickRuleLink").asBoolean()).isTrue();

        // Filter /projects to 0 matches (hiding .table-wrap), then clear and verify Tabulator redraws non-zero widths
        JsonNode unhideCheck = browser.evaluate("""
                (async () => {
                  const search = document.getElementById("project-search");
                  const wrap = document.querySelector("[data-table-wrap='project-rows']");
                  const empty = document.getElementById("project-rows-empty");
                  const visibleColsOf = () => [...wrap.querySelectorAll(".tabulator-col")]
                      .filter((c) => getComputedStyle(c).display !== "none");
                  const visibleColsBefore = visibleColsOf().length;
                  search.value = "__no_matching_project_sentinel__";
                  search.dispatchEvent(new Event("input", { bubbles: true }));
                  await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
                  const hiddenWhileEmpty = Boolean(wrap.hidden);
                  const emptyNoticeShown = Boolean(empty && !empty.hidden);
                  search.value = "";
                  search.dispatchEvent(new Event("input", { bubbles: true }));
                  await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
                  const shownAfterClear = !wrap.hidden;
                  const rows = [...wrap.querySelectorAll(".tabulator-row")];
                  const visibleCols = visibleColsOf();
                  const allRowsWide = rows.length > 0 && rows.every((r) => r.getBoundingClientRect().width > 100);
                  const allColsWide = visibleCols.length > 0
                      && visibleCols.length === visibleColsBefore
                      && visibleCols.every((c) => c.getBoundingClientRect().width > 0);
                  return {
                    hiddenWhileEmpty,
                    emptyNoticeShown,
                    shownAfterClear,
                    rowCount: rows.length,
                    visibleColsBefore,
                    visibleColsAfter: visibleCols.length,
                    allRowsWide,
                    allColsWide
                  };
                })()""");
        assertThat(unhideCheck.get("hiddenWhileEmpty").asBoolean()).as("/projects wrap hidden on 0 matches").isTrue();
        assertThat(unhideCheck.get("emptyNoticeShown").asBoolean()).as("/projects empty state shown on 0 matches").isTrue();
        assertThat(unhideCheck.get("shownAfterClear").asBoolean()).as("/projects wrap unhidden on clear").isTrue();
        assertThat(unhideCheck.get("rowCount").asInt()).isPositive();
        assertThat(unhideCheck.get("allRowsWide").asBoolean()).as("redrawn rows have non-zero width").isTrue();
        assertThat(unhideCheck.get("allColsWide").asBoolean())
                .as("redrawn visible columns (%s -> %s) have non-zero width",
                        unhideCheck.get("visibleColsBefore"), unhideCheck.get("visibleColsAfter"))
                .isTrue();

        // Collapse columns at 390x844, verify live CSRF form survives inside .tabulator-responsive-collapse,
        // then re-show at 1440x900 and submit the preserved CSRF form to set default project
        browser.setViewport(390, 844, true);
        JsonNode collapseCheck = browser.evaluate("""
                ((projectId) => {
                  const collapseRows = document.querySelectorAll(".projects-table.veridger-grid .tabulator-responsive-collapse");
                  const forms = [...document.querySelectorAll(".projects-table.veridger-grid form[action='/projects/default']")];
                  const target = forms.find((f) => f.querySelector("input[name='id']")?.value === projectId);
                  const csrf = target ? (target.querySelector("input[name='_csrf']")?.value || "") : "";
                  return {
                    collapseCount: collapseRows.length,
                    formFound: Boolean(target),
                    inCollapse: Boolean(target && target.closest(".tabulator-responsive-collapse")),
                    hasCsrf: csrf.length > 0
                  };
                })(%s)""".formatted(quoted(data.project().project())));
        assertThat(collapseCheck.get("collapseCount").asInt()).as("responsive collapse rendered at 390px").isPositive();
        assertThat(collapseCheck.get("formFound").asBoolean()).as("default-project form survives collapse").isTrue();
        assertThat(collapseCheck.get("inCollapse").asBoolean()).as("collapsed default-project form inside collapse container").isTrue();
        assertThat(collapseCheck.get("hasCsrf").asBoolean()).as("CSRF token preserved in collapsed form").isTrue();

        browser.setViewport(1440, 900, false);
        JsonNode restoredFormCheck = browser.evaluate("""
                ((projectId) => {
                  const forms = [...document.querySelectorAll(".projects-table.veridger-grid form[action='/projects/default']")];
                  const target = forms.find((f) => f.querySelector("input[name='id']")?.value === projectId);
                  const csrf = target ? (target.querySelector("input[name='_csrf']")?.value || "") : "";
                  return {
                    formFound: Boolean(target),
                    inCell: Boolean(target && target.closest(".tabulator-cell")),
                    hasCsrf: csrf.length > 0
                  };
                })(%s)""".formatted(quoted(data.project().project())));
        assertThat(restoredFormCheck.get("formFound").asBoolean()).as("default-project form restored at 1440px").isTrue();
        assertThat(restoredFormCheck.get("inCell").asBoolean()).as("restored form re-attached to .tabulator-cell").isTrue();
        assertThat(restoredFormCheck.get("hasCsrf").asBoolean()).as("CSRF token preserved after re-show").isTrue();

        // Submit the restored default-project CSRF form (submitted via SPA navigation)
        browser.evaluate("""
                new Promise((resolve, reject) => {
                  const forms = [...document.querySelectorAll("form[action='/projects/default']")];
                  const target = forms.find((f) => f.querySelector("input[name='id']")?.value === %s);
                  if (!target) { reject(new Error("default project form not found")); return; }
                  document.addEventListener("veridger:page", () => {
                    (document.documentElement.dataset.vgGridsReady === "false"
                      ? new Promise((done) => document.addEventListener("veridger:grids-ready", done, { once: true }))
                      : Promise.resolve()).then(() => resolve(true));
                  }, { once: true });
                  target.requestSubmit();
                })""".formatted(quoted(data.project().project())));
        assertThat(browser.cspViolations()).as("/projects interactions CSP violations").isEmpty();

        // 12c. Open / without ?project= and verify default project auto-selected, non-card notice under heading,
        //      inline attention card drilldown matches clicked kind, reset link is <a href>, and error recovery works
        browser.open(base + "/");
        JsonNode overviewInit = browser.evaluate("""
                (() => {
                  const section = document.getElementById("attention");
                  const heading = section?.querySelector("h2");
                  const notice = section?.querySelector(".vg-attention-notice");
                  const noticeStyle = notice ? getComputedStyle(notice) : null;
                  const grid = document.querySelector("#attention-table-wrap .veridger-grid.tabulator");
                  const select = document.getElementById("project");
                  const resetEl = document.getElementById("attention-filter-reset");
                  return {
                    selectedProject: select ? select.value : "",
                    gridMounted: Boolean(grid),
                    initialRows: grid ? grid.querySelectorAll(".tabulator-row").length : 0,
                    noticeExists: Boolean(notice),
                    noticeBelowHeading: Boolean(heading && notice
                        && notice.getBoundingClientRect().top >= heading.getBoundingClientRect().bottom - 2),
                    noticeBorderTop: noticeStyle ? noticeStyle.borderTopWidth : "",
                    noticeBg: noticeStyle ? noticeStyle.backgroundColor : "",
                    chipCount: section ? section.querySelectorAll("[data-attention-chip]").length : 0,
                    resetTagName: resetEl ? resetEl.tagName : "",
                    resetHref: resetEl ? (resetEl.getAttribute("href") || "") : ""
                  };
                })()""");
        assertThat(overviewInit.get("selectedProject").asString()).isEqualTo(data.project().project());
        assertThat(overviewInit.get("gridMounted").asBoolean()).isTrue();
        assertThat(overviewInit.get("initialRows").asInt()).isPositive();
        assertThat(overviewInit.get("noticeExists").asBoolean()).isTrue();
        assertThat(overviewInit.get("noticeBelowHeading").asBoolean()).isTrue();
        assertThat(overviewInit.get("noticeBorderTop").asString()).isEqualTo("0px");
        assertThat(overviewInit.get("chipCount").asInt()).isPositive();
        assertThat(overviewInit.get("resetTagName").asString()).as("#attention-filter-reset is a no-JS <a> link").isEqualTo("A");
        assertThat(overviewInit.get("resetHref").asString()).contains("#attention");

        // Click attention cards inline and verify every returned row's Kind column matches the clicked category
        JsonNode inlineResult = browser.evaluate("""
                (async () => {
                  const chips = [...document.querySelectorAll("[data-attention-chip]")];
                  const chip = chips[0];
                  const kind = chip.dataset.attentionKind;
                  const chipLabel = (chip.querySelector("span")?.textContent || "").trim();
                  const beforePath = location.pathname;
                  chip.click();
                  for (let i = 0; i < 60; i++) {
                    await new Promise((r) => setTimeout(r, 50));
                    if (chip.getAttribute("aria-current") === "true"
                        && !document.getElementById("attention-table-wrap").hasAttribute("aria-busy")) break;
                  }
                  const toolbar = document.getElementById("attention-filter-toolbar");
                  const afterPath = location.pathname;
                  const afterSearch = location.search;
                  const currentAttr = chip.getAttribute("aria-current");
                  const rowKinds = [...document.querySelectorAll("#attention-table-wrap .tabulator-row")]
                      .map((r) => (r.querySelector(".tabulator-cell[tabulator-field='c1']")?.textContent || "").trim());
                  const toolbarLabel = (document.getElementById("attention-filter-label")?.textContent || "").trim();
                  const toolbarVisible = Boolean(toolbar && !toolbar.hidden);
                  const openListHref = document.getElementById("attention-filter-open-list")?.getAttribute("href") || "";

                  let secondChipChecked = false;
                  let secondKindMatch = true;
                  if (chips.length >= 2) {
                    const chip2 = chips[1];
                    const chip2Label = (chip2.querySelector("span")?.textContent || "").trim();
                    chip2.click();
                    for (let i = 0; i < 60; i++) {
                      await new Promise((r) => setTimeout(r, 50));
                      if (chip2.getAttribute("aria-current") === "true"
                          && !document.getElementById("attention-table-wrap").hasAttribute("aria-busy")) break;
                    }
                    const rowKinds2 = [...document.querySelectorAll("#attention-table-wrap .tabulator-row")]
                        .map((r) => (r.querySelector(".tabulator-cell[tabulator-field='c1']")?.textContent || "").trim());
                    secondChipChecked = rowKinds2.length > 0;
                    secondKindMatch = rowKinds2.every((k) => k === chip2Label);
                  }

                  // Click reset link to restore combined top-25 queue inline
                  document.getElementById("attention-filter-reset").click();
                  for (let i = 0; i < 60; i++) {
                    await new Promise((r) => setTimeout(r, 50));
                    if (toolbar.hidden
                        && !document.getElementById("attention-table-wrap").hasAttribute("aria-busy")) break;
                  }
                  return {
                    kind,
                    chipLabel,
                    toolbarLabel,
                    beforePath,
                    afterPath,
                    afterSearch,
                    currentAttr,
                    rowKinds,
                    allRowsMatchKind: rowKinds.length > 0 && rowKinds.every((k) => k === chipLabel),
                    secondChipChecked,
                    secondKindMatch,
                    toolbarVisible,
                    openListHref,
                    resetToolbarHidden: Boolean(toolbar && toolbar.hidden),
                    restoredRows: document.querySelectorAll("#attention-table-wrap .tabulator-row").length
                  };
                })()""");
        assertThat(inlineResult.get("beforePath").asString()).isEqualTo("/");
        assertThat(inlineResult.get("afterPath").asString()).isEqualTo("/");
        assertThat(inlineResult.get("afterSearch").asString()).contains("attentionKind=" + inlineResult.get("kind").asString());
        assertThat(inlineResult.get("currentAttr").asString()).isEqualTo("true");
        assertThat(inlineResult.get("toolbarLabel").asString()).isEqualTo(inlineResult.get("chipLabel").asString());
        assertThat(inlineResult.get("allRowsMatchKind").asBoolean())
                .as("returned drilldown rows match clicked category %s (actual=%s)",
                        inlineResult.get("chipLabel"), inlineResult.get("rowKinds"))
                .isTrue();
        assertThat(inlineResult.get("secondChipChecked").asBoolean()).as("a second category with rows was clicked").isTrue();
        assertThat(inlineResult.get("secondKindMatch").asBoolean())
                .as("second clicked category returns matching rows").isTrue();
        assertThat(inlineResult.get("toolbarVisible").asBoolean()).isTrue();
        assertThat(inlineResult.get("openListHref").asString()).contains("project=" + data.project().project());
        assertThat(inlineResult.get("resetToolbarHidden").asBoolean()).isTrue();
        assertThat(inlineResult.get("restoredRows").asInt()).isPositive();

        // Verify error recovery on overview attention drilldown (simulated HTTP 500 -> alert shown -> next click recovers)
        assertThat(browser.consoleErrors()).as("no console errors before drilldown error-recovery probe").isEmpty();
        JsonNode recoveryResult = browser.evaluate("""
                (async () => {
                  const section = document.getElementById("attention");
                  const wrap = document.getElementById("attention-table-wrap");
                  const chip = section.querySelector("[data-attention-chip]");
                  const origFetch = window.fetch;
                  window.fetch = () => Promise.resolve(new Response("", { status: 500 }));
                  try {
                    chip.click();
                    for (let i = 0; i < 60; i++) {
                      await new Promise((r) => setTimeout(r, 50));
                      if (section.querySelector("[data-attention-error]") && !wrap.hasAttribute("aria-busy")) break;
                    }
                  } finally {
                    window.fetch = origFetch;
                  }
                  const errorShown = Boolean(section.querySelector("[data-attention-error]"));
                  const busyClearedAfterError = !wrap.hasAttribute("aria-busy");
                  chip.click();
                  for (let i = 0; i < 60; i++) {
                    await new Promise((r) => setTimeout(r, 50));
                    if (!section.querySelector("[data-attention-error]")
                        && chip.getAttribute("aria-current") === "true"
                        && !wrap.hasAttribute("aria-busy")) break;
                  }
                  return {
                    errorShown,
                    busyClearedAfterError,
                    errorClearedOnRecovery: !section.querySelector("[data-attention-error]"),
                    recoveredSelected: chip.getAttribute("aria-current") === "true",
                    recoveredRows: wrap.querySelectorAll(".tabulator-row").length
                  };
                })()""");
        assertThat(recoveryResult.get("errorShown").asBoolean()).as("attention error banner shown on HTTP 500").isTrue();
        assertThat(recoveryResult.get("busyClearedAfterError").asBoolean()).as("aria-busy cleared on error").isTrue();
        assertThat(recoveryResult.get("errorClearedOnRecovery").asBoolean()).as("error banner cleared on recovery").isTrue();
        assertThat(recoveryResult.get("recoveredSelected").asBoolean()).as("chip selected after recovery").isTrue();
        assertThat(recoveryResult.get("recoveredRows").asInt()).isPositive();
        assertThat(browser.cspViolations()).as("drilldown recovery CSP violations").isEmpty();
        assertThat(browser.runtimeExceptions()).as("drilldown recovery runtime exceptions").isEmpty();
        browser.clearObservedErrors();

        // 12d. Explicit ?project=* shows all projects
        browser.open(base + "/?project=*");
        assertThat(browser.evaluate("document.getElementById('project')?.value || ''").asString()).isEqualTo("*");

        // 12e. Tabulator actual sort row order, keyboard Enter/Space sorting (tabindex=0), column resize, and column move on /issues
        browser.open(base + "/issues?project=" + data.project().project());
        JsonNode gridInteract = browser.evaluate("""
                (async () => {
                  const grid = document.querySelector(".veridger-grid.tabulator");
                  const col = grid ? grid.querySelector(".tabulator-col[tabulator-field='c0']") : null;
                  if (!grid || !col) return { found: false };
                  const readOrder = () => [...grid.querySelectorAll(".tabulator-row")]
                      .map((r) => (r.querySelector(".tabulator-cell[tabulator-field='c0']")?.textContent || "").trim());
                  const tabindex = col.getAttribute("tabindex") || "";

                  // 1. Click header to sort ascending and verify actual row order
                  col.click();
                  await new Promise((r) => requestAnimationFrame(r));
                  const clickSort = col.getAttribute("aria-sort") || "";
                  const afterClickOrder = readOrder();

                  // 2. Keyboard Enter on focused header reverses sort order
                  col.focus();
                  col.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
                  await new Promise((r) => requestAnimationFrame(r));
                  const enterSort = col.getAttribute("aria-sort") || "";
                  const afterEnterOrder = readOrder();

                  // 3. Keyboard Space toggles back to ascending order
                  col.dispatchEvent(new KeyboardEvent("keydown", { key: " ", bubbles: true, cancelable: true }));
                  await new Promise((r) => requestAnimationFrame(r));
                  const spaceSort = col.getAttribute("aria-sort") || "";
                  const afterSpaceOrder = readOrder();

                  // 4. Column resize via Tabulator sibling resize handle mouse drag
                  const resizeHandle = col.nextElementSibling
                      && col.nextElementSibling.classList.contains("tabulator-col-resize-handle")
                      ? col.nextElementSibling : null;
                  const colRectBefore = col.getBoundingClientRect();
                  const widthBefore = Math.round(colRectBefore.width);
                  let handleAligned = false;
                  let widthAfter = widthBefore;
                  if (resizeHandle) {
                    const hr = resizeHandle.getBoundingClientRect();
                    handleAligned = hr.width > 0 && Math.abs(Math.round(hr.right - colRectBefore.right)) <= 2;
                    const startX = Math.round(hr.left + hr.width / 2);
                    const startY = Math.round(hr.top + hr.height / 2);
                    resizeHandle.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientX: startX, clientY: startY, button: 0 }));
                    document.body.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, cancelable: true, clientX: startX + 36, clientY: startY, buttons: 1 }));
                    document.body.dispatchEvent(new MouseEvent("mouseup", { bubbles: true, cancelable: true, clientX: startX + 36, clientY: startY, button: 0 }));
                    await new Promise((r) => requestAnimationFrame(r));
                    widthAfter = Math.round(col.getBoundingClientRect().width);
                  }
                  const wrap = grid.closest(".table-wrap");
                  const scrollAfterResize = wrap ? wrap.scrollWidth - wrap.clientWidth : 0;

                  // 5. Column move (movableColumns) updates rendered column header order
                  const readFields = () => [...grid.querySelectorAll(".tabulator-col")]
                      .filter((c) => getComputedStyle(c).display !== "none")
                      .map((c) => c.getAttribute("tabulator-field") || "");
                  const fieldsBeforeMove = readFields();
                  const tableInstance = window.Tabulator.findTable(grid)?.[0];
                  const movableEnabled = Boolean(tableInstance && tableInstance.options && tableInstance.options.movableColumns);
                  const resizableFitEnabled = Boolean(tableInstance && tableInstance.options && tableInstance.options.resizableColumnFit);
                  if (tableInstance && fieldsBeforeMove.length >= 2) {
                    tableInstance.moveColumn(fieldsBeforeMove[0], fieldsBeforeMove[1], true);
                    await new Promise((r) => requestAnimationFrame(r));
                  }
                  const fieldsAfterMove = readFields();

                  return {
                    found: true,
                    tabindex,
                    clickSort,
                    afterClickOrder,
                    enterSort,
                    afterEnterOrder,
                    spaceSort,
                    afterSpaceOrder,
                    hasResizeHandle: Boolean(resizeHandle),
                    handleAligned,
                    widthBefore,
                    widthAfter,
                    scrollAfterResize,
                    movableEnabled,
                    resizableFitEnabled,
                    fieldsBeforeMove,
                    fieldsAfterMove
                  };
                })()""");
        assertThat(gridInteract.get("found").asBoolean()).isTrue();
        assertThat(gridInteract.get("tabindex").asString()).as("sortable header is keyboard focusable").isEqualTo("0");
        assertThat(gridInteract.get("clickSort").asString()).isEqualTo("ascending");
        assertThat(gridInteract.get("enterSort").asString()).isEqualTo("descending");
        assertThat(gridInteract.get("spaceSort").asString()).isEqualTo("ascending");
        List<String> ascRows = new ArrayList<>();
        gridInteract.get("afterClickOrder").forEach(n -> ascRows.add(n.asString()));
        List<String> descRows = new ArrayList<>();
        gridInteract.get("afterEnterOrder").forEach(n -> descRows.add(n.asString()));
        List<String> spaceRows = new ArrayList<>();
        gridInteract.get("afterSpaceOrder").forEach(n -> spaceRows.add(n.asString()));
        assertThat(ascRows.size()).as("at least 2 issues for sort order proof").isGreaterThanOrEqualTo(2);
        assertThat(ascRows.getFirst()).as("ascending order puts Alpha before Zeta")
                .isLessThan(ascRows.getLast());
        assertThat(descRows).as("Enter key reverses rendered row order").containsExactlyElementsOf(ascRows.reversed());
        assertThat(spaceRows).as("Space key restores ascending row order").containsExactlyElementsOf(ascRows);
        assertThat(gridInteract.get("movableEnabled").asBoolean()).as("movableColumns enabled").isTrue();
        assertThat(gridInteract.get("resizableFitEnabled").asBoolean()).as("resizableColumnFit enabled").isTrue();
        assertThat(gridInteract.get("hasResizeHandle").asBoolean()).as("column resize handle rendered").isTrue();
        assertThat(gridInteract.get("handleAligned").asBoolean()).as("column resize handle positioned at column edge").isTrue();
        assertThat(gridInteract.get("widthAfter").asInt()).as("dragging resize handle widens column")
                .isGreaterThan(gridInteract.get("widthBefore").asInt());
        assertThat(gridInteract.get("scrollAfterResize").asInt()).as("resizableColumnFit prevents horizontal scroll")
                .isLessThanOrEqualTo(1);
        assertThat(gridInteract.get("fieldsAfterMove").toString())
                .as("column move reorders header fields")
                .isNotEqualTo(gridInteract.get("fieldsBeforeMove").toString());
        assertThat(browser.cspViolations()).as("/issues Tabulator interactions CSP violations").isEmpty();

    }

    /**
     * Takes the default from the project again (submitted via SPA navigation), so that the other steps and tests start without a
     * default project; answers whether the page offered it.
     */
    private static boolean unsetDefaultProject(DevToolsBrowser browser, String base, String project) {
        browser.setViewport(1440, 900, false);
        browser.open(base + "/projects");
        return browser.evaluate("""
                new Promise((resolve) => {
                  const forms = [...document.querySelectorAll("form[action='/projects/default']")];
                  const target = forms.find((f) => f.querySelector("input[name='id']")?.value === %s);
                  if (!target) { resolve(false); return; }
                  document.addEventListener("veridger:page", () => {
                    (document.documentElement.dataset.vgGridsReady === "false"
                      ? new Promise((done) => document.addEventListener("veridger:grids-ready", done, { once: true }))
                      : Promise.resolve()).then(() => resolve(true));
                  }, { once: true });
                  target.requestSubmit();
                })""".formatted(quoted(project))).asBoolean();
    }

    private void verifyCspViolationDetectorCatchesBlockedScript(DevToolsBrowser browser, String base) {
        browser.setViewport(1440, 900, false);
        browser.open(base + "/projects");
        assertThat(browser.cspViolations()).as("clean page has zero CSP violations before positive control").isEmpty();

        boolean executed = browser.evaluate("""
                (() => {
                  window.__cspProbeExecuted = false;
                  const script = document.createElement("script");
                  script.textContent = "window.__cspProbeExecuted = true;";
                  document.head.appendChild(script);
                  script.remove();
                  return Boolean(window.__cspProbeExecuted);
                })()""").asBoolean();
        assertThat(executed).as("strict CSP must block inline script execution").isFalse();

        List<String> violations = browser.cspViolations();
        assertThat(violations).as("CSP detector must capture blocked inline script violation").isNotEmpty();
        assertThat(String.join(" | ", violations)).containsIgnoringCase("script-src");

        browser.clearObservedErrors();
        assertThat(browser.cspViolations()).as("CSP violations cleared after positive control").isEmpty();
    }

    private void verifyDesktop720pAndGrantPresets(DevToolsBrowser browser, String base, SeededData data) {
        // 11a. Sidebar uses 15px/36px scrollable nav at 1280x720 and excludes /codes
        browser.setViewport(1280, 720, false);
        browser.open(base + "/projects");
        JsonNode projectsCheck = browser.evaluate("""
                (() => {
                  const sidebar = document.getElementById("sidebar");
                  const hasCodes = Boolean(sidebar && sidebar.querySelector('a[href="/codes"]'));
                  const navLink = sidebar ? sidebar.querySelector(".nav-list a") : null;
                  const navFontSize = navLink ? parseFloat(getComputedStyle(navLink).fontSize) : 0;
                  const navHeight = navLink ? navLink.getBoundingClientRect().height : 0;
                  const sidebarOverflowY = sidebar ? getComputedStyle(sidebar).overflowY : "";
                  const actions = document.querySelector(".projects-table .project-actions");
                  const rulesLink = actions ? actions.querySelector('a[href*="/rules"]') : null;
                  const actionRects = actions ? [...actions.children].map((c) => Math.round(c.getBoundingClientRect().top)) : [];
                  const allSameRow = actionRects.length >= 3 && Math.max(...actionRects) - Math.min(...actionRects) <= 4;
                  const addBtn = document.querySelector('[data-modal-open="modal-project-add"]');
                  addBtn.click();
                  const dlg = document.getElementById("modal-project-add");
                  const submit = dlg.querySelector('button[type="submit"]');
                  const sr = submit.getBoundingClientRect();
                  const submitVisible = sr.bottom <= window.innerHeight + 1 && sr.top >= 0;
                  dlg.querySelector('[data-modal-close]').click();
                  return { hasCodes, navFontSize, navHeight, sidebarOverflowY, hasRulesBtn: Boolean(rulesLink), allSameRow, submitVisible };
                })()
                """);
        assertThat(projectsCheck.get("hasCodes").asBoolean()).as("sidebar excludes /codes").isFalse();
        assertThat(projectsCheck.get("navFontSize").asDouble()).as("sidebar font >= 15px").isGreaterThanOrEqualTo(14.9);
        assertThat(projectsCheck.get("navHeight").asDouble()).as("sidebar item >= 36px").isGreaterThanOrEqualTo(35.5);
        assertThat(projectsCheck.get("sidebarOverflowY").asString()).as("sidebar scrollable").isEqualTo("auto");
        assertThat(projectsCheck.get("hasRulesBtn").asBoolean()).as("promoted Work rules button").isTrue();
        assertThat(projectsCheck.get("allSameRow").asBoolean()).as("project actions stay on one row").isTrue();
        assertThat(projectsCheck.get("submitVisible").asBoolean()).as("modal-project-add footer visible at 720p").isTrue();

        // 11b. Ultrawide 2560x1440 topbar inner aligns with main
        browser.setViewport(2560, 1440, false);
        browser.open(base + "/");
        JsonNode ultrawide = browser.evaluate("""
                (() => {
                  const inner = document.querySelector(".topbar-inner");
                  const main = document.querySelector("main");
                  const ir = inner.getBoundingClientRect();
                  const mr = main.getBoundingClientRect();
                  return { leftDiff: Math.abs(Math.round(ir.left - mr.left)), rightDiff: Math.abs(Math.round(ir.right - mr.right)) };
                })()
                """);
        assertThat(ultrawide.get("leftDiff").asInt()).as("topbar left aligns with main at 2560").isLessThanOrEqualTo(32);
        assertThat(ultrawide.get("rightDiff").asInt()).as("topbar right aligns with main at 2560").isLessThanOrEqualTo(32);

        // 11c. Custom Grant Presets interactive browser flow at 1280x720 (/grants + /oauth/authorize/consent)
        String presetName = "BrowserPreset-" + UUID.randomUUID().toString().substring(0, 6);
        var preset = grantPresets.create(
                new CreateCommand(presetName, "Browser test preset", List.of("read", "issue_create", "rule_publish"), 30),
                TestOwners.OWNER);
        try {
            browser.setViewport(1280, 720, false);
            browser.open(base + "/grants?session=" + encode(Seeds.AUTHOR));
            JsonNode grantsFlow = browser.evaluate("""
                    ((presetName) => {
                      // 1. Open Edit scopes modal, verify sticky footer visible at 720p, click custom preset
                      const editBtn = document.querySelector('[data-modal-open="modal-edit-scopes"]');
                      editBtn.click();
                      const editDlg = document.getElementById("modal-edit-scopes");
                      const editSubmitRect = editDlg.querySelector('button[type="submit"]').getBoundingClientRect();
                      const editFooterVisible = editSubmitRect.bottom <= window.innerHeight + 1;
                      const presetBtn = [...editDlg.querySelectorAll('[data-custom-preset-scopes]')]
                          .find((b) => b.dataset.customPresetName === presetName);
                      presetBtn.click();
                      const checked = [...editDlg.querySelectorAll('input[name="scopes"]:checked')].map((i) => i.value);
                      const expiryVal = document.getElementById("edit-scopes-expires").value;
                      const rulePublishWarnShown = !editDlg.querySelector('[data-rule-publish-warning]').hidden;
                      // 2. Click "Save current selection as preset" -> opens modal-preset-editor with same scopes
                      editDlg.querySelector('[data-save-as-preset]').click();
                      const editorDlg = document.getElementById("modal-preset-editor");
                      const editorOpen = editorDlg.open;
                      const editorChecked = [...editorDlg.querySelectorAll('input[name="scopes"]:checked')].map((i) => i.value);
                      const editorFooterVisible = editorDlg.querySelector('button[type="submit"]').getBoundingClientRect().bottom
                          <= window.innerHeight + 1;
                      editorDlg.querySelector('.modal-footer [data-modal-close]').click();
                      return { editFooterVisible, checked, expiryFilled: expiryVal.endsWith("Z"),
                               rulePublishWarnShown, editorOpen, editorChecked, editorFooterVisible };
                    })(%s)
                    """.formatted(quoted(presetName)));
            assertThat(grantsFlow.get("editFooterVisible").asBoolean()).as("modal-edit-scopes footer visible at 720p").isTrue();
            assertThat(grantsFlow.get("checked").toString()).contains("read", "issue_create", "rule_publish");
            assertThat(grantsFlow.get("expiryFilled").asBoolean()).as("preset defaultExpiryDays fills UTC expiry").isTrue();
            assertThat(grantsFlow.get("rulePublishWarnShown").asBoolean()).as("sensitive rule_publish warning activates").isTrue();
            assertThat(grantsFlow.get("editorOpen").asBoolean()).as("save-as-preset opens preset editor").isTrue();
            assertThat(grantsFlow.get("editorChecked").toString()).contains("read", "issue_create", "rule_publish");
            assertThat(grantsFlow.get("editorFooterVisible").asBoolean()).as("modal-preset-editor footer visible at 720p").isTrue();

            // 11d. OAuth consent page custom preset click updates checkboxes & warning
            browser.open(base + data.consentPath());
            JsonNode consentFlow = browser.evaluate("""
                    ((presetName) => {
                      const details = document.querySelector(".oauth-project-scopes");
                      details.open = true;
                      const btn = [...details.querySelectorAll('[data-custom-preset-scopes]')]
                          .find((b) => b.dataset.customPresetName === presetName);
                      btn.click();
                      const checked = [...details.querySelectorAll('input[name="projectScopes"]:checked')].map((i) => i.value);
                      const warnShown = !document.querySelector('[data-rule-publish-warning]').hidden;
                      return { count: checked.length, warnShown };
                    })(%s)
                    """.formatted(quoted(presetName)));
            assertThat(consentFlow.get("count").asInt()).isEqualTo(3);
            assertThat(consentFlow.get("warnShown").asBoolean()).isTrue();
        } finally {
            grantPresets.delete(new DeleteCommand(preset.id(), preset.version()), TestOwners.OWNER);
        }
    }

    private void verifyHistoryWideFontFitsAt1280(DevToolsBrowser browser, String base, String project) {
        browser.setViewport(1280, 800, false);
        browser.open(base + "/history?project=" + project);
        JsonNode result = browser.evaluate("""
                (async () => {
                  const root = document.documentElement;
                  const prev = root.style.getPropertyValue("--font-sans");
                  const wrap = document.querySelector(".table-wrap");
                  const grid = wrap ? wrap.querySelector(".veridger-grid.tabulator") : null;
                  const { redrawWrap } = await import("/js/admin/grid.js");
                  root.style.setProperty("--font-sans", '"DejaVu Sans", "Liberation Sans", Verdana, sans-serif');
                  void document.body.offsetWidth;
                  if (wrap) {
                    redrawWrap(wrap);
                  }
                  await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
                  const cols = grid ? [...grid.querySelectorAll(".tabulator-col")]
                    .filter((c) => getComputedStyle(c).display !== "none")
                    .map((c) => c.textContent.trim() + "=" + Math.round(c.getBoundingClientRect().width)) : [];
                  const clippedCells = [];
                  if (grid) {
                    const tokens = ".cell-id, code, .code, .fingerprint, kbd, samp, pre";
                    for (const cell of grid.querySelectorAll(".tabulator-cell")) {
                      if (getComputedStyle(cell).display === "none") continue;
                      const cr = cell.getBoundingClientRect();
                      if (cr.width <= 0 || cr.height <= 0) continue;
                      for (const child of cell.querySelectorAll("*")) {
                        if (child.closest(tokens)) continue;
                        const st = getComputedStyle(child);
                        if (st.display === "none" || st.visibility === "hidden" || st.position === "absolute") continue;
                        const r = child.getBoundingClientRect();
                        if (r.width <= 0 || r.height <= 0) continue;
                        if (r.right > cr.right + 1.5) {
                          clippedCells.push((child.textContent || "").trim().slice(0, 32)
                              + "(over=" + Math.round(r.right - cr.right) + ")");
                        }
                      }
                    }
                  }

                  // Verify [data-open-history-json] modal button exists and opens JSON diff modal after Tabulator promotion
                  const jsonBtn = grid ? grid.querySelector("[data-open-history-json]") : null;
                  let modalOpened = false;
                  let jsonHasContent = false;
                  if (jsonBtn) {
                    jsonBtn.click();
                    const dlg = document.getElementById("modal-history-json");
                    const pre = document.getElementById("history-json-pre");
                    modalOpened = Boolean(dlg && dlg.open);
                    jsonHasContent = Boolean(pre && pre.textContent.trim().length > 2);
                    const closeBtn = dlg ? dlg.querySelector("[data-modal-close]") : null;
                    if (closeBtn) { closeBtn.click(); }
                  }

                  const metrics = {
                    mounted: Boolean(grid),
                    colCount: cols.length,
                    clientWidth: wrap ? wrap.clientWidth : 0,
                    scrollWidth: wrap ? wrap.scrollWidth : 0,
                    cols,
                    clippedCells,
                    hasJsonBtn: Boolean(jsonBtn),
                    modalOpened,
                    jsonHasContent
                  };
                  if (prev) {
                    root.style.setProperty("--font-sans", prev);
                  } else {
                    root.style.removeProperty("--font-sans");
                  }
                  if (wrap) {
                    redrawWrap(wrap);
                  }
                  return metrics;
                })()""");
        assertThat(result.path("mounted").asBoolean()).as("Tabulator mounted on /history").isTrue();
        assertThat(result.path("colCount").asInt()).as("visible Tabulator columns on /history").isPositive();
        int clientWidth = result.path("clientWidth").asInt();
        int scrollWidth = result.path("scrollWidth").asInt();
        assertThat(scrollWidth)
                .as("/history @ 1280x800 with wide Linux font metrics must not scroll horizontally (cols=%s)",
                        result.path("cols"))
                .isLessThanOrEqualTo(clientWidth + 1);
        assertThat(result.path("clippedCells")).as("zero clipped Tabulator cells under wide font metrics").isEmpty();
        assertThat(result.path("hasJsonBtn").asBoolean()).as("[data-open-history-json] button rendered in promoted grid").isTrue();
        assertThat(result.path("modalOpened").asBoolean()).as("#modal-history-json opens on button click").isTrue();
        assertThat(result.path("jsonHasContent").asBoolean()).as("#modal-history-json displays formatted JSON payload").isTrue();
    }

    /** Checks the page at each viewport; it is asked for again when the device changes, as the server picks the shell for it. */
    private void auditPageAcrossViewports(DevToolsBrowser browser, String base, String path, boolean isDetail,
            boolean isOverview, List<String> failures) {
        for (int i = 0; i < VIEWPORTS.size(); i++) {
            Viewport vp = VIEWPORTS.get(i);
            if (i == 0 || vp.mobile() != VIEWPORTS.get(i - 1).mobile()) {
                browser.open(base + path, vp.width(), vp.height(), vp.mobile());
            } else {
                browser.setViewport(vp.width(), vp.height(), vp.mobile());
            }
            // a page whose parts are tabs or dialogs is checked once with each of them shown
            for (String view : viewsOf(browser)) {
                showView(browser, view);
                JsonNode problems = browser.evaluate(AUDIT_SCRIPT.formatted(vp.mobile(), isDetail, isOverview));
                for (JsonNode problem : problems) {
                    failures.add(path + " " + view + " @ " + vp.name() + ": " + problem.asString());
                }
            }
        }
    }

    /**
     * The buttons that show the parts of the page (its tabs and the dialogs of its cards); one empty name for a page without them,
     * which is checked as it is.
     */
    private static List<String> viewsOf(DevToolsBrowser browser) {
        List<String> views = new ArrayList<>();
        browser.evaluate("[...document.querySelectorAll('.section-tabs [role=tab], .card-button')].map((button) => button.id)")
                .forEach(id -> views.add(id.asString()));
        return views.isEmpty() ? List.of("") : views;
    }

    private static void showView(DevToolsBrowser browser, String view) {
        if (!view.isEmpty()) {
            browser.evaluate("""
                    (() => {
                      document.querySelectorAll("dialog[open]").forEach((dialog) => dialog.close());
                      document.getElementById(%s).click();
                    })()""".formatted(quoted(view)));
            browser.settle();
        }
    }

    private void verifyDrawerBoundary(DevToolsBrowser browser, String base, String project) {
        browser.setViewport(1199, 800, false);
        browser.open(base + "/?project=" + project);
        JsonNode at1199 = browser.evaluate("""
                (() => {
                  const toggle = document.getElementById("sidebar-open");
                  const sidebar = document.getElementById("sidebar");
                  const main = document.getElementById("main");
                  const toggleVisible = getComputedStyle(toggle).display !== "none";
                  toggle.focus();
                  toggle.click();
                  const opened = sidebar.dataset.open === "true";
                  const mainInert = Boolean(main.inert);
                  const locked = document.documentElement.hasAttribute("data-scroll-lock");
                  // IME Escape must be ignored
                  document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", isComposing: true, bubbles: true }));
                  const stillOpenAfterIme = sidebar.dataset.open === "true";
                  // Normal Escape closes and restores focus to toggle
                  document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
                  const closed = sidebar.dataset.open === "false";
                  const focusRestored = document.activeElement === toggle;
                  const unlocked = !document.documentElement.hasAttribute("data-scroll-lock");
                  return { toggleVisible, opened, mainInert, locked, stillOpenAfterIme, closed, focusRestored, unlocked };
                })()""");
        assertThat(at1199.path("toggleVisible").asBoolean()).as("1199px menu toggle visible").isTrue();
        assertThat(at1199.path("opened").asBoolean()).as("1199px drawer opens").isTrue();
        assertThat(at1199.path("mainInert").asBoolean()).as("1199px drawer sets main inert").isTrue();
        assertThat(at1199.path("locked").asBoolean()).as("1199px drawer locks background scroll").isTrue();
        assertThat(at1199.path("stillOpenAfterIme").asBoolean()).as("IME Escape ignored").isTrue();
        assertThat(at1199.path("closed").asBoolean()).as("Escape closes drawer").isTrue();
        assertThat(at1199.path("focusRestored").asBoolean()).as("focus restored to toggle").isTrue();
        assertThat(at1199.path("unlocked").asBoolean()).as("scroll lock cleared").isTrue();

        browser.setViewport(1200, 800, false);
        JsonNode at1200 = browser.evaluate("""
                (() => {
                  const toggle = document.getElementById("sidebar-open");
                  const sidebar = document.getElementById("sidebar");
                  const nav = sidebar.querySelector(".sidebar-nav");
                  const groupLabel = sidebar.querySelector(".nav-group-label");
                  const navList = sidebar.querySelector(".nav-list");
                  return {
                    toggleHidden: getComputedStyle(toggle).display === "none",
                    sidebarVisible: getComputedStyle(sidebar).visibility === "visible",
                    sidebarWidth: Math.round(sidebar.getBoundingClientRect().width),
                    navGroupGap: nav ? parseFloat(getComputedStyle(nav).rowGap) || 0 : 0,
                    groupLabelGap: groupLabel ? parseFloat(getComputedStyle(groupLabel).marginBottom) || 0 : 0,
                    navItemGap: navList ? parseFloat(getComputedStyle(navList).rowGap) || 0 : 0
                  };
                })()""");
        assertThat(at1200.path("toggleHidden").asBoolean()).as("1200px menu toggle hidden").isTrue();
        assertThat(at1200.path("sidebarVisible").asBoolean()).as("1200px fixed sidebar visible").isTrue();
        assertThat(at1200.path("sidebarWidth").asInt()).as("1200px fixed sidebar width").isEqualTo(248);
        assertThat(at1200.path("navGroupGap").asDouble()).as("sidebar nav group spacing").isGreaterThanOrEqualTo(14.0);
        assertThat(at1200.path("groupLabelGap").asDouble()).as("sidebar group label bottom spacing").isGreaterThanOrEqualTo(2.0);
        assertThat(at1200.path("navItemGap").asDouble()).as("sidebar sibling item spacing").isGreaterThanOrEqualTo(2.0);
    }

    private void verifyRenderedContrastLightAndDark(DevToolsBrowser browser, String base, SeededData data) {
        browser.setViewport(1280, 800, false);
        List<String> paths = List.of(
                "/?project=" + data.project().project(),
                "/issues?project=" + data.project().project(),
                "/issues/" + encode(data.issueId()),
                "/tests?project=" + data.project().project(),
                // the dialog of the tags of the project, open on the page of the tests
                "/tests?project=" + data.project().project() + "&manageTags=true",
                "/milestones/workspace?project=" + data.project().project() + "&milestoneId=" + encode(data.milestoneId()),
                // no row fits, and a sentence says so with a link in it
                "/milestones/workspace?project=" + data.project().project() + "&milestoneId=" + encode(data.milestoneId())
                        + "&q=no-such-item",
                "/projects",
                "/grants?session=" + encode(Seeds.AUTHOR),
                "/oauth",
                "/history?project=" + data.project().project(),
                "/driver",
                "/passkeys",
                "/projects/" + encode(data.project().project()) + "/rules?tab=rules");
        List<String> failures = new ArrayList<>();
        for (String path : paths) {
            browser.open(base + path);
            auditContrastThemes(browser, path, failures);
            if (path.startsWith("/?")) {
                browser.evaluate("document.querySelector('#sidebar .nav-list a').style.color = 'rgb(60, 60, 60)'");
                endTransitions(browser);
                assertThat(browser.evaluate(CONTRAST_SCRIPT.formatted(quoted("light")))).as("the sidebar is checked, too")
                        .anyMatch(problem -> problem.asString().contains("fg=rgb(60,60,60)"));
            }
            if ("/projects".equals(path)) {
                browser.evaluate("[...document.querySelectorAll('.toggle-track')].find((el) => el.checkVisibility())"
                        + ".style.opacity = '0.3'");
                assertThat(browser.evaluate(CONTRAST_SCRIPT.formatted(quoted("light")))).as("a faded switch is checked as it is seen")
                        .anyMatch(problem -> problem.asString().contains("toggle-track-contrast"))
                        .anyMatch(problem -> problem.asString().contains("toggle-thumb-contrast"));
            }
            if (path.startsWith("/grants?")) {
                assertThat(browser.evaluate("document.querySelectorAll('.tabulator-row[data-vg-selected]').length").asInt())
                        .as("the selected row whose contrast is checked").isPositive();
                assertThat(browser.evaluate("""
                        (() => {
                          const fold = document.querySelector("[data-grants-filter-fold]");
                          if (!fold) { return false; }
                          fold.open = true;
                          return true;
                        })()""").asBoolean()).as("the folded filters whose contrast is checked").isTrue();
                auditContrastThemes(browser, path + " [filters-open]", failures);
            }
        }
        for (String path : paths) {
            browser.open(base + path, PHONE.width(), PHONE.height(), PHONE.mobile());
            auditContrastThemes(browser, path + " @ " + PHONE.name(), failures);
        }
        browser.setViewport(1280, 800, false);
        browser.open(base + "/project-attributes?project=" + data.project().project());
        browser.evaluate("document.querySelector('[data-attr-def-action=\"edit\"][data-system=\"true\"]').click()");
        assertThat(browser.evaluate("document.querySelectorAll('#attr-def-form :is(input[readonly], select:disabled)').length").asInt())
                .as("the fixed fields whose contrast is checked").isEqualTo(3);
        auditContrastThemes(browser, "/project-attributes [editor of a system attribute]", failures);
        assertThat(failures).as("rendered light/dark WCAG contrast checks").isEmpty();
    }

    private void auditContrastThemes(DevToolsBrowser browser, String path, List<String> failures) {
        for (String theme : List.of("light", "dark")) {
            showTheme(browser, theme);
            for (JsonNode problem : browser.evaluate(CONTRAST_SCRIPT.formatted(quoted(theme)))) {
                failures.add(path + ": " + problem.asString());
            }
        }
        showTheme(browser, "light");
    }

    private static void showTheme(DevToolsBrowser browser, String theme) {
        browser.evaluate("document.documentElement.setAttribute('data-theme', %s)".formatted(quoted(theme)));
        endTransitions(browser);
    }

    /** Leaves the page with its final colors after a change of its style. */
    private static void endTransitions(DevToolsBrowser browser) {
        browser.evaluate("""
                (() => {
                  // the end of a transition starts that of a child that inherits the color, so none may be left
                  const running = () => {
                    void document.documentElement.offsetHeight;
                    return document.getAnimations({ subtree: true }).filter((anim) => anim instanceof CSSTransition);
                  };
                  for (let left = running(); left.length > 0; left = running()) {
                    left.forEach((anim) => anim.finish());
                  }
                  return true;
                })()""");
        browser.settle();
    }

    private void verifySpaActiveNavScrollVisibility(DevToolsBrowser browser, String base) {
        browser.setViewport(1280, 720, false);
        browser.open(base + "/projects");
        JsonNode result = browser.evaluate("""
                (async () => {
                  const sidebar = document.getElementById("sidebar");
                  const updates = sidebar ? sidebar.querySelector('a[href="/updates"]') : null;
                  if (!sidebar || !updates) { return { ok: false, reason: "missing-sidebar-or-updates" }; }
                  sidebar.scrollTop = 0;
                  await new Promise((resolve) => {
                    document.addEventListener("veridger:page", resolve, { once: true });
                    updates.click();
                  });
                  await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
                  const active = sidebar.querySelector('a[aria-current="page"]');
                  const sr = sidebar.getBoundingClientRect();
                  const ar = active ? active.getBoundingClientRect() : null;
                  return {
                    ok: Boolean(active && location.pathname === "/updates"),
                    visible: Boolean(ar && ar.top >= sr.top - 2 && ar.bottom <= sr.bottom + 2),
                    top: ar ? Math.round(ar.top) : -1,
                    bottom: ar ? Math.round(ar.bottom) : -1,
                    sidebarTop: Math.round(sr.top),
                    sidebarBottom: Math.round(sr.bottom)
                  };
                })()""");
        assertThat(result.path("ok").asBoolean()).as("SPA navigated to /updates").isTrue();
        assertThat(result.path("visible").asBoolean())
                .as("SPA active sidebar link visible at 1280x720 (%s)", result).isTrue();

        browser.open(base + "/updates");
        assertThat(browser.evaluate("""
                (() => {
                  const link = document.querySelector('#sidebar a[aria-current="page"]').getBoundingClientRect();
                  return link.height > 0 && link.top >= 0 && link.bottom <= window.innerHeight;
                })()""").asBoolean()).as("the active link is visible when the page is opened at 1280x720").isTrue();
    }

    private List<String> pagesWithDetails(SeededData data) {
        String attachment = seeds.attachment("run.log", "text/plain",
                ("{\"line\":\"" + "a1b2c3d4".repeat(60) + "\"}\n").getBytes(StandardCharsets.UTF_8));
        return List.of(
                "/attachments/" + attachment + "/details",
                "/specs/detail?id=" + encode(data.specId()),
                "/tasks/detail?id=" + encode(data.taskId()),
                "/adrs/" + encode(data.adrId()),
                "/projects/" + encode(data.project().project()) + "/rules?tab=rules",
                "/rule-sets/" + encode(data.sharedRuleSetCode()),
                "/issues/" + encode(data.issueId()),
                "/?project=" + data.project().project(),
                "/issues?project=" + data.project().project(),
                "/milestones?project=" + data.project().project(),
                "/milestones/workspace?milestoneId=" + encode(data.milestoneId()) + "&project=" + data.project().project(),
                "/deliverables/" + data.deliverableId(),
                "/tests?manageTags=true&project=" + data.project().project(),
                "/tests/runs/" + encode(data.testRunId()),
                "/grants?author=" + encode(Seeds.AUTHOR),
                "/oauth",
                "/oauth?tab=keys",
                data.consentPath());
    }

    /** Opens every fold of the pages on a laptop and on a phone, in the normal size of the text and in twice that size. */
    private static void verifyExpandedDetailsNoClipping(DevToolsBrowser browser, String base, List<String> paths) {
        String script = """
                (() => {
                """ + CUT_TEXT + """
                  const problems = [];
                  const main = document.querySelector("main");
                  const mr = main ? main.getBoundingClientRect() : null;
                  for (const d of document.querySelectorAll("details.disclosure")) {
                    d.open = true;
                  }
                  void document.documentElement.offsetHeight;
                  if (document.documentElement.scrollWidth > document.documentElement.clientWidth + 1) {
                    problems.push("doc-overflow=" + document.documentElement.scrollWidth + ">" + document.documentElement.clientWidth);
                  }
                  for (const d of document.querySelectorAll("details.disclosure")) {
                    if (d.scrollWidth > d.clientWidth + 1) {
                      problems.push("details-overflow=" + d.scrollWidth + ">" + d.clientWidth);
                    }
                    const dr = d.getBoundingClientRect();
                    if (mr && dr.width > 0 && dr.right > mr.right + 2) {
                      problems.push("details-outside-main=" + Math.round(dr.right) + ">" + Math.round(mr.right));
                    }
                  }
                  for (const value of document.querySelectorAll(".facts > dd")) {
                    if (value.checkVisibility() && value.clientWidth < parseFloat(getComputedStyle(value).fontSize)) {
                      problems.push("no room for a value: " + value.previousElementSibling.textContent.trim() + " " + value.clientWidth);
                    }
                  }
                  // every fold of the page, one at a time: some open over the page and would cover each other
                  for (const d of document.querySelectorAll("details")) {
                    const wasOpen = d.open;
                    d.open = true;
                    const name = d.querySelector("summary").textContent.trim().replace(/\\s+/g, " ").slice(0, 40);
                    if (document.documentElement.scrollWidth > document.documentElement.clientWidth + 1) {
                      problems.push("fold-overflow: " + name + " " + document.documentElement.scrollWidth);
                    }
                    for (const text of cutText(d, document.documentElement.clientWidth)) {
                      problems.push("fold-text-cut: " + name + ": " + text);
                    }
                    d.open = wasOpen;
                  }
                  return problems;
                })()""";
        List<String> failures = new ArrayList<>();
        for (String path : paths) {
            for (Viewport vp : List.of(LAPTOP, PHONE)) {
                browser.open(base + path, vp.width(), vp.height(), vp.mobile());
                for (String size : List.of("100%", "200%")) {
                    browser.evaluate("document.documentElement.style.fontSize = " + quoted(size));
                    browser.settle();
                    for (String view : viewsOf(browser)) {
                        showView(browser, view);
                        for (JsonNode problem : browser.evaluate(script)) {
                            failures.add(path + " " + view + " @ " + vp.name() + ", text at " + size + ": " + problem.asString());
                        }
                    }
                }
            }
        }
        assertThat(failures).as("expanded <details> clipping checks").isEmpty();
    }

    /**
     * On a page that is long enough to scroll, a dialog opened from a row takes the scroll bar of the window away. The page keeps
     * its width, and the focus goes back to the button of the row when the dialog closes.
     */
    private static void verifyFocusReturnsToTheRow(DevToolsBrowser browser, String base) {
        browser.setViewport(1280, 600, false);
        for (String path : List.of("/codes", "/oauth")) {
            browser.open(base + path);
            String look = """
                    (() => ({ width: document.documentElement.clientWidth, window: window.innerWidth,
                      page: document.body.getBoundingClientRect().width,
                      dialogs: document.querySelectorAll("dialog[open]").length,
                      focused: document.activeElement === window.rowButton }))()""";
            for (String close : List.of("Escape", "Cancel")) {
                browser.evaluate("""
                        (() => {
                          window.rowButton = [...document.querySelectorAll(".tabulator-row [data-modal-open]")]
                            .find((button) => button.checkVisibility() && !button.disabled);
                          window.rowButton.focus();
                          window.rowButton.click();
                        })()""");
                browser.settle();
                JsonNode open = browser.evaluate(look);
                assertThat(open.path("dialogs").asInt()).as("%s: the button of the row opens its dialog", path).isEqualTo(1);
                if ("Escape".equals(close)) {
                    browser.press(DevToolsBrowser.Key.ESCAPE);
                } else {
                    clickOn(browser, "dialog[open] .modal-footer [data-modal-close]");
                }
                JsonNode closed = browser.evaluate(look);
                assertThat(closed.path("window").asInt()).as("%s: the window shows a scroll bar", path)
                        .isGreaterThan(closed.path("width").asInt());
                assertThat(open.path("page").asInt()).as("%s: the width of the page while the dialog is open", path)
                        .isEqualTo(closed.path("page").asInt());
                assertThat(closed.path("dialogs").asInt()).as("%s: %s closes the dialog", path, close).isZero();
                assertThat(closed.path("focused").asBoolean()).as("%s: the focus after %s", path, close).isTrue();
            }
        }
    }

    /** The page of a milestone opens the dialog that links every active case with the mouse, on a laptop and on a phone. */
    private void verifyCasesOfAMilestone(DevToolsBrowser browser, String base, SeededData data) {
        for (Viewport vp : List.of(new Viewport("1280x800", 1280, 800, false), new Viewport("390x844", 390, 844, true))) {
            browser.setViewport(vp.width(), vp.height(), vp.mobile());
            browser.open(base + "/milestones/workspace?project=" + data.project().project()
                    + "&kind=test_case&milestoneId=" + encode(data.milestoneId()));
            clickOn(browser, "main [data-modal-open=\"modal-link-cases\"]");
            assertThat(browser.evaluate("document.getElementById(\"modal-link-cases\").open").asBoolean())
                    .as("the button opens its dialog @ %s", vp.name()).isTrue();
            if (!vp.mobile()) {
                clickOn(browser, "#modal-link-cases .modal-footer [data-modal-close]");
                assertThat(browser.evaluate("document.getElementById(\"modal-link-cases\").open").asBoolean())
                        .as("Cancel closes the dialog").isFalse();
            }
        }
        waitForPage(browser, () -> clickOn(browser, "#modal-link-cases button[type=\"submit\"]"));
        assertThat(browser.evaluate("document.body.textContent.includes(\"active test case(s)\")").asBoolean())
                .as("the page says how many cases it linked").isTrue();
    }

    /** An edit of a test case that is refused (400, then 409) opens its dialog again with the reason and the typed values. */
    private void verifyRefusedCaseEditKeepsTheTypedValues(DevToolsBrowser browser, String base, SeededData data) {
        browser.setViewport(1280, 800, false);
        browser.open(base + "/tests/" + encode(data.testCaseId()));
        clickOn(browser, "main [data-modal-open=\"modal-test-case-edit\"]");
        String typed = "Purpose typed before the refusal.";
        String send = """
                (() => {
                  const form = document.querySelector("#modal-test-case-edit form");
                  form.elements.title.value = %s;
                  form.elements.purpose.value = %s;
                  form.elements.reason.value = "Edited in the browser by the owner.";
                  form.requestSubmit();
                })()""";
        String shown = """
                (() => {
                  const dialog = document.getElementById("modal-test-case-edit");
                  const form = dialog.querySelector("form");
                  return {
                    open: dialog.open,
                    alert: [...dialog.querySelectorAll('[role="alert"]')].filter((el) => el.checkVisibility()).length,
                    latest: Boolean(dialog.querySelector('[role="alert"] a[data-spa-bypass="true"]')),
                    invalid: [...form.querySelectorAll('[aria-invalid="true"]')].map((el) => el.name).join(","),
                    title: form.elements.title.value,
                    purpose: form.elements.purpose.value,
                    locked: [...form.querySelectorAll('button[type="submit"]')].some((el) => el.disabled)
                  };
                })()""";
        waitForPage(browser, () -> browser.evaluate(send.formatted(quoted("   "), quoted(typed))));
        JsonNode refused = browser.evaluate(shown);
        assertThat(refused.path("invalid").asString()).as("the refused field").isEqualTo("title");
        assertRefusedEdit(refused, typed, false);

        jdbc.sql("UPDATE test_case SET version = version + 1 WHERE id = :id").param("id", data.testCaseId()).update();
        waitForPage(browser, () -> browser.evaluate(send.formatted(quoted("Title typed before the conflict"), quoted(typed))));
        JsonNode conflict = browser.evaluate(shown);
        assertThat(conflict.path("title").asString()).as("the typed title").isEqualTo("Title typed before the conflict");
        assertRefusedEdit(conflict, typed, true);

        // the typed values are not saved: neither Escape nor the close button drops them without a question
        for (Runnable leave : List.<Runnable>of(() -> browser.press(DevToolsBrowser.Key.ESCAPE),
                () -> clickOn(browser, "#modal-test-case-edit .modal-header [data-modal-close]"))) {
            leave.run();
            JsonNode asked = browser.evaluate("""
                    (() => {
                      const dialog = document.getElementById("modal-test-case-edit");
                      const question = dialog.querySelector("[data-dirty-confirm]");
                      const result = { open: dialog.open, asked: Boolean(question?.checkVisibility()),
                        title: dialog.querySelector("form").elements.title.value };
                      question?.querySelector("[data-dirty-keep]").click();
                      return result;
                    })()""");
            assertThat(asked.path("open").asBoolean()).as("the dialog stays open").isTrue();
            assertThat(asked.path("asked").asBoolean()).as("the dialog asks before it drops the typed values").isTrue();
            assertThat(asked.path("title").asString()).isEqualTo("Title typed before the conflict");
        }
    }

    /** {@code changed} says whether the stored case changed meanwhile: only then is there a later version to load. */
    private static void assertRefusedEdit(JsonNode shown, String purpose, boolean changed) {
        assertThat(shown.path("open").asBoolean()).as("the dialog is open again (%s)", shown).isTrue();
        assertThat(shown.path("alert").asInt()).as("one alert tells the refusal").isEqualTo(1);
        assertThat(shown.path("latest").asBoolean()).as("the alert offers the latest version").isEqualTo(changed);
        assertThat(shown.path("purpose").asString()).as("the typed purpose").isEqualTo(purpose);
        assertThat(shown.path("locked").asBoolean()).as("the form can be sent again").isFalse();
    }

    /** Clicks the middle of the first element of {@code selector} with the mouse; fails when something else lies on top. */
    private static void clickOn(DevToolsBrowser browser, String selector) {
        JsonNode point = browser.evaluate("""
                ((selector) => {
                  const el = document.querySelector(selector);
                  if (!el) { return { found: false }; }
                  el.scrollIntoView({ block: "center" });
                  const box = el.getBoundingClientRect();
                  const x = box.left + box.width / 2;
                  const y = box.top + box.height / 2;
                  const top = document.elementFromPoint(x, y);
                  return { found: true, x, y, hit: Boolean(top && el.contains(top)), top: top ? top.outerHTML.slice(0, 80) : "" };
                })(%s)""".formatted(quoted(selector)));
        assertThat(point.path("found").asBoolean()).as("%s is on the page", selector).isTrue();
        assertThat(point.path("hit").asBoolean()).as("%s gets the click, not %s", selector, point.path("top")).isTrue();
        browser.click(point.path("x").asDouble(), point.path("y").asDouble());
    }

    /** Runs {@code action}, which sends a form, and waits for the page that answers it. */
    private static void waitForPage(DevToolsBrowser browser, Runnable action) {
        browser.evaluate("""
                (() => { window.nextPage = new Promise((done) =>
                  document.addEventListener("veridger:page", () => done(true), { once: true })); })()""");
        action.run();
        assertThat(browser.evaluate("""
                Promise.race([window.nextPage, new Promise((done) => setTimeout(() => done(false), 20000))])""").asBoolean())
                .as("the page that answers the form").isTrue();
        browser.settle();
    }

    /** The title is in a project of its own, so that it is not in the lists that other tests of the class open. */
    private void verifyLongUnbrokenTitleWrapping(DevToolsBrowser browser, String base) {
        Seeded project = seeds.project();
        String longTitle = "UnbrokenTitle" + "W".repeat(75);
        String longIssueId = seeds.issue(project, longTitle);
        List<String> failures = new ArrayList<>();
        for (String path : List.of("/issues?project=" + project.project(), "/issues/" + encode(longIssueId))) {
            browser.setViewport(390, 844, true);
            browser.open(base + path);
            for (String fontSize : List.of("", "32px")) {
                browser.evaluate("document.documentElement.style.fontSize = " + quoted(fontSize));
                browser.settle();
                JsonNode check = browser.evaluate("""
                        ((title) => {
                          const main = document.querySelector("main");
                          const mr = main ? main.getBoundingClientRect() : null;
                          const overflow = document.documentElement.scrollWidth - document.documentElement.clientWidth;
                          const walker = document.createTreeWalker(main || document.body, NodeFilter.SHOW_TEXT);
                          let found = false;
                          let wraps = false;
                          let outside = false;
                          for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                            if (!node.data.includes(title)) continue;
                            found = true;
                            const range = document.createRange();
                            range.selectNodeContents(node);
                            const rects = [...range.getClientRects()].filter((r) => r.width > 0 && r.height > 0);
                            wraps = rects.length > 1;
                            if (mr && rects.some((r) => r.right > mr.right + 2)) {
                              outside = true;
                            }
                            break;
                          }
                          return { overflow, found, wraps, outside };
                        })(%s)""".formatted(quoted(longTitle)));
                String label = path + " @ 390x844" + (fontSize.isEmpty() ? "" : "@200%");
                if (check.path("overflow").asInt() > 1) {
                    failures.add(label + ": overflow=" + check.path("overflow").asInt());
                }
                if (!check.path("found").asBoolean()) {
                    failures.add(label + ": long unbroken title not found");
                } else if (!check.path("wraps").asBoolean()) {
                    failures.add(label + ": long unbroken title did not wrap");
                } else if (check.path("outside").asBoolean()) {
                    failures.add(label + ": long unbroken title escaped main");
                }
            }
            browser.evaluate("document.documentElement.style.fontSize = ''");
        }
        assertThat(failures).as("80+ char unbroken title wrapping").isEmpty();
    }

    /** A project changed with the keyboard loads nothing by itself; the page needs a second project with test cases. */
    private void verifyKeyboardSelectNoAutoReload(DevToolsBrowser browser, String base, SeededData data) {
        browser.setViewport(1280, 800, false);
        for (String path : List.of("/tests?project=" + data.project().project(),
                "/tests/new?project=" + data.project().project())) {
            browser.open(base + path);
            boolean isNew = path.startsWith("/tests/new");
            JsonNode before = browser.evaluate("""
                    ((isNew) => {
                      const select = document.querySelector("main select[data-project-reload]");
                      if (isNew) {
                        select.form.elements.title.value = "Title typed before the switch";
                        select.form.elements.kind.selectedIndex = 1;
                      }
                      window.samePage = true;
                      select.focus();
                      return { value: select.value, last: select.selectedIndex === select.options.length - 1 };
                    })(%s)""".formatted(isNew));
            browser.press(before.path("last").asBoolean() ? DevToolsBrowser.Key.ARROW_UP : DevToolsBrowser.Key.ARROW_DOWN);
            String read = """
                    (() => {
                      const select = document.querySelector("main select[data-project-reload]");
                      return { value: select.value, focused: document.activeElement === select,
                        same: window.samePage === true, address: location.pathname + location.search,
                        title: select.form.elements.title ? select.form.elements.title.value : "",
                        kind: select.form.elements.kind ? select.form.elements.kind.selectedIndex : -1 };
                    })()""";
            JsonNode changed = browser.evaluate(read);
            assertThat(changed.path("value").asString()).as("the key changes the project on %s", path)
                    .isNotBlank().isNotEqualTo(before.path("value").asString());
            assertThat(changed.path("focused").asBoolean()).as("the select keeps the focus on %s", path).isTrue();
            browser.press(DevToolsBrowser.Key.TAB);
            JsonNode left = browser.evaluate(read);
            assertThat(left.path("value").asString()).as("the project chosen with the keys stays on %s", path)
                    .isEqualTo(changed.path("value").asString());
            assertThat(left.path("focused").asBoolean()).as("Tab leaves the select on %s", path).isFalse();
            assertThat(left.path("same").asBoolean()).as("nothing was loaded on %s", path).isTrue();
            assertThat(left.path("address").asString()).isEqualTo(path);
            if (isNew) {
                browser.evaluate("""
                        new Promise((shown) => {
                          document.addEventListener("veridger:page", () => shown(true), { once: true });
                          document.querySelector("main [data-project-reload-trigger]").click();
                        })""");
                browser.settle();
                JsonNode reloaded = browser.evaluate(read);
                assertThat(reloaded.path("same").asBoolean()).as("only what changes is replaced").isTrue();
                assertThat(reloaded.path("value").asString()).as("the project of the reloaded form")
                        .isEqualTo(changed.path("value").asString());
                assertThat(reloaded.path("title").asString()).as("the typed title after the switch")
                        .isEqualTo("Title typed before the switch");
                assertThat(reloaded.path("kind").asInt()).as("the chosen kind after the switch").isEqualTo(1);
            }
        }
    }

    private void verifyCompactBottomNav(DevToolsBrowser browser, String base, String project) {
        browser.setViewport(390, 844, true);
        browser.open(base + "/issues?project=" + project);
        JsonNode result = browser.evaluate("""
                (() => {
                  const nav = document.getElementById("bottom-nav");
                  const items = [...nav.querySelectorAll(".bottom-nav-item")];
                  const minH = Math.min(...items.map((el) => el.getBoundingClientRect().height));
                  const minW = Math.min(...items.map((el) => el.getBoundingClientRect().width));
                  const issuesTab = nav.querySelector('a[href="/issues"]');
                  const currentOk = issuesTab && issuesTab.getAttribute("aria-current") === "page";
                  const search = document.querySelector("[data-filter-primary] input");
                  search.focus();
                  const hiddenOnInput = getComputedStyle(nav).display === "none";
                  search.blur();
                  const shownAfterBlur = getComputedStyle(nav).display !== "none";
                  document.getElementById("bottom-nav-menu").click();
                  const drawerOpened = document.getElementById("sidebar").dataset.open === "true";
                  document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
                  return { count: items.length, minH, minW, currentOk, hiddenOnInput, shownAfterBlur, drawerOpened };
                })()""");
        assertThat(result.path("count").asInt()).as("5 compact bottom tabs").isEqualTo(5);
        assertThat(result.path("minH").asDouble()).as("bottom tab height >= 44px").isGreaterThanOrEqualTo(44.0);
        assertThat(result.path("minW").asDouble()).as("bottom tab width >= 44px").isGreaterThanOrEqualTo(44.0);
        assertThat(result.path("currentOk").asBoolean()).as("active tab aria-current=page").isTrue();
        assertThat(result.path("hiddenOnInput").asBoolean()).as("bottom tab bar hides on input focus").isTrue();
        assertThat(result.path("shownAfterBlur").asBoolean()).as("bottom tab bar reappears on blur").isTrue();
        assertThat(result.path("drawerOpened").asBoolean()).as("Menu tab opens drawer").isTrue();
    }

    private void verifyCompactDialogAndGuards(DevToolsBrowser browser, String base, String issueId) {
        browser.setViewport(390, 844, true);
        browser.open(base + "/issues/" + encode(issueId));
        JsonNode result = browser.evaluate("""
                (() => {
                  const openBtn = document.getElementById("status-open-sheet");
                  const dialog = document.getElementById("modal-status-change");
                  openBtn.click();
                  const rect = dialog.getBoundingClientRect();
                  const locked = document.documentElement.hasAttribute("data-scroll-lock");
                  const submit = dialog.querySelector('button[type="submit"]');
                  const cancel = dialog.querySelector('[data-modal-close]:not(.modal-close)');
                  const submitRect = submit.getBoundingClientRect();
                  const cancelRect = cancel.getBoundingClientRect();
                  const buttonsInView = submitRect.bottom <= window.innerHeight + 1
                      && cancelRect.bottom <= window.innerHeight + 1
                      && submitRect.top >= 0 && cancelRect.top >= 0;

                  // Trigger toast while modal is open and check top-layer popover visibility
                  const toast = document.getElementById("ui-toast");
                  if (toast && typeof toast.showPopover === "function") {
                    toast.textContent = "Saved";
                    if (toast.matches(":popover-open")) {
                      toast.hidePopover();
                    }
                    toast.showPopover();
                  }
                  const toastVisible = toast ? toast.matches(":popover-open") : false;
                  if (toast && typeof toast.hidePopover === "function" && toast.matches(":popover-open")) {
                    toast.hidePopover();
                  }

                  // Make form dirty and verify accidental dismiss asks confirmation, while explicit Cancel closes
                  const reason = dialog.querySelector('textarea[name="reason"]');
                  reason.value = "Draft status transition reason";
                  reason.dispatchEvent(new Event("input", { bubbles: true }));
                  // IME Escape must not close or show dirty prompt
                  reason.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", isComposing: true, bubbles: true }));
                  const openAfterIme = dialog.open;
                  // Header close button on dirty form shows inline confirmation
                  const headerClose = dialog.querySelector(".modal-close");
                  headerClose.click();
                  const dirtyBannerVisible = Boolean(dialog.querySelector("[data-dirty-confirm]")) && dialog.open;
                  // Keep editing dismisses banner and stays open
                  dialog.querySelector("[data-dirty-actions] button.secondary").click();
                  const keptOpen = dialog.open && !dialog.querySelector("[data-dirty-confirm]");
                  // Explicit footer cancel closes immediately
                  cancel.click();
                  const closedByCancel = !dialog.open;
                  const unlocked = !document.documentElement.hasAttribute("data-scroll-lock");

                  return {
                    dialogWidth: Math.round(rect.width),
                    viewportWidth: window.innerWidth,
                    locked,
                    buttonsInView,
                    toastVisible,
                    openAfterIme,
                    dirtyBannerVisible,
                    keptOpen,
                    closedByCancel,
                    unlocked
                  };
                })()""");
        assertThat(result.path("dialogWidth").asInt()).as("compact dialog fills viewport width")
                .isEqualTo(result.path("viewportWidth").asInt());
        assertThat(result.path("locked").asBoolean()).as("dialog locks background scroll").isTrue();
        assertThat(result.path("buttonsInView").asBoolean()).as("dialog submit/cancel inside viewport").isTrue();
        assertThat(result.path("toastVisible").asBoolean()).as("toast renders in top layer above dialog").isTrue();
        assertThat(result.path("openAfterIme").asBoolean()).as("IME Escape does not close dialog").isTrue();
        assertThat(result.path("dirtyBannerVisible").asBoolean()).as("dirty close asks confirmation").isTrue();
        assertThat(result.path("keptOpen").asBoolean()).as("keep editing preserves dialog").isTrue();
        assertThat(result.path("closedByCancel").asBoolean()).as("explicit cancel closes dialog").isTrue();
        assertThat(result.path("unlocked").asBoolean()).as("closing dialog releases scroll lock").isTrue();
    }

    private void verifyCompactFilterSheetAndChips(DevToolsBrowser browser, String base, String project) {
        browser.setViewport(390, 844, true);
        browser.open(base + "/issues?project=" + project + "&status=OPEN");
        JsonNode result = browser.evaluate("""
                (() => {
                  const toggle = document.querySelector("[data-filter-sheet-open]");
                  const chips = [...document.querySelectorAll("[data-filter-chip]")];
                  const search = document.querySelector("[data-filter-primary] input");
                  let submitted = false;
                  const form = document.querySelector("form.list-filters");
                  form.addEventListener("submit", (e) => { submitted = true; e.preventDefault(); }, { once: true });
                  const imeEv = new KeyboardEvent("keydown", { key: "Enter", isComposing: true, bubbles: true, cancelable: true });
                  search.dispatchEvent(imeEv);
                  return {
                    hasToggle: Boolean(toggle) && getComputedStyle(toggle).display !== "none",
                    chipCount: chips.length,
                    chipHeight: Math.min(...chips.map((chip) => chip.getBoundingClientRect().height)),
                    imePreventedSubmit: !submitted && imeEv.defaultPrevented
                  };
                })()""");
        assertThat(result.path("hasToggle").asBoolean()).as("compact filter sheet toggle visible").isTrue();
        assertThat(result.path("chipCount").asInt()).as("active filter chips rendered").isGreaterThanOrEqualTo(1);
        assertThat(result.path("chipHeight").asDouble()).as("filter chip height on a touch screen").isGreaterThanOrEqualTo(43.5);
        assertThat(result.path("imePreventedSubmit").asBoolean()).as("IME Enter prevented search submit").isTrue();

        // every label of these pages is wide enough by itself, so the least width shows only on a label of one letter
        int added = browser.evaluate("""
                (() => {
                  const row = document.createElement("div");
                  const link = Object.assign(document.createElement("a"), { className: "button", href: "#", textContent: "i" });
                  const details = document.createElement("details");
                  details.append(Object.assign(document.createElement("summary"), { className: "button", textContent: "i" }));
                  row.append(Object.assign(document.createElement("button"), { type: "button", textContent: "i" }), link, details);
                  document.querySelector("main").append(row);
                  return row.children.length;
                })()""").asInt();
        assertThat(added).as("controls with a label of one letter").isEqualTo(3);
        List<String> small = new ArrayList<>();
        browser.evaluate(AUDIT_SCRIPT.formatted(true, false, false)).forEach(problem -> small.add(problem.asString()));
        assertThat(small).as("a control with a label of one letter on a touch screen").noneMatch(problem -> problem.startsWith("target-small"));
    }

    private void verify200PercentZoom(DevToolsBrowser browser, String base, SeededData data) {
        String project = data.project().project();
        List<String> pages = List.of("/?project=" + project, "/issues?project=" + project, "/issues/" + encode(data.issueId()),
                "/projects", "/grants", "/oauth", "/history?project=" + project,
                "/tests?project=" + project, "/milestones?project=" + project,
                "/milestones/workspace?project=" + project + "&milestoneId=" + encode(data.milestoneId()),
                "/verifications?project=" + project, "/deliverables?project=" + project, "/adrs?project=" + project);
        String script = """
                ((least) => {
                """ + CUT_TEXT + SMALL_TARGETS + """
                  const over = document.documentElement.scrollWidth - document.documentElement.clientWidth;
                  const problems = over > 1 ? ["overflow=" + over + "px"] : [];
                  for (const cell of document.querySelectorAll(".table-wrap :is(td, th, .tabulator-cell, .tabulator-col)")) {
                    if (!cell.checkVisibility({ visibilityProperty: true })) continue;
                    for (const text of cutText(cell, cell.getBoundingClientRect().right)) { problems.push("cell-text-cut: " + text); }
                  }
                  for (const select of document.querySelectorAll("main select")) {
                    if (!select.checkVisibility({ visibilityProperty: true })) continue;
                    const drawn = select.offsetHeight;
                    select.style.height = "auto";
                    if (select.offsetHeight > drawn) { problems.push("select-text-cut: " + (select.id || select.name)); }
                    select.style.height = "";
                  }
                  return problems.concat(smallTargets(least).map((target) => "target-small: " + target));
                })(%s)""";
        List<String> failures = new ArrayList<>();
        for (String path : pages) {
            // twice the size of the text, and 1280x800 at 200% browser zoom (a window of 640x400), which reflows
            for (Viewport vp : List.of(LAPTOP, PHONE, new Viewport("640x400 (200% zoom)", 640, 400, false))) {
                browser.open(base + path, vp.width(), vp.height(), vp.mobile());
                if (vp.width() != 640) {
                    browser.evaluate("document.documentElement.style.fontSize = '32px'");
                    browser.settle();
                }
                for (JsonNode problem : browser.evaluate(script.formatted(vp.mobile() ? 44 : 24))) {
                    failures.add(path + " @ " + vp.name() + ", 200%: " + problem.asString());
                }
            }
        }
        assertThat(failures).as("layout at 200%").isEmpty();
    }

    private void verifyFocusNotObscured(DevToolsBrowser browser, String base, String project, String issueId) {
        browser.setViewport(390, 844, true);
        browser.open(base + "/issues/" + encode(issueId));
        JsonNode result = browser.evaluate("""
                (() => {
                  const topbar = document.querySelector(".topbar");
                  const bottomNav = document.getElementById("bottom-nav");
                  const rootStyle = getComputedStyle(document.documentElement);
                  const padTop = parseFloat(rootStyle.scrollPaddingTop) || 0;
                  const padBottom = parseFloat(rootStyle.scrollPaddingBottom) || 0;
                  const topbarH = topbar ? topbar.getBoundingClientRect().height : 0;
                  const bottomH = bottomNav ? bottomNav.getBoundingClientRect().height : 0;
                  return { padTop, topbarH, padBottom, bottomH };
                })()""");
        assertThat(result.path("padTop").asDouble()).as("scroll-padding-top clears topbar")
                .isGreaterThanOrEqualTo(result.path("topbarH").asDouble());
        assertThat(result.path("padBottom").asDouble()).as("scroll-padding-bottom clears bottom tab bar")
                .isGreaterThanOrEqualTo(result.path("bottomH").asDouble());

        verifyFocusStaysInSight(browser, "/issues/" + issueId);
        // the screens with parts that stay in sight: the actions of the chosen milestones, the columns of the grants, the grids
        for (Viewport vp : List.of(PHONE, new Viewport("640x400 (200% zoom)", 640, 400, false))) {
            for (String path : List.of("/milestones?project=" + project, "/grants?author=" + encode(Seeds.AUTHOR), "/oauth", "/codes")) {
                browser.open(base + path, vp.width(), vp.height(), vp.mobile());
                verifyFocusStaysInSight(browser, path + " @ " + vp.name());
            }
        }
    }

    /** Moves the focus over every control of the open page, down and up again as Tab and Shift+Tab do; no fixed bar hides one. */
    private static void verifyFocusStaysInSight(DevToolsBrowser browser, String label) {
        JsonNode walked = browser.evaluate("""
                (() => {
                  const covered = [];
                  let focused = 0;
                  // the fixed or sticky part of the page that el belongs to
                  const barOf = (el) => {
                    let bar = el;
                    while (bar && !["fixed", "sticky"].includes(getComputedStyle(bar).position)) { bar = bar.parentElement; }
                    return bar;
                  };
                  const controls = [...document.querySelectorAll(
                    "#main :is(a[href], button, input, select, textarea, summary, [tabindex='0'])")];
                  for (const el of [...controls, ...controls.toReversed()]) {
                    if (el.disabled || el.type === "hidden" || !el.checkVisibility({ visibilityProperty: true })) continue;
                    el.focus();
                    if (document.activeElement !== el) continue;
                    focused++;
                    const top = document.querySelector(".topbar").getBoundingClientRect().bottom;
                    const nav = document.getElementById("bottom-nav");
                    const bottom = nav.checkVisibility() ? nav.getBoundingClientRect().top : window.innerHeight;
                    const box = el.getBoundingClientRect();
                    // of a part that is higher than the room between the bars, the middle of what is in that room
                    const middle = box.height < bottom - top ? (box.top + box.bottom) / 2
                      : (Math.max(box.top, top) + Math.min(box.bottom, bottom)) / 2;
                    const bar = barOf(document.elementFromPoint(box.left + box.width / 2, middle));
                    if (box.bottom <= top || box.top >= bottom || bar && !bar.contains(el)) {
                      covered.push(el.outerHTML.slice(0, 120));
                    }
                  }
                  return { focused, covered };
                })()""");
        assertThat(walked.path("focused").asInt()).as("%s: the controls of the page that took the focus", label).isPositive();
        assertThat(walked.path("covered")).as("%s: focused controls that a fixed bar hides", label).isEmpty();
    }

    private void verifyDarkThemeFirstPaint(DevToolsBrowser browser, String base, String project) {
        browser.setViewport(1280, 800, false);
        browser.open(base + "/?project=" + project);
        browser.evaluate("localStorage.setItem('veridger.theme', 'dark')");
        browser.reload();
        JsonNode stored = browser.evaluate("""
                (() => ({
                  theme: document.documentElement.getAttribute("data-theme"),
                  bg: getComputedStyle(document.body).backgroundColor
                }))()""");
        browser.evaluate("localStorage.removeItem('veridger.theme')");
        browser.setColorScheme("dark");
        browser.reload();
        JsonNode systemDark = browser.evaluate("document.documentElement.getAttribute('data-theme')");
        browser.setColorScheme("light");
        // the values above are read once the page has loaded; the theme is there at the first paint because the script that sets
        // it stops the parser in the head
        boolean blocking = browser.evaluate("""
                (() => {
                  const script = document.querySelector('head > script[src*="theme-init"]');
                  return Boolean(script) && !script.defer && !script.async && script.type !== "module";
                })()""").asBoolean();

        assertThat(blocking).as("the script that sets the theme runs before the first paint").isTrue();
        assertThat(stored.path("theme").asString()).as("stored dark theme applied").isEqualTo("dark");
        assertThat(stored.path("bg").asString()).as("dark canvas background").isEqualTo("rgb(11, 15, 23)");
        assertThat(systemDark.asString()).as("OS dark color scheme applied synchronously").isEqualTo("dark");
    }

    private void verifyLiveDomControlsOnOAuthProjectsAndCodes(DevToolsBrowser browser, String base) {
        browser.setViewport(1280, 800, false);
        browser.open(base + "/oauth");
        JsonNode oauthResult = browser.evaluate("""
                (() => {
                  const heading = document.getElementById("reauth-heading");
                  return {
                    hasHeading: Boolean(heading),
                    visible: Boolean(heading && heading.getBoundingClientRect().height > 0),
                    hasTokenForm: Boolean(document.querySelector('form[action="/reauth/token"]'))
                  };
                })()""");
        assertThat(oauthResult.path("hasHeading").asBoolean()).as("default /oauth renders #reauth-heading").isTrue();
        assertThat(oauthResult.path("visible").asBoolean()).as("default /oauth #reauth-heading is visible").isTrue();
        assertThat(oauthResult.path("hasTokenForm").asBoolean()).as("default /oauth includes token reauth form").isTrue();

        browser.open(base + "/projects");
        JsonNode projResult = browser.evaluate("""
                (() => {
                  const openBtn = document.querySelector('[data-modal-open="modal-project-add"]');
                  openBtn.click();
                  const modal = document.getElementById("modal-project-add");
                  const text = modal ? modal.textContent : "";
                  const closeBtn = modal ? modal.querySelector('[data-modal-close]') : null;
                  if (closeBtn) closeBtn.click();
                  return {
                    hasKind: text.includes("Kind"),
                    hasSoftware: text.includes("Software"),
                    hasKoreanLeak: text.includes("구분") || text.includes("소프트웨어") || text.includes("테스트 케이스")
                  };
                })()""");
        assertThat(projResult.path("hasKind").asBoolean()).as("English /projects modal renders Kind").isTrue();
        assertThat(projResult.path("hasSoftware").asBoolean()).as("English /projects modal renders Software").isTrue();
        assertThat(projResult.path("hasKoreanLeak").asBoolean()).as("English /projects modal has zero Korean attribute leak")
                .isFalse();

        // projects of other tests in the same database use the code too
        long softwareProjects = jdbc.sql("""
                SELECT COUNT(DISTINCT project_id) FROM project_attr WHERE val_group = 'PROJECT_KIND' AND val_code = 'software'""")
                .query(Long.class).single();
        assertThat(softwareProjects).as("projects that use the code").isPositive();
        browser.open(base + "/codes");
        JsonNode codesResult = browser.evaluate("""
                (() => {
                  const btn = document.querySelector('button[data-code-action="edit"][data-group="PROJECT_KIND"][data-code="software"]');
                  btn.click();
                  const notice = document.getElementById("code-affected-notice");
                  const impactField = document.getElementById("impact-confirm-field");
                  const impactSummary = document.getElementById("impact-confirm-summary");
                  const confirmBox = document.getElementById("confirmImpact");
                  const atrb1 = document.getElementById("atrb-1");
                  const initial = {
                    noticeVisible: !notice.hidden,
                    noticeText: notice.textContent.trim(),
                    noticeExpected: notice.dataset.noticePattern.replace("{0}", "%1$d"),
                    impactHidden: impactField.hidden,
                    confirmRequired: confirmBox.required
                  };
                  atrb1.value = "N";
                  atrb1.dispatchEvent(new Event("input", { bubbles: true }));
                  const changed = {
                    impactHidden: impactField.hidden,
                    confirmRequired: confirmBox.required,
                    summaryText: impactSummary.textContent.trim(),
                    summaryExpected: impactSummary.dataset.summaryPattern.replace("{0}", "%1$d")
                  };
                  atrb1.value = "Y";
                  atrb1.dispatchEvent(new Event("input", { bubbles: true }));
                  const reverted = {
                    impactHidden: impactField.hidden,
                    confirmRequired: confirmBox.required
                  };
                  document.querySelector('#modal-code-editor [data-modal-close]').click();
                  return { initial, changed, reverted };
                })()""".formatted(softwareProjects));
        assertThat(codesResult.path("initial").path("noticeVisible").asBoolean())
                .as("affected projects notice shown on operational code edit").isTrue();
        assertThat(codesResult.path("initial").path("noticeText").asString()).as("the affected projects, counted")
                .isEqualTo(codesResult.path("initial").path("noticeExpected").asString());
        assertThat(codesResult.path("initial").path("impactHidden").asBoolean())
                .as("impact confirm hidden when operational slot unchanged").isTrue();
        assertThat(codesResult.path("initial").path("confirmRequired").asBoolean()).isFalse();
        assertThat(codesResult.path("changed").path("impactHidden").asBoolean())
                .as("impact confirm shown when atrb01 changed").isFalse();
        assertThat(codesResult.path("changed").path("confirmRequired").asBoolean()).isTrue();
        assertThat(codesResult.path("changed").path("summaryText").asString()).as("the affected projects, counted")
                .isEqualTo(codesResult.path("changed").path("summaryExpected").asString());
        assertThat(codesResult.path("reverted").path("impactHidden").asBoolean())
                .as("impact confirm hidden again when atrb01 reverted").isTrue();
        assertThat(codesResult.path("reverted").path("confirmRequired").asBoolean()).isFalse();
    }

    private record SeededData(Seeded project, String milestoneId, String issueId, String specId, String taskId,
            String adrId, long deliverableId, String verificationId, String consentPath,
            String testCaseId, String testRunId, String sharedRuleSetCode) {
    }

    /** A project in which the owner completed a task without a check of it and gave the reason. */
    private String projectWithAWaiver() {
        Seeded project = seeds.project();
        seeds.requireVerification(project);
        statuses.change(TestOwners.OWNER, UUID.randomUUID().toString(), "task", seeds.task(project, "Task completed without a check"), 1L,
                "COMPLETED", Seeds.REASON, "No bench this week.");
        return project.project();
    }

    private SeededData seedAllScreens() throws Exception {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(
                new ProjectAttrInput("kind", List.of("software"), null),
                new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("verification_record", "adr_create", "adr_update",
                        "test_sync", "test_upload", "test_scope"),
                null, null), TestOwners.OWNER);
        seeds.milestone(project, "1.0.0");
        String milestoneId = seeds.milestoneId(project, "1.0.0");
        seeds.issue(project, "Alpha baseline responsive issue for sort verification");
        String issueId = seeds.issue(project, "Zeta responsive viewport layout issue with a long descriptive title");
        String specId = seeds.spec(project, "Mobile-first responsive design specification");
        String taskId = seeds.task(project, "Verify adaptive list cards and detail layouts");
        String adrId = adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null,
                project.project(), "Adopt mobile-first six-layer CSS architecture",
                "Monolithic desktop CSS caused mobile horizontal overflow.",
                "Split into tokens, base, layout, components, pages, utilities layers.",
                "Keep monolithic CSS; adopt a build step.",
                "Predictable cascade without build tools.", Seeds.AUTHOR, null, "ACCEPTED", null, null, null,
                Seeds.REASON)).id();
        long deliverableId = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "issue", issueId, "code_change", "a".repeat(40), Seeds.REASON,
                "https://example.org/commits/1", "Updated responsive stylesheets.", "https://example.org/ci/1",
                "passed", null, false, seeds.archivedAttachment())).deliverableId();
        String verificationId = verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), project.project(), List.of(new TargetInput("issue", issueId)),
                "Checked nine viewports in headless Chromium.",
                List.of(new ItemInput("No horizontal overflow", "Inspect scrollWidth across 9 viewports",
                        "scrollWidth <= clientWidth", "0 overflow across all screens", "PASS")),
                "PASS", Seeds.REASON, null, "Headless Chromium", null)).id();
        // the tests of the class share a database, and a name is added once
        attributes.define(new DefinitionCommand("deploy_env_" + project.project(), "배포 환경", "Deploy environment", "TEXT", null,
                false, false, false, 1, null, null, 20, "ACTIVE", null), TestOwners.OWNER);

        // Seed 17.0.0 Test cases and test run
        String testCaseId = seeds.testCase(project, "UI", "Responsive layout check", "1.0.0");
        String tableCaseId = seeds.testCase(project, "UI", "Adaptive table check", "1.0.0");
        seeds.syncSuite(project, "browser",
                new TestInput("org.example.console.ResponsiveLayoutTest#noScreenScrollsSideways", "UI", List.of(testCaseId),
                        "junit", "src/test/java/org/example/console/ResponsiveLayoutTest.java", false),
                new TestInput("org.example.console.AdaptiveTableTest#everyColumnStaysVisible", "UI", List.of(tableCaseId),
                        "junit", "src/test/java/org/example/console/AdaptiveTableTest.java", false));
        seeds.saveAll(Stream.of(testCaseId, tableCaseId).<BatchOpInput>map(linkedCase -> new BatchOpInput.TestLink(
                project.project(), "spec", specId, "add", null, null, null, "CASE", linkedCase, null, null, Seeds.REASON)).toList());
        // a proposed purpose, which its page lists with the decisions of the owner
        seeds.saveAll(List.of(new BatchOpInput.Purpose(project.project(), "propose", null,
                "An owner sees at a glance which purposes of the product an end-to-end test shows", null, Seeds.REASON)));
        TestResultsResult runResult = testSync.results(Seeds.AUTHOR, new TestResultsCommand(
                UUID.randomUUID().toString(), project.project(), null, "1.0.0", "rk-vp-1", "ubuntu-24.04",
                List.of(new ResultInput(testCaseId, "PASS", false, 1, 24L, null, null),
                        new ResultInput(tableCaseId, "FAIL", false, 1, 88L,
                                "Simulated failure detail message for responsive table wrapping", List.of(
                                        new PartInput("ubuntu-24.04", "[1] width=360", "PASS", false, 40L, null),
                                        new PartInput("windows-2025", "[1] width=360", "FAIL", false, 48L,
                                                "Simulated failure detail message for responsive table wrapping")))),
                Seeds.REASON));

        // Seed 15.1.0 CI upload token + vendor-neutral OIDC trust policy (also populates /oauth?tab=ci and audit)
        ciTokens.issue(new IssueCommand(project.project(), milestoneId, "Nightly Matrix Runner Token", 30),
                TestOwners.OWNER);
        oidcTrusts.create(new SavePolicyCommand(project.project(), "Release Pipeline OIDC Trust",
                "https://oidc.ci.example.test", "veridger:test-server", "org/app:ref:refs/heads/main",
                List.of(new OidcClaimRule("branch", OidcClaimMatch.EXACT, "main", 1),
                        new OidcClaimRule("environment", OidcClaimMatch.GLOB, "prod-*", 0)),
                true, false, "ref_name", "commit_sha", OidcTrustState.ACTIVE), TestOwners.OWNER, () -> { });

        // Seed OAuth client, live token family, Ed25519 signing key, and rotation request (populates all /oauth tabs)
        DcrOutcome registered = oauthAdmin.registerDynamicClient(new DcrRequest("Viewport Test Client",
                List.of(CALLBACK_URI), List.of("authorization_code", "refresh_token"), List.of("code"), "none"),
                Integer.MAX_VALUE);
        assertThat(registered).isInstanceOf(DcrOutcome.Registered.class);
        String clientId = ((DcrOutcome.Registered) registered).client().client().clientId();
        jdbc.sql("""
                INSERT INTO oauth_token_family (
                    family_id, client_id, author_id, resource_uri, granted_scopes, approved_by,
                    created_at, refreshed_at, expires_at
                ) VALUES (
                    :fid, :cid, 'oauth:vp-matrix', :res, 'mcp:tools offline_access', 'token:owner',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '7' DAY
                )
                """).param("fid", "fam-vp-" + UUID.randomUUID().toString().substring(0, 8))
                .param("cid", clientId).param("res", RESOURCE_URI).update();
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String pubKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String keyId = "ok_vp_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("INSERT INTO oauth_signing_key (key_id, public_key, key_state, created_at) VALUES (:kid, :pub, 'VERIFY_ONLY', :ts)")
                .param("kid", keyId).param("pub", pubKey).param("ts", Timestamp.from(clock.instant().minusSeconds(60)))
                .update();
        jdbc.sql("INSERT INTO oauth_key_request (id, requested_by, requested_at, fulfilled_at, new_key_id, note) VALUES (:id, :by, :ts, NULL, NULL, :note)")
                .param("id", "okr_vp_" + UUID.randomUUID().toString().substring(0, 8))
                .param("by", "token:owner").param("ts", Timestamp.from(clock.instant()))
                .param("note", "Quarterly signing key rotation request for viewport verification").update();

        // Seed 15.4.0 Work rules: published rule, staged draft, ACK, issue violation, decided proposal, shared rule set
        RuleSetView projectSet = workRulesRead.findProjectSet(project.project());
        seeds.stageDraft(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("BEFORE_COMPLETE"), "ALL", "QUALITY", null, null, null, 10,
                "Enforce responsive adaptive tables on every screen",
                "Every non-matrix table must adapt cleanly across compact, medium, and desktop viewports."));
        workRulePublish.publishAsOwner(projectSet.setCode(), "Initial viewport matrix rule publish", null,
                TestOwners.OWNER);
        seeds.stageDraft(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "AUTHOR", "DOCS", null, null, null, 20,
                "Keep staged draft publish preview table compact",
                "Staged draft row ensuring publish preview table renders with real data."));
        RulesSnapshot ruleSnap = workRulesRead.readRules(project.project(), null, null, true, null, "json", "en");
        workRuleWrites.ack(Seeds.AUTHOR, new RulesAckCommand(UUID.randomUUID().toString(), project.project(),
                ruleSnap.rulesRev(), ruleSnap.rulesSha256()));
        links.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), "issue_rule", issueId,
                projectSet.setCode() + "-R-0001", Seeds.REASON, false));
        String proposer = "codex:vp-prop-" + UUID.randomUUID().toString().substring(0, 6);
        grants.grant(new GrantCommand(proposer, project.project(), List.of("rule_propose"), null, null),
                TestOwners.OWNER);
        var prop = workRuleWrites.propose(proposer, new RuleProposeCommand(UUID.randomUUID().toString(),
                project.project(), projectSet.setCode(), "ADD", null, "Decided matrix proposal",
                "Proposal body text for decided proposals table.", "SHOULD", List.of("GENERAL"), "ALL", "PROCESS",
                null, null, null, "Seeding decided proposal row"));
        workRuleDrafts.decideProposalAsOwner(projectSet.setCode(), prop.proposalId(), false, "Rejected to populate decided table", 0L,
                seeds.shownDraftRev(projectSet.setCode()), TestOwners.OWNER);
        String sharedRuleSetCode = "SHVP" + project.code().replaceAll("[^A-Z0-9]", "");
        workRuleSets.addSharedSet(sharedRuleSetCode, "Shared Viewport Standards", TestOwners.OWNER);
        seeds.stageDraft(sharedRuleSetCode, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "SECURITY", null, null, null, 10,
                "Shared security rule for responsive matrix",
                "Shared set rule body verifying /rule-sets and revisions tables."));
        workRulePublish.publishAsOwner(sharedRuleSetCode, "Publish shared viewport standards", null, TestOwners.OWNER);
        workRuleSets.linkSharedSet(project.project(), sharedRuleSetCode, null, TestOwners.OWNER);

        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk".getBytes(StandardCharsets.US_ASCII));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        String consentPath = UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "vp-state")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", RESOURCE_URI)
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();

        return new SeededData(project, milestoneId, issueId, specId, taskId, adrId, deliverableId,
                verificationId, consentPath, testCaseId, runResult.runId(), sharedRuleSetCode);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
