// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.Paging;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.ConsolePages;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ReviewGuidelineService;
import org.veridger.application.attachment.AttachmentStore;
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
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.PartInput;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;
import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.DevToolsBrowser.Device;
import org.veridger.testing.browser.TestBrowser;
import org.veridger.testplatform.database.StoredRows;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;

/**
 * The pages of the console in a real browser, as a phone, a tablet and a desktop show them: what only the layout of a browser can
 * tell. Every page has to fit each window of its devices in both themes: nothing scrolls sideways, no text is cut, every link and
 * control is large enough for the pointer, every text stands out from its ground, and the content security policy is never broken.
 * What a page says and does is tested with its components (frontend/test).
 */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class PagesInTheBrowserTest {

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";

    /** The least width that the screen gives a column. */
    private static final double NARROWEST_COLUMN = 56;

    /** The words and controls of a table that reach past the right edge of their cell, one in a line. */
    private static final String OUT_OF_ITS_CELL = """
            [...document.querySelectorAll('tbody td')].filter((cell) => cell.checkVisibility()).flatMap((cell) => {
              const edge = cell.getBoundingClientRect().right + 1;
              const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
              const shown = [...cell.querySelectorAll('button, a, svg')].map((el) => [el.getBoundingClientRect(), el.tagName]);
              for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                const range = document.createRange();
                range.selectNodeContents(node);
                // a text that ends in an ellipsis says that it is cut
                if (getComputedStyle(node.parentElement).textOverflow !== 'ellipsis') {
                  shown.push(...[...range.getClientRects()].map((rect) => [rect, node.textContent]));
                }
              }
              return shown.filter(([rect]) => rect.width > 0 && rect.right > edge)
                  .map(([rect, what]) => what + ' (' + Math.round(rect.right - edge) + 'px)');
            }).join('\\n')""";

    /**
     * The function {@code wordsAndColumns()}: what a reader of the text and of the lists sees as broken. A word is a run of
     * Latin or Hangul letters, the scripts that are written with spaces, and stays on one line. A run of characters without a
     * space that has a digit, {@code _ @ = \\}, a dot or a slash between letters, or {@code ://}, is an identifier, an address
     * or a hash, which may break anywhere, as may more than 20 letters in a row, a word that is longer than a line at least ten
     * times its font size wide and a name that a card cuts to one line. A heading of a list stands over its values: at their
     * left edge, or at their right edge in a column that ends there. A row of a list with no part opened is not higher than a
     * few lines, and a button does not stay on the screen while the fields of its form are folded away. For the body of a
     * function.
     */
    private static final String WORDS_AND_COLUMNS = """
            const wordsAndColumns = () => {
              const found = [];
              const shown = (el) => el.checkVisibility({ visibilityProperty: true });
              const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
              const range = document.createRange();
              for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                const parent = node.parentElement;
                if (!shown(parent) || parent.offsetWidth === 1
                    || parent.closest(".sr-only, script, style, template, option, pre, code, .line-clamp-1")) continue;
                range.selectNodeContents(node);
                if (range.getClientRects().length < 2) continue;
                for (const token of node.data.matchAll(/\\S+/g)) {
                  if (/[\\p{N}_@=\\\\]|:\\/\\/|\\p{L}[./]\\p{L}/u.test(token[0])) continue;
                  for (const word of token[0].matchAll(/[\\p{Script=Latin}\\p{Script=Hangul}]{2,}/gu)) {
                    if (word[0].length > 20) continue;
                    range.setStart(node, token.index + word.index);
                    range.setEnd(node, token.index + word.index + word[0].length);
                    const pieces = [...range.getClientRects()].filter((r) => r.width > 0);
                    if (new Set(pieces.map((r) => Math.round(r.top))).size < 2) continue;
                    // a word that is longer than a line breaks, unless the line itself is only a few characters wide
                    let block = parent;
                    while (getComputedStyle(block).display === "inline") block = block.parentElement;
                    const style = getComputedStyle(block);
                    const line = block.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight);
                    const long = pieces.reduce((sum, r) => sum + r.width, 0) > line && line >= 10 * parseFloat(style.fontSize);
                    if (!long) found.push("a word broken in the middle: " + word[0] + " in " + parent.cloneNode(false).outerHTML);
                  }
                }
              }
              // the left and the right edge of what an element shows, without what only a screen reader tells
              const edges = (el) => {
                const boxes = [];
                const texts = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
                for (let node = texts.nextNode(); node; node = texts.nextNode()) {
                  if (!node.data.trim() || !shown(node.parentElement) || node.parentElement.closest(".sr-only")) continue;
                  range.selectNodeContents(node);
                  boxes.push(...range.getClientRects());
                }
                for (const child of el.querySelectorAll("svg, input, button, a, [aria-hidden]")) {
                  if (shown(child) && !child.closest(".sr-only")) boxes.push(child.getBoundingClientRect());
                }
                const wide = boxes.filter((box) => box.width > 0);
                return wide.length && [Math.min(...wide.map((box) => box.left)), Math.max(...wide.map((box) => box.right))];
              };
              for (const table of document.querySelectorAll("table:has(th[data-column])")) {
                if (!shown(table)) continue;
                const rows = [...table.tBodies[0].rows];
                for (const head of table.querySelectorAll("th[data-column]")) {
                  const side = getComputedStyle(head).textAlign === "right" ? 1 : 0;
                  const title = edges(head.querySelector("[data-head]"));
                  const value = rows.map((row) => edges(row.cells[head.cellIndex])).find(Boolean);
                  // a badge or a button keeps a few pixels between its edge and its words
                  if (title && value && Math.abs(title[side] - value[side]) > 12) {
                    found.push("the heading " + head.dataset.column + " stands " + Math.round(Math.abs(title[side] - value[side]))
                        + " beside its values");
                  }
                }
                for (const row of rows) {
                  // a part of a row that the person opened makes it as high as what it shows
                  const opened = row.querySelector("details[open], button[aria-expanded=true]:not([aria-haspopup])");
                  if (row.offsetHeight > 160 && !opened) found.push("a row of " + row.offsetHeight + " pixels: " + row.textContent.slice(0, 40));
                }
              }
              for (const button of document.querySelectorAll("button, input[type=submit]")) {
                if (button.type === "submit" && shown(button) && button.form?.closest("details:not([open])")
                    && !button.closest("details:not([open])")) {
                  found.push("a button of a folded form: " + button.textContent);
                }
              }
              return found;
            };
            """;

    /** The windows of a device in which its pages are looked at: the ones that most people have. */
    private record Windows(Device device, List<int[]> sizes) {
    }

    /** The widest window of a desktop, on the other side of its layout steps from the one that most have. */
    private static final int[] WIDEST = {3440, 1440};

    private static final List<Windows> DEVICES = List.of(
            new Windows(Device.PHONE, List.of(new int[] {360, 800}, new int[] {384, 832}, new int[] {390, 844}, new int[] {412, 892},
                    new int[] {414, 896}, new int[] {440, 956}, new int[] {320, 568})),
            new Windows(Device.TABLET, List.of(new int[] {753, 1205}, new int[] {768, 1024}, new int[] {800, 1280}, new int[] {810, 1080},
                    new int[] {820, 1180}, new int[] {1180, 820}, new int[] {1280, 800})),
            // the last one is a window of 1280 by 800 at a zoom of 200%
            new Windows(Device.DESKTOP, List.of(new int[] {1366, 768}, new int[] {1600, 900}, new int[] {1920, 1080},
                    new int[] {1920, 1200}, new int[] {2560, 1440}, WIDEST, new int[] {640, 400})));

    /**
     * The function {@code cutText(root, right)}: the texts shown in {@code root} that a person cannot read to their end,
     * because they reach past {@code right} or an element up to {@code root} cuts them off. A text that can be scrolled to is
     * readable, and so is one shortened on purpose by an element inside {@code root} (an ellipsis, a number of lines or a faded edge) when a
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
                if (parent.closest(".sr-only, script, style, template, option") || parent.offsetWidth === 1) continue;
                let forReaders = false; // in a box of one pixel, which only a screen reader tells
                for (let el = parent; el && el !== root; el = el.parentElement) {
                  forReaders ||= el.offsetWidth === 1 && el.offsetHeight === 1 && getComputedStyle(el).position === "absolute";
                }
                if (forReaders) continue;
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
                      && (style.textOverflow === "ellipsis" || style.webkitLineClamp !== "none" || style.maskImage !== "none");
                  // the link or button may be around the text or be it; the button that copies a text stands beside it, with the
                  // word about the copy after it; the button that shows the whole text stands after it
                  const next = el.nextElementSibling;
                  const reached = el.closest("a[href], button, summary") || el.querySelector(":scope > a[href], :scope > button")
                      || el.parentElement.querySelector(":scope > span > button + output")
                      || next?.matches("button[aria-expanded]") || next?.querySelector(":scope > button[aria-expanded]");
                  if (scrolls || shortened && reached) { readable = true; break; }
                  if (style.display !== "inline" && ["hidden", "clip"].includes(style.overflowX)) {
                    over = Math.max(over, end - box.right);
                  }
                  if (style.display !== "inline" && ["hidden", "clip"].includes(style.overflowY)) {
                    over = Math.max(over, bottom - box.bottom - 3);
                  }
                  // what is fixed in the window is not cut off by the boxes around it
                  if (el === root || style.position === "fixed") break;
                }
                if (!readable) { over = Math.max(over, end - right); }
                if (over > 1.5) {
                  cut.push(node.data.trim().slice(0, 40) + "(over=" + Math.round(over) + ") in "
                      + parent.outerHTML.replace(/\\s+/g, " ").slice(0, 120));
                }
              }
              return cut;
            };
            """;

    /**
     * The function {@code smallTargets(least)}: the links and controls of the page that are smaller than {@code least} in either
     * direction. A click on its label ticks a box, so the label is the target of the box. A link in a sentence has the height of
     * its line (WCAG 2.2, 2.5.8). The edge of a column needs only the 24 pixels of that rule: the column settings beside it set the
     * same width with controls of the full size. For the body of a function.
     */
    private static final String SMALL_TARGETS = """
            const smallTargets = (least) => {
              const inSentence = (el) => {
                if (!el.matches("a") || getComputedStyle(el).display !== "inline") return false;
                let block = el.parentElement;
                while (getComputedStyle(block).display === "inline") block = block.parentElement;
                const rest = block.cloneNode(true);
                for (const other of rest.querySelectorAll("a, button, .sr-only")) other.remove();
                return /[\\p{L}\\p{N}]/u.test(rest.textContent);
              };
              const small = [];
              for (const el of document.querySelectorAll("a[href], button, summary, select, textarea, input:not([type=hidden]), "
                  + "[role=menuitem], [tabindex='0']:is([role], fieldset):not([role=region])")) {
                if (!el.checkVisibility({ visibilityProperty: true }) || el.closest(".sr-only")) continue;
                const box = el.matches("[type=checkbox], [type=radio]") && el.labels[0] || el;
                const rect = box.getBoundingClientRect();
                if (rect.width === 0 || rect.height === 0 || inSentence(el)) continue;
                const size = el.matches("th[data-column] input[type=range]") ? Math.min(least, 24) : least;
                if (rect.height < size - 0.5 || rect.width < size - 0.5) {
                  small.push(el.outerHTML.replace(/\\s+/g, " ").slice(0, 100) + " " + Math.round(rect.width) + "x"
                      + Math.round(rect.height));
                }
              }
              return small;
            };
            """;

    /** What does not fit the window; the arguments are the least size of a target and the least size of the text of a field. */
    private static final String LAYOUT_SCRIPT = """
            ((least, leastText) => {
            """ + CUT_TEXT + SMALL_TARGETS + WORDS_AND_COLUMNS + """
              const problems = wordsAndColumns();
              const width = document.documentElement.clientWidth;
              const over = document.documentElement.scrollWidth - width;
              if (over > 0) {
                const wide = [...document.querySelectorAll("body *")].filter((el) => el.checkVisibility()
                    && el.getBoundingClientRect().right > width + 1).map((el) => el.outerHTML.slice(0, 90));
                problems.push("the page scrolls sideways by " + over + ": " + wide.slice(0, 3).join(" | "));
              }
              for (const table of document.querySelectorAll("table:has(th[data-column])")) {
                const hidden = table.offsetWidth - table.parentElement.clientWidth;
                if (table.checkVisibility() && hidden > 0) { problems.push("the list " + table.caption.textContent + " is wider than its \
              box by " + hidden); }
              }
              for (const text of cutText(document.body, width)) { problems.push("cut: " + text); }
              for (const target of smallTargets(least)) { problems.push("small target: " + target); }
              // a range, the edge of a column, shows no text
              for (const field of document.querySelectorAll("input:not([type=hidden], [type=checkbox], [type=radio], [type=range]), \
              select, textarea")) {
                const size = parseFloat(getComputedStyle(field).fontSize);
                if (field.checkVisibility() && size < leastText) { problems.push("small text in " + (field.name || field.id) + ": " + \
              size); }
                if (field.placeholder && !field.value && field.tagName === "INPUT" && getComputedStyle(field).textOverflow !== "ellipsis") {
                  problems.push("a placeholder that is cut in a letter: " + field.placeholder);
                }
              }
              for (const time of document.querySelectorAll("main time")) {
                const lines = new Set([...time.getClientRects()].map((r) => Math.round(r.top)));
                if (time.checkVisibility() && lines.size > 2) { problems.push("a time in " + lines.size + " lines: " + time.textContent); }
              }
              for (const el of document.querySelectorAll("a[href], button, select, summary, th[data-column] input[type=range]")) {
                const usable = !el.disabled && el.getAttribute("aria-disabled") !== "true";
                // the edge of a column is dragged, not pressed; the pointer is on the element around its input
                const edge = el.matches("input[type=range]");
                const pointer = edge ? "col-resize" : "pointer";
                if (el.checkVisibility() && usable !== (getComputedStyle(edge ? el.parentElement : el).cursor === pointer)) {
                  problems.push("cursor " + getComputedStyle(edge ? el.parentElement : el).cursor + ": " + el.outerHTML.slice(0, 100));
                }
              }
              return problems;
            })(%d, %d)""";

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
              // whatever form a style names its color in, a pixel of a canvas tells it in red, green and blue
              const pixel = document.createElement("canvas").getContext("2d", { willReadFrequently: true });
              const known = new Map();
              const parseColor = (raw) => {
                if (!known.has(raw)) {
                  pixel.clearRect(0, 0, 1, 1);
                  pixel.fillStyle = raw;
                  pixel.fillRect(0, 0, 1, 1);
                  const [r, g, b, a] = pixel.getImageData(0, 0, 1, 1).data;
                  known.set(raw, { r, g, b, a: a / 255 });
                }
                return known.get(raw);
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
              const canvasBg = { r: 255, g: 255, b: 255, a: 1 };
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
                if (el.closest(".sr-only, [hidden], dialog:not([open]), script, style, template, option, :disabled, \
            [aria-disabled='true']")) continue;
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
                  pushProblem(theme + " text-contrast: " + describe(el)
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
              for (const field of document.querySelectorAll("input, select, textarea")) {
                if (field.type === "hidden" || field.type === "checkbox" || field.type === "radio") continue;
                if (field.closest(".sr-only, [hidden], dialog:not([open]), details:not([open])")) continue;
                // the select under the drawn choice of a filter is there for the pointer and the keyboard alone
                if (opacityOf(field) === 0) continue;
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

    /** With larger text: what scrolls sideways or is cut, and a list that scrolls without the button of its columns in sight. */
    private static final String LARGE_TEXT_SCRIPT = """
            (() => {
            """ + CUT_TEXT + """
              const problems = [];
              const width = document.documentElement.clientWidth;
              const over = document.documentElement.scrollWidth - width;
              if (over > 0) {
                const wide = [...document.querySelectorAll("body *")].filter((el) => el.checkVisibility()
                    && el.getBoundingClientRect().right > width + 1).map((el) => el.outerHTML.slice(0, 90));
                problems.push("the page scrolls sideways by " + over + ": " + wide.slice(0, 3).join(" | "));
              }
              for (const text of cutText(document.body, width)) { problems.push("cut: " + text); }
              for (const table of document.querySelectorAll("table")) {
                const button = table.parentElement.querySelector("button[data-nodrag][aria-haspopup]");
                const box = table.parentElement.getBoundingClientRect();
                if (!table.checkVisibility() || table.offsetWidth <= table.parentElement.clientWidth) continue;
                const at = button?.getBoundingClientRect();
                if (!at || at.left < box.left - 1 || at.right > box.right + 1) {
                  problems.push("the button of the columns of " + table.caption.textContent + " is out of sight");
                }
              }
              return problems;
            })()""";

    /** Whether the element that a selector finds is inside of the window, and no text in it is cut. */
    private static final String INSIDE_SCRIPT = """
            (() => {
            """ + CUT_TEXT + """
              const shown = document.querySelector("%s");
              const box = shown.getBoundingClientRect();
              const problems = cutText(shown, box.right).map((text) => "cut: " + text);
              if (box.left < 0 || box.top < 0 || box.right > innerWidth + 0.5 || box.bottom > innerHeight + 0.5) {
                problems.push([box.left, box.top, box.right, box.bottom].map(Math.round).join(","));
              }
              return problems;
            })()""";

    /** Whether the current link of a navigation, by its place among them, looks different from the link beside it. */
    private static final String CURRENT_SCRIPT = """
            (() => {
              const problems = [];
              const one = [...document.querySelectorAll("nav a[aria-current=page]")].filter((el) => el.checkVisibility())[%d];
              const other = [...one.closest("nav").querySelectorAll("a:not([aria-current])")].find((el) => el.checkVisibility());
              const forced = matchMedia("(forced-colors: active)").matches;
              const look = (el) => {
                const style = getComputedStyle(el);
                return [style.backgroundColor, ...(forced ? [] : [style.borderBottomColor, style.boxShadow, style.color])].join();
              };
              if (look(one) === look(other)) { problems.push("looks like the others: " + one.outerHTML.slice(0, 100)); }
              one.focus({ focusVisible: true });
              const ring = getComputedStyle(one);
              if (ring.outlineStyle === "none" || parseFloat(ring.outlineWidth) < 2) { problems.push("no ring: " + one.outerHTML.slice(0, \
            100)); }
              return problems;
            })()""";

    /** The number of sessions of the permission page that are whole on the screen. */
    private static final String SESSIONS_ON_SCREEN = """
            new Set([...document.querySelectorAll("main a[href*='session=']")]
              .filter((one) => one.checkVisibility() && one.getBoundingClientRect().bottom <= innerHeight).map((one) => one.href)).size""";

    /** The popups that lie over a page. */
    private static final String OVERLAY = "[role=dialog], [role=alertdialog], [role=menu]";

    /**
     * The function {@code overlays()}, the popups on the screen with the topmost one last, and {@code openers()}, what can be
     * pressed to open a part of the topmost one, or of the page when there is none: its tabs, its buttons and the items of a menu.
     * Folds are opened on the way. A button that sends a form is left out, and so is one named after what it destroys or sends,
     * unless it says that it opens a popup. The rows of one list are alike, so their buttons have one key for all rows; what
     * stands in the navigation is alike on every page, and its key starts with {@code nav:}. For the body of a function.
     */
    private static final String OPENERS = """
            const overlays = () => [...document.querySelectorAll("%s")]
                .filter((one) => one.checkVisibility({ visibilityProperty: true }) && !one.hasAttribute("data-ending-style"));
            const plain = (text) => (text ?? "").trim().replace(/\\s+/g, " ").replace(/\\d+/g, "#").slice(0, 60);
            const openers = () => {
              for (const fold of document.querySelectorAll("main details, [role=dialog] details")) fold.open = true;
              const top = overlays().at(-1);
              const within = top ? top.getAttribute("role") + " "
                  + plain(top.getAttribute("aria-label") ?? document.getElementById(top.getAttribute("aria-labelledby"))?.textContent) + \
            "/" : "";
              const found = [];
              for (const el of (top ?? document.body).querySelectorAll("button, [role=tab], [role=menuitem]:not(a)")) {
                if (!el.checkVisibility({ visibilityProperty: true }) || el.closest("[inert], .sr-only")) continue;
                if (el.disabled || el.getAttribute("aria-disabled") === "true" || el.type === "submit" && el.form) continue;
                const tab = el.getAttribute("role") === "tab";
                if (tab && el.getAttribute("aria-selected") === "true") continue;
                const popup = el.getAttribute("aria-haspopup") ?? "";
                const name = plain(el.getAttribute("aria-label") || el.innerText);
                if (!tab && !popup && /\\b(sign out|log ?out)\\b|로그아웃/i.test(name)) continue;
                const row = el.closest("tbody tr, ul[aria-label] > li");
                const list = row?.parentElement.closest("table, ul");
                const key = row
                    ? "row of " + plain(list.getAttribute("aria-label") ?? list.caption?.textContent) + " " + popup + " "
                        + [...row.querySelectorAll("button")].indexOf(el)
                    : (!top && el.closest("nav, aside") ? "nav:" : "") + name + " " + (el.getAttribute("role") ?? "") + " " + popup;
                found.push({ el, key: within + key, declares: tab || popup !== "" });
              }
              return found;
            };
            """.formatted(OVERLAY);

    private static final String OPENERS_SCRIPT = """
            (() => {
            """ + OPENERS + """
              return openers().map(({ key, declares }) => ({ key, declares }));
            })()""";

    /**
     * What can be opened in the state as it is, and the mark of that state: what a person sees and what the browser keeps.
     * The folds that were shut are shut again.
     */
    private static final String STATE_SCRIPT = """
            (() => {
            """ + OPENERS + """
              const shut = [...document.querySelectorAll("details:not([open])")];
              const keys = openers().map(({ key }) => key);
              const told = ["aria-selected", "aria-expanded", "aria-checked", "aria-pressed", "aria-sort", "aria-disabled", "disabled"];
              const mark = JSON.stringify([location.href, Boolean(window.__blocked), keys, overlays().length, document.body.innerText,
                  [...document.querySelectorAll(told.map((name) => "[" + name + "]").join())]
                      .map((el) => told.map((name) => el.getAttribute(name)).join()),
                  [...document.querySelectorAll("input, select, textarea")].map((field) => [field.value, field.checked]),
                  { ...localStorage }, { ...sessionStorage }]);
              for (const fold of shut) fold.open = false;
              return { keys, mark };
            })()""";

    /** Presses the opener with the key and remembers what was open and chosen before; false when it is not there. */
    private static final String PRESS_SCRIPT = """
            ((key, depth) => {
            """ + OPENERS + """
              const found = openers().find((one) => one.key === key);
              if (!found) return false;
              for (const one of overlays()) one.dataset.before = "true";
              for (const one of document.querySelectorAll("[data-walk='" + depth + "'], [data-walk-back='" + depth + "']")) {
                delete one.dataset.walk;
                delete one.dataset.walkBack;
              }
              const chosen = found.el.closest("[role=tablist]")?.querySelector("[role=tab][aria-selected=true]");
              if (chosen) chosen.dataset.walkBack = depth;
              found.el.dataset.walk = depth;
              window.__pressed = found.el;
              found.el.scrollIntoView({ block: "center" });
              found.el.click();
              return true;
            })(%s, %d)""";

    /** What the last press opened: a menu, a popup window, a tab, a fold, or nothing. */
    private static final String OUTCOME_SCRIPT = """
            ((depth) => {
            """ + OPENERS + """
              const fresh = overlays().filter((one) => !one.dataset.before).at(-1);
              if (fresh) {
                fresh.dataset.depth = depth;
                return fresh.getAttribute("role") === "menu" ? "menu" : "dialog";
              }
              const pressed = window.__pressed;
              if (pressed.getAttribute("role") === "tab") return pressed.getAttribute("aria-selected") === "true" ? "tab" : "nothing";
              return pressed.getAttribute("aria-expanded") === "true" && !pressed.hasAttribute("aria-haspopup") ? "fold" : "nothing";
            })(%d)""";

    /** Whether the popup on top is the one that the press of the depth opened. */
    private static final String TOP_SCRIPT = """
            ((depth) => {
            """ + OPENERS + """
              return overlays().at(-1)?.dataset.depth === String(depth);
            })(%d)""";

    /** Chooses the tab that was chosen before the press of the depth, or shuts the fold that it opened. */
    private static final String BACK_SCRIPT = """
            ((depth) => {
              const back = document.querySelector("[data-walk-back='" + depth + "']")
                  ?? document.querySelector("[data-walk='" + depth + "'][aria-expanded=true]");
              back?.click();
              return true;
            })(%d)""";

    private static final String RESTORE_SCRIPT = """
            (() => {
              if (window.__theme === undefined) delete document.documentElement.dataset.theme;
              else document.documentElement.dataset.theme = window.__theme;
              document.activeElement?.blur();
              scrollTo(0, 0);
              return true;
            })()""";

    /** Waits for two frames and for every animation that ends, such as a popup that fades in. */
    private static final String STILL_SCRIPT = """
            new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(() => Promise.allSettled(document.getAnimations()
                .filter((one) => one.effect.getComputedTiming().endTime !== Infinity).map((one) => one.finished))\
            .then(() => done(true)))))""";

    /** Keeps a press from changing the records: no request but a read leaves the page, and no form is sent. */
    private static final String READ_ONLY_SCRIPT = """
            (() => {
              window.__theme = document.documentElement.dataset.theme;
              window.__blocked = false;
              const reads = (method) => /^(get|head)$/i.test(method);
              const { open, send } = XMLHttpRequest.prototype;
              XMLHttpRequest.prototype.open = function (method, ...rest) { this.writes = !reads(method); return open.call(this, method, \
            ...rest); };
              XMLHttpRequest.prototype.send = function (body) { if (this.writes) window.__blocked = true; else send.call(this, body); };
              const get = window.fetch;
              window.fetch = (input, init) => reads(init?.method ?? input.method ?? "GET") ? get.call(window, input, init)
                  : (window.__blocked = true, new Promise(() => {}));
              HTMLFormElement.prototype.submit = () => {};
              addEventListener("submit", (event) => event.preventDefault(), true);
              return true;
            })()""";

    /**
     * The texts and controls that something else lies over, so that a person cannot read or press them: the element at a point
     * of theirs is neither they, what holds them, nor what they hold. Looked at are those of the topmost popup, or of the page when
     * there is none. Meant to lie over others is a popup alone: a bar that is fixed or sticks leaves room for what is scrolled to
     * the middle of the window. What is not seen (the select under a drawn choice) hides nothing. The points are at a quarter,
     * the middle and three quarters of the width: the middle
     * alone misses a neighbour over one end, and a point at an edge falls on the border of the next one. What is left of a box
     * under 4 pixels is a remainder of clipping, not something to read or press.
     */
    private static final String OVERLAP_SCRIPT = """
            (() => {
              // the part of a rect of el that is in the window and not clipped by a box around it
              const seen = (el, rect) => {
                let { left, top, right, bottom } = rect;
                left = Math.max(left, 0);
                top = Math.max(top, 0);
                right = Math.min(right, document.documentElement.clientWidth);
                bottom = Math.min(bottom, innerHeight);
                for (let box = el; box && box !== document.body; box = box.parentElement) {
                  const style = getComputedStyle(box);
                  if (style.display !== "inline" && (style.overflowX !== "visible" || style.overflowY !== "visible")) {
                    const around = box.getBoundingClientRect();
                    left = Math.max(left, around.left);
                    top = Math.max(top, around.top);
                    right = Math.min(right, around.right);
                    bottom = Math.min(bottom, around.bottom);
                  }
                  if (style.position === "fixed") break;
                }
                return { left, top, width: right - left, height: bottom - top };
              };
              // beside the text of a field its padding holds what belongs to it, such as the button that empties it
              const written = (el) => {
                const rect = el.getBoundingClientRect();
                const style = getComputedStyle(el);
                return { left: rect.left + parseFloat(style.paddingLeft), right: rect.right - parseFloat(style.paddingRight),
                  top: rect.top, bottom: rect.bottom };
              };
              const root = [...document.querySelectorAll("%s")].filter((one) => one.checkVisibility({ visibilityProperty: true })).at(-1)
                  ?? document.body;
              const targets = [];
              const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
              for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                if (!node.data.trim()) continue;
                const range = document.createRange();
                range.selectNodeContents(node);
                targets.push({ el: node.parentElement, name: node.data.trim().slice(0, 40), rects: () => [...range.getClientRects()] });
              }
              for (const el of root.querySelectorAll("a[href], button, input:not([type=hidden], [type=range]), select, textarea, \
            summary")) {
                const field = el.matches("input:not([type=checkbox], [type=radio]), select, textarea");
                targets.push({ el, name: el.outerHTML.replace(/\\s+/g, " ").slice(0, 100),
                  rects: () => field ? [written(el)] : [...el.getClientRects()] });
              }
              const problems = new Set();
              for (const { el, name, rects } of targets) {
                if (!el.checkVisibility({ visibilityProperty: true, opacityProperty: true }) || el.closest(".sr-only, script, style, \
            option")
                    || el.offsetWidth === 1 || getComputedStyle(el).pointerEvents === "none") continue;
                el.scrollIntoView({ block: "center", inline: "center" });
                for (let line = 0; line < rects().length; line++) {
                  // a text of many lines is read line by line: each is brought between the bars before it is looked at
                  const middle = () => (rects()[line].top + rects()[line].bottom) / 2;
                  scrollBy(0, middle() - innerHeight / 2);
                  const part = seen(el, rects()[line]);
                  if (part.width < 4 || part.height < 4) continue;
                  for (const at of [0.25, 0.5, 0.75]) {
                    const hit = document.elementFromPoint(part.left + part.width * at, part.top + part.height / 2);
                    if (!hit || el.contains(hit) || hit.contains(el) || !hit.checkVisibility({ opacityProperty: true })) continue;
                    const label = hit.closest("label");
                    if (label && (label.control === el || label.contains(el))) continue;
                    const layer = hit.closest("%s");
                    if (layer && !layer.contains(el)) continue;
                    // with large text a table is scrolled sideways, and what is under its fixed column is scrolled out from under it
                    const stuck = hit.closest("td, th");
                    if (stuck && parseFloat(getComputedStyle(document.documentElement).fontSize) >= 32
                        && getComputedStyle(stuck).position === "sticky" && stuck.closest("table") === el.closest("table")
                        && stuck.closest("table").parentElement.scrollWidth > stuck.closest("table").parentElement.clientWidth) continue;
                    problems.add("covered: " + name + " under " + hit.outerHTML.replace(/\\s+/g, " ").slice(0, 100));
                  }
                }
              }
              scrollTo(0, 0);
              return [...problems].slice(0, 20);
            })()""".formatted(OVERLAY, OVERLAY);

    /**
     * What the last press of the Tab key reached. The walk ends when it leaves the page or comes back to its first stop; coming
     * back to any other stop means that the key cannot get past a part of the page.
     */
    private static final String TAB_STEP_SCRIPT = """
            (() => {
              const reached = window.__tabbed ??= new Set();
              const el = document.activeElement;
              if (!el || el === document.body || el === reached.values().next().value) return { end: true, reached: reached.size };
              if (reached.has(el)) return { end: true, reached: reached.size, trapped: el.outerHTML.replace(/\\s+/g, " ").slice(0, 120) };
              reached.add(el);
              const barOf = (one) => {
                while (one && !["fixed", "sticky"].includes(getComputedStyle(one).position)) one = one.parentElement;
                return one;
              };
              const box = el.getBoundingClientRect();
              // of a part that is higher than the window, the middle of what is in it
              const middle = box.height < innerHeight ? (box.top + box.bottom) / 2
                : (Math.max(box.top, 0) + Math.min(box.bottom, innerHeight)) / 2;
              const bar = barOf(document.elementFromPoint(box.left + box.width / 2, middle));
              const hidden = box.bottom <= 0 || box.top >= innerHeight || box.right <= 0 || box.left >= innerWidth
                || bar && !bar.contains(el) && !el.contains(bar);
              return { end: false, hidden: hidden ? [el.outerHTML.replace(/\\s+/g, " ").slice(0, 120)] : [] };
            })()""";

    /** The page that sends the browser back to the app does so as it opens; here it stays, to be looked at. */
    private static final String STAY_ON_THE_READY_PAGE = """
            if (location.pathname === "/oauth/authorize/ready") {
              navigation.addEventListener("navigate", (event) => { if (event.cancelable) event.preventDefault(); });
            }""";

    /** The checker of accessibility rules of the frontend's packages; tests run in the folder of the module. */
    private static final Path AXE = Path.of("frontend/node_modules/axe-core/axe.min.js");

    /** What breaks a rule of WCAG 2.2 up to level AA, as axe finds it; the argument names the theme. */
    private static final String AXE_SCRIPT = """
            ((theme) => axe.run(document, {
              runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"] },
              resultTypes: ["violations"]
            }).then((result) => result.violations.flatMap((rule) => rule.nodes.map((node) =>
              (rule.id === "color-contrast" ? theme + " " : "") + "axe " + rule.id + ": " + node.target.join(" ")))))(%s)""";

    @LocalServerPort
    private int port;

    private final Seeds seeds;

    private final ProjectService projects;

    private final AdrService adrs;

    private final RecordDeliverableService deliverables;

    private final RecordVerificationService verifications;

    private final ReviewGuidelineService guidelines;

    private final OAuthAdminService oauthAdmin;

    private final GrantService grants;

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

    private final SaveService saves;

    private final ItemStatusService statuses;

    private final AttachmentStore attachmentStore;

    private final TestSql jdbc;

    private final Clock clock;

    /** The browser of the English pages. */
    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1440, 900);

    /** The records of {@link #records}, from the first test that opens them on. */
    private @Nullable SeededData seeded;

    /** What the pages show, made once: the tests that open them find the records by their ids. */
    private synchronized SeededData records() throws Exception {
        if (seeded == null) {
            seeded = seedAllScreens();
        }
        return seeded;
    }

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    private static Map<String, String> pagesOf(SeededData data, String waiver) {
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
        screens.put("verifications-waiver", "/verifications?show=WAIVED&project=" + waiver);
        screens.put("verification-detail", "/verifications/" + encode(data.verificationId()));
        screens.put("adrs", "/adrs?project=" + data.project().project());
        screens.put("adr-detail", "/adrs/" + encode(data.adrId()));
        screens.put("history", "/history?project=" + data.project().project());
        screens.put("projects", "/projects");
        screens.put("project-attributes", "/project-attributes?project=" + data.project().project());
        screens.put("project-ci", "/projects/" + encode(data.project().project()) + "/ci");
        screens.put("codes", "/codes");
        screens.put("grants", "/grants");
        screens.put("grants-detail", "/grants?session=" + encode(Seeds.AUTHOR));
        screens.put("oauth", "/oauth");
        screens.put("oauth-keys", "/oauth?tab=keys");
        screens.put("oauth-ci", "/oauth?tab=ci");
        screens.put("oauth-audit", "/oauth?tab=audit");
        screens.put("oauth-consent", data.consentPath());
        screens.put("oauth-entry", data.entryPath());
        screens.put("oauth-ready", data.readyPath());
        screens.put("attachment-details", "/attachments/" + encode(data.attachmentId()) + "/details");
        screens.put("attachment-viewer", "/attachments/" + encode(data.attachmentId()) + "/view");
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

        return screens;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9774")
    @Test
    @DisplayName("the sign-in page fits every window of a phone, a tablet and a desktop for a visitor who is not signed in")
    void theSignInPageFitsEveryWindow() throws Exception {
        List<String> problems = new ArrayList<>();
        for (Windows windows : DEVICES) {
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                look(browser, windows, "/login", problems);
                watched(browser, "/login", problems);
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7863")
    @Test
    @DisplayName("every page of the console fits every window of a phone, a tablet and a desktop, with its folds closed and open, in the "
            + "light and in the dark theme, and breaks no rule of the content security policy; a time takes two "
            + "lines at most, and the pointer tells what can be pressed; the Tab key goes round each page and no bar hides what "
            + "has the focus")
    void everyPageFitsEveryWindow() throws Exception {
        assertThat(sideBySide(inHalves(pagesOf(records(), projectWithAWaiver()), this::lookAtAll))).isEmpty();
    }

    /** What is done with the pages on one device. */
    private interface OnDevice {
        List<String> with(Windows windows, List<Map.Entry<String, String>> pages) throws Exception;
    }

    /** Two pages of the browser for each device: most of the time a check waits for its page. */
    private static List<Callable<List<String>>> inHalves(Map<String, String> pages, OnDevice task) {
        List<Map.Entry<String, String>> all = List.copyOf(pages.entrySet());
        List<Callable<List<String>>> work = new ArrayList<>();
        for (Windows windows : DEVICES) {
            for (List<Map.Entry<String, String>> part : List.of(all.subList(0, all.size() / 2), all.subList(all.size() / 2, all.size()))) {
                work.add(() -> task.with(windows, part));
            }
        }
        return work;
    }

    private List<String> lookAtAll(Windows windows, List<Map.Entry<String, String>> pages) throws Exception {
        List<String> problems = new ArrayList<>();
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, windows.device());
            int[] first = windows.sizes().getFirst();
            for (Map.Entry<String, String> page : pages) {
                look(browser, windows, page.getValue(), problems);
                browser.open(base() + page.getValue(), first[0], first[1], windows.device());
                ConsolePages.drawn(browser);
                tabThrough(browser, page.getValue() + " on a " + windows.device(), problems);
                watched(browser, page.getKey(), problems);
            }
            look(browser, windows, "/no-such-page", problems);
        }
        return problems;
    }

    // One test for each device, with a tag of its own: they take most of the time of this class, and the CI runs each on a runner
    // of its own (-Pledger.test.openedParts in the build script).

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10670")
    @Test
    @Tag("opened-parts-phone")
    @DisplayName("every tab, popup window and menu of every page of the console, opened one by one on a phone, fits the window, "
            + "stands out in both themes, covers none of its own texts and controls and, like the page as it opens, breaks no rule "
            + "of WCAG 2.2 AA that axe can tell")
    void everyOpenedPartFitsTheWindowOfAPhone() throws Exception {
        verifyOpenedParts(Device.PHONE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10671")
    @Test
    @Tag("opened-parts-tablet")
    @DisplayName("every tab, popup window and menu of every page of the console, opened one by one on a tablet, fits the window, "
            + "stands out in both themes, covers none of its own texts and controls and, like the page as it opens, breaks no rule "
            + "of WCAG 2.2 AA that axe can tell")
    void everyOpenedPartFitsTheWindowOfATablet() throws Exception {
        verifyOpenedParts(Device.TABLET);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10665")
    @Test
    @Tag("opened-parts-desktop")
    @Execution(ExecutionMode.CONCURRENT)
    @DisplayName("every tab, popup window and menu of every page of the console, opened one by one on a desktop, fits the window, "
            + "stands out in both themes, covers none of its own texts and controls and, like the page as it opens, breaks no rule "
            + "of WCAG 2.2 AA that axe can tell")
    void everyOpenedPartFitsTheWindowOfADesktop() throws Exception {
        verifyOpenedParts(Device.DESKTOP);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10689")
    @Test
    @Tag("opened-parts-desktop")
    @Execution(ExecutionMode.CONCURRENT)
    @DisplayName("every tab, popup window and menu of every page of the console fits the window of a desktop in Korean and covers "
            + "none of its own texts and controls")
    void everyOpenedPartFitsTheWindowOfADesktopInKorean() throws Exception {
        try (DevToolsBrowser korean = DevToolsBrowser.start(chrome.folder().resolve("ko-opened"), 1440, 900, "ko-KR",
                "ko-KR,ko;q=0.9,en;q=0.5")) {
            verifyOpenedParts(Device.DESKTOP, () -> {
                DevToolsBrowser browser = korean.page(1440, 900);
                browser.setLanguage("ko-KR", "ko-KR,ko;q=0.9,en;q=0.5");
                return browser;
            }, (visit, where) -> {
                if (!"ko".equals(visit.evaluate("document.documentElement.lang").asString())) {
                    visit.problems().add(where + ": not in Korean");
                }
                inWindows(visit, where);
            });
        }
    }

    /** The pages of a device that are open at once: most of the time a check waits for its page. */
    private static final int PAGES_AT_ONCE = 6;

    /**
     * The part of the pages that the tests of the opened parts walk, as "number/count" with the number from one; all pages
     * without it. The CI walks each part on a runner of its own (-Pledger.test.openedPartsShard in the build script).
     */
    private static final String SHARD = System.getProperty("ledger.test.opened-parts-shard", "1/1");

    private void verifyOpenedParts(Device device) throws Exception {
        String axe = Files.readString(AXE);
        verifyOpenedParts(device, () -> chrome.get().page(1440, 900), (visit, where) -> lookAtShown(visit, where, axe));
    }

    /** Opens every part of every page in the browsers that {@code browsers} makes, and {@code look}s at each. */
    private void verifyOpenedParts(Device device, Callable<DevToolsBrowser> browsers, BiConsumer<Visit, String> look)
            throws Exception {
        Windows windows = DEVICES.stream().filter(one -> one.device() == device).findFirst().orElseThrow();
        Map<String, Integer> opened = new ConcurrentHashMap<>();
        Queue<String> without = new ConcurrentLinkedQueue<>();
        List<Map.Entry<String, String>> all = List.copyOf(pagesOf(records(), projectWithAWaiver()).entrySet());
        String[] shard = SHARD.split("/", 2);
        List<List<Map.Entry<String, String>>> shards = spread(all, Integer.parseInt(shard[1]));
        // the runners of the shards do not know of each other: each one checks that together they walk every page once
        assertThat(shards.stream().flatMap(List::stream).toList()).as("the pages of all shards")
                .containsExactlyInAnyOrderElementsOf(all);

        List<Map.Entry<String, String>> pages = shards.get(Integer.parseInt(shard[0]) - 1);
        // the browsers take the pages from one queue, and what the navigation opens is opened by one of them alone
        Queue<Map.Entry<String, String>> queue = new ConcurrentLinkedQueue<>(pages);
        Set<String> navigation = ConcurrentHashMap.newKeySet();
        List<String> problems = sideBySide(Stream.<Callable<List<String>>>generate(
                () -> () -> openAll(windows, queue, navigation, browsers, look, opened, without)).limit(PAGES_AT_ONCE).toList());

        // a test that opens nothing would find nothing wrong
        assertThat(opened).as("what was opened; pages with nothing to open in their first window: %s", without)
                .containsKeys("tab", "dialog", "menu");
        assertThat(problems.stream().distinct().toList())
                .as("opened %s; pages with nothing to open in their first window: %s", opened, without).isEmpty();
    }

    /** The pages in {@code parts} lists, each with every page that many places further on; the same pages give the same lists. */
    private static List<List<Map.Entry<String, String>>> spread(List<Map.Entry<String, String>> pages, int parts) {
        return IntStream.range(0, parts)
                .mapToObj(part -> IntStream.iterate(part, i -> i < pages.size(), i -> i + parts).mapToObj(pages::get).toList())
                .toList();
    }

    /**
     * One page in one browser, the window in which its parts are pressed and the windows in which they are looked at, how they
     * are looked at, the parts of it that were already opened, and what is found.
     */
    private record Visit(DevToolsBrowser browser, Windows windows, int[] window, List<int[]> looked, String path,
            BiConsumer<Visit, String> look, Set<String> seen, Set<String> navigation, Map<String, Integer> opened,
            List<String> problems) {

        /** Whether the part with the key is not opened yet; it counts as opened from now on. */
        private boolean take(String key) {
            return (key.startsWith("nav:") ? navigation : seen).add(key);
        }

        private boolean taken(String key) {
            return (key.startsWith("nav:") ? navigation : seen).contains(key);
        }

        private JsonNode evaluate(String script) {
            return browser.evaluate(script);
        }
    }

    private List<String> openAll(Windows windows, Queue<Map.Entry<String, String>> queue, Set<String> navigation,
            Callable<DevToolsBrowser> browsers, BiConsumer<Visit, String> look, Map<String, Integer> opened, Queue<String> without)
            throws Exception {
        List<String> problems = new ArrayList<>();
        try (DevToolsBrowser browser = browsers.call()) {
            signIn(browser, windows.device());
            // the copy buttons are pressed like the others: the browser of a person copies when they are pressed
            browser.allowClipboard();
            int[] first = windows.sizes().getFirst();
            int[] last = windows.sizes().getLast();
            for (Map.Entry<String, String> page = queue.poll(); page != null; page = queue.poll()) {
                Set<String> seen = new HashSet<>();
                Visit visit = new Visit(browser, windows, first, windows.sizes(), page.getValue(), look, seen, navigation, opened, problems);
                load(visit);
                List<String> marks = new ArrayList<>(List.of(mark(visit)));
                look.accept(visit, page.getValue() + " on a " + windows.device() + ", as it opens");
                if (returnTo(visit, List.of(), marks) && search(visit, List.of(), marks) == 0) {
                    without.add(page.getKey() + " on a " + windows.device());
                }
                // and what only the last window shows, such as the button of a menu that a wide one has beside the page
                Visit narrow = new Visit(browser, windows, last, List.of(last), page.getValue(), look, seen, navigation, opened, problems);
                load(narrow);
                search(narrow, List.of(), new ArrayList<>(List.of("")));
                watched(browser, page.getKey() + " with its parts open on a " + windows.device(), problems);
            }
        }
        return problems;
    }

    /**
     * Goes depth first through what can be opened from the state that the presses of {@code pressed} lead to: each part is
     * pressed, looked at, searched and closed again. {@code marks} tells the state after each number of those presses. The
     * answer is how much was opened.
     */
    private int search(Visit visit, List<String> pressed, List<String> marks) {
        int count = 0;
        JsonNode openers = visit.evaluate(OPENERS_SCRIPT);
        marks.set(pressed.size(), mark(visit));
        for (JsonNode opener : openers) {
            String key = opener.path("key").asString();
            if (!visit.take(key) || !returnTo(visit, pressed, marks)) {
                continue;
            }
            List<String> next = Stream.concat(pressed.stream(), Stream.of(key)).toList();
            String where = visit.path() + " on a " + visit.windows().device() + ", after " + String.join(" > ", next);
            String outcome = press(visit, key, next.size());
            if (outcome == null) {
                continue;
            }
            if ("nothing".equals(outcome)) {
                if (opener.path("declares").asBoolean()) {
                    visit.problems().add(where + ": did not open");
                }
                continue;
            }
            count++;
            visit.opened().merge(outcome, 1, Integer::sum);
            // read before looking changes the window
            JsonNode inside = visit.evaluate(STATE_SCRIPT);
            boolean more = false;
            for (JsonNode one : inside.path("keys")) {
                more |= !visit.taken(one.asString());
            }
            visit.look().accept(visit, where);
            if (more) {
                List<String> deeper = new ArrayList<>(marks);
                deeper.add(inside.path("mark").asString());
                if (returnTo(visit, next, deeper)) {
                    count += search(visit, next, deeper);
                }
            }
            close(visit, outcome, next.size());
        }
        return count;
    }

    /** Loads the page as it first opens. */
    private void load(Visit visit) {
        DevToolsBrowser browser = visit.browser();
        int[] window = visit.window();
        // a press may have changed what the browser keeps, such as the columns of a list
        browser.evaluate("localStorage.clear(), sessionStorage.clear()");
        browser.open(base() + visit.path(), window[0], window[1], visit.windows().device());
        ConsolePages.drawn(browser);
        browser.settleRequests();
        browser.evaluate(READ_ONLY_SCRIPT);
    }

    /**
     * Presses what has the key; the answer is what that opened, or null when it is not there, which is told as a problem.
     * {@code depth} is the number of presses that lead to what it opens.
     */
    private @Nullable String press(Visit visit, String key, int depth) {
        DevToolsBrowser browser = visit.browser();
        if (!browser.evaluate(PRESS_SCRIPT.formatted(quoted(key), depth)).asBoolean()) {
            visit.problems().add(visit.path() + " on a " + visit.windows().device() + ": not there a second time: " + key);
            return null;
        }
        drawnAgain(browser);
        return browser.evaluate(OUTCOME_SCRIPT.formatted(depth)).asString();
    }

    private static void drawnAgain(DevToolsBrowser browser) {
        browser.evaluate(STILL_SCRIPT);
        // what a press opens may come with the answer of the server
        browser.settleRequests();
        browser.evaluate(STILL_SCRIPT);
    }

    /** Closes what the press of the depth opened, as a person does; a menu that a press in it has closed is left as it is. */
    private static void close(Visit visit, String outcome, int depth) {
        DevToolsBrowser browser = visit.browser();
        restore(visit);
        if (!"dialog".equals(outcome) && !"menu".equals(outcome)) {
            browser.evaluate(BACK_SCRIPT.formatted(depth));
        } else if (browser.evaluate(TOP_SCRIPT.formatted(depth)).asBoolean()) {
            browser.press(DevToolsBrowser.Key.ESCAPE);
        }
        drawnAgain(browser);
    }

    /** The window, the theme, the focus and the scroll that looking has changed, as they were. */
    private static void restore(Visit visit) {
        int[] window = visit.window();
        visit.browser().setViewport(window[0], window[1], visit.windows().device());
        visit.browser().evaluate(RESTORE_SCRIPT);
        visit.browser().evaluate(STILL_SCRIPT);
    }

    private static String mark(Visit visit) {
        return visit.evaluate(STATE_SCRIPT).path("mark").asString();
    }

    /**
     * Brings the page to the state after the presses of {@code keys}; {@code marks} tells the state after each number of them.
     * It goes on from the deepest of these states that the page is in now, and loads the page only when it is in none, so that
     * nothing of what was open before is left.
     */
    private boolean returnTo(Visit visit, List<String> keys, List<String> marks) {
        restore(visit);
        int at = marks.lastIndexOf(mark(visit));
        if (at < 0) {
            load(visit);
            at = 0;
            marks.set(0, mark(visit));
        }
        for (int i = at; i < keys.size(); i++) {
            if (press(visit, keys.get(i), i + 1) == null) {
                return false;
            }
            marks.set(i + 1, mark(visit));
        }
        return true;
    }

    /**
     * Looks at what is shown, the page as it opens or an opened part: the contrast and axe in both themes in the window as it
     * is, which tell the same in every window, and what a window changes in every window of the device; a part that only the
     * last one shows is looked at there alone.
     */
    private static void lookAtShown(Visit visit, String where, String axe) {
        DevToolsBrowser browser = visit.browser();
        standsOut(browser, where, visit.problems());
        // evaluated by the DevTools protocol, so the content security policy of the page stays as it is
        if (!browser.evaluate("Boolean(window.axe)").asBoolean()) {
            browser.evaluate(axe + "\n;true");
        }
        for (String theme : List.of("light", "dark")) {
            browser.evaluate("document.documentElement.dataset.theme = " + quoted(theme));
            browser.evaluate(STILL_SCRIPT);
            told(browser.evaluate(AXE_SCRIPT.formatted(quoted(theme))), where, visit.problems());
        }
        inWindows(visit, where);
    }

    /** Whether what is shown fits each window of the visit and covers none of itself. */
    private static void inWindows(Visit visit, String where) {
        DevToolsBrowser browser = visit.browser();
        for (int[] size : visit.looked()) {
            browser.setViewport(size[0], size[1], visit.windows().device());
            browser.evaluate(STILL_SCRIPT);
            String at = where + " at " + size[0] + "x" + size[1];
            fits(browser, visit.windows().device(), at, visit.problems());
            told(browser.evaluate(OVERLAP_SCRIPT), at, visit.problems());
        }
    }

    private static List<String> sideBySide(List<Callable<List<String>>> work) throws Exception {
        List<String> problems = new ArrayList<>();
        try (ExecutorService workers = Executors.newFixedThreadPool(work.size())) {
            for (Future<List<String>> done : workers.invokeAll(work)) {
                problems.addAll(done.get());
            }
        }
        return problems;
    }

    /** Opens a page once and looks at it in every window of the device, as it opens and with all of its folds open. */
    private void look(DevToolsBrowser browser, Windows windows, String path, List<String> problems) {
        int[] first = windows.sizes().getFirst();
        browser.open(base() + path, first[0], first[1], windows.device());
        ConsolePages.drawn(browser);
        standsOut(browser, path + " on a " + windows.device(), problems);
        for (String folds : List.of("closed", "open")) {
            if ("open".equals(folds)) {
                browser.evaluate("document.querySelectorAll('main details').forEach((fold) => { fold.open = true; })");
            }
            for (int[] size : windows.sizes()) {
                browser.setViewport(size[0], size[1], windows.device());
                fits(browser, windows.device(), path + " at " + size[0] + "x" + size[1] + ", folds " + folds, problems);
            }
        }
    }

    /** Looks at the contrast of what is shown in both themes. */
    private static void standsOut(DevToolsBrowser browser, String where, List<String> problems) {
        for (String theme : List.of("light", "dark")) {
            browser.evaluate("document.documentElement.dataset.theme = " + quoted(theme));
            told(browser.evaluate(CONTRAST_SCRIPT.formatted(quoted(theme))), where, problems);
        }
    }

    /** Looks at what is shown in the window as it is now. */
    private static void fits(DevToolsBrowser browser, Device device, String where, List<String> problems) {
        boolean touch = device != Device.DESKTOP;
        told(browser.evaluate(LAYOUT_SCRIPT.formatted(touch ? 44 : 24, touch ? 16 : 13)), where, problems);
    }

    private static void told(JsonNode found, String where, List<String> problems) {
        found.forEach(problem -> problems.add(where + ": " + problem.asString()));
    }

    /** What the browser itself reported about the pages since the last call. */
    private static void watched(DevToolsBrowser browser, String page, List<String> problems) {
        browser.cspViolations().forEach(violation -> problems.add(page + ": content security policy: " + violation));
        browser.runtimeExceptions().forEach(failure -> problems.add(page + ": exception: " + failure));
        browser.consoleErrors().forEach(error -> problems.add(page + ": console: " + error));
        browser.clearObservedErrors();
    }

    /** Presses the last shown button of the page with that name: the one of a row comes after the one of the page. */
    private static void pressButton(DevToolsBrowser browser, String name) {
        String button = "[...document.querySelectorAll('button')].filter((one) => one.checkVisibility() && "
                + "(one.getAttribute('aria-label') ?? one.textContent).trim() === " + quoted(name) + ").at(-1)";
        browser.until(button);
        browser.evaluate("((button) => { button.scrollIntoView({ block: 'nearest' }); button.click(); })(" + button + ")");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9775")
    @Test
    @DisplayName("the lists of a project with hundreds of records of mixed lengths and languages stay readable in every window: full "
            + "first pages with a next page, no overflow and no text cut off, and no bar hides the control that has the focus")
    void listsOfAProjectOfRealisticSizeStayReadable() throws Exception {
        Seeded project = seedProjectOfRealisticSize();
        String query = "?project=" + project.project();
        // the address gives the rows of a page: without it a list takes as many as each window shows
        String paged = query + "&limit=" + Paging.DEFAULT_LIMIT;
        List<String> full = List.of("/issues" + paged, "/specs" + paged, "/tasks" + paged, "/history" + paged, "/tests" + paged,
                "/milestones/workspace" + paged + "&kind=test_case&milestoneId=" + encode(seeds.milestoneId(project, "2026.12")));
        List<String> others = List.of("/" + query, "/deliverables" + query, "/verifications" + query, "/adrs" + query,
                "/milestones" + query, "/verifications/" + encode(recordOfManyTargets(project)));
        List<Callable<List<String>>> work = new ArrayList<>();
        for (Windows windows : DEVICES) {
            work.add(() -> {
                List<String> problems = new ArrayList<>();
                try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                    signIn(browser, windows.device());
                    for (String path : full) {
                        look(browser, windows, path, problems);
                        if (browser.evaluate("document.querySelectorAll('main table tbody tr, main ul > li').length").asInt()
                                < Paging.DEFAULT_LIMIT) {
                            problems.add(path + " on a " + windows.device() + ": the first page is not full");
                        }
                        if (!browser.evaluate("Boolean(document.querySelector('a[rel=next]'))").asBoolean()) {
                            problems.add(path + " on a " + windows.device() + ": no next page");
                        }
                        int[] first = windows.sizes().getFirst();
                        browser.open(base() + path, first[0], first[1], windows.device());
                        ConsolePages.drawn(browser);
                        verifyFocusStaysInSight(browser, path + " on a " + windows.device());
                    }
                    for (String path : others) {
                        look(browser, windows, path, problems);
                    }
                    watched(browser, "lists on a " + windows.device(), problems);
                }
                return problems;
            });
        }
        assertThat(sideBySide(work)).isEmpty();

        // a rule with a long title takes the width of the list: the words of the other columns still stand whole
        String ruleSet = workRulesRead.findProjectSet(project.project()).setCode();
        seeds.stageDraft(ruleSet, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("BEFORE_COMPLETE"), "ALL",
                "QUALITY", null, null, null, 10, "A rule with a title that takes the whole width of its list ".repeat(3).strip(),
                "The body of the rule."));
        workRulePublish.publishAsOwner(ruleSet, "A rule with a long title", null, TestOwners.OWNER);
        try (DevToolsBrowser browser = chrome.get().page(1366, 768)) {
            signIn(browser, Device.DESKTOP);
            browser.open(base() + "/projects/" + encode(project.project()) + "/rules?tab=rules", 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate("(() => {" + WORDS_AND_COLUMNS + "return wordsAndColumns(); })()"))
                    .as("what is broken in the list with the long rule title").isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10407")
    @Test
    @DisplayName("a menu and a dialog stay inside every window of a phone, a tablet and a desktop, also at a zoom of 200%")
    void menusAndDialogsStayInsideTheWindow() throws Exception {
        // projects of its own, narrowed to by name: where the last button stands must not hang on how many others there are. Twelve rows
        // are one page in every window, and more than a phone shows without scrolling
        String code = seeds.project().code();
        String own = "Menu check " + code + " row";
        for (int number = 1; number <= 12; number++) {
            projects.add(ProjectCommand.of(code.toLowerCase(Locale.ROOT) + "menu" + number, code + "M" + number, own + " " + number),
                    TestOwners.OWNER);
        }
        List<String> problems = new ArrayList<>();
        for (Windows windows : DEVICES) {
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                signIn(browser, windows.device());
                for (int[] size : windows.sizes()) {
                    String where = " at " + size[0] + "x" + size[1] + " on a " + windows.device();
                    browser.open(base() + "/projects", size[0], size[1], windows.device());
                    ConsolePages.drawn(browser);
                    browser.evaluate("document.querySelector('main search input').focus()");
                    browser.type(own);
                    browser.until("document.querySelector('main output').textContent.startsWith('12 ')");
                    pressButton(browser, "More actions");
                    browser.until("document.querySelector('[role=menu]')");
                    browser.settle();
                    told(browser.evaluate(INSIDE_SCRIPT.formatted("[role=menu]")), "the menu" + where, problems);
                    browser.press(DevToolsBrowser.Key.ESCAPE);
                    browser.until("!document.querySelector('[role=menu]')");
                    pressButton(browser, "Add a project");
                    browser.until("document.querySelector('[role=dialog]')");
                    browser.settle();
                    told(browser.evaluate(INSIDE_SCRIPT.formatted("[role=dialog]")), "the dialog" + where, problems);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10514")
    @Test
    @DisplayName("a column of a list goes where its heading is dragged and gets the width that its edge is dragged to, does so without "
            + "sorting the list, and is the same when the page is opened again; the page itself never scrolls sideways")
    void theColumnsOfAListAreMovedAndResized() throws Exception {
        Seeded project = seeds.project();
        seeds.issue(project, "An issue with columns");
        String list = base() + "/issues?project=" + project.project();
        for (Device device : List.of(Device.DESKTOP, Device.TABLET)) {
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                signIn(browser, device);
                browser.open(list, 1366, 1024, device);
                ConsolePages.drawn(browser);
                List<String> before = columns(browser);

                JsonNode edge = box(browser, "id");
                double middle = edge.path("top").asDouble() + edge.path("height").asDouble() / 2;
                browser.drag(edge.path("right").asDouble() - 3, middle, edge.path("right").asDouble() + 77, middle);
                JsonNode wider = box(browser, "id");
                assertThat(wider.path("width").asDouble()).as("the width on a %s", device)
                        .isCloseTo(edge.path("width").asDouble() + 80, within(2.0));
                assertThat(wider.path("left").asDouble()).as("the other edge stays").isCloseTo(edge.path("left").asDouble(), within(2.0));

                JsonNode updated = box(browser, "updated");
                JsonNode first = box(browser, "id");
                browser.drag(updated.path("left").asDouble() + 20, middle, first.path("left").asDouble() + 5, middle);
                List<String> moved = new ArrayList<>(before);
                moved.remove("updated");
                moved.addFirst("updated");
                assertThat(columns(browser)).as("the order on a %s", device).isEqualTo(moved);
                assertThat(browser.evaluate("location.href").asString()).as("the list is not sorted by the drag").isEqualTo(list);

                browser.open(list, 1366, 1024, device);
                ConsolePages.drawn(browser);
                assertThat(columns(browser)).as("the order when it is opened again").isEqualTo(moved);
                assertThat(box(browser, "id").path("width").asDouble()).isCloseTo(wider.path("width").asDouble(), within(2.0));

                JsonNode last = box(browser, "id");
                browser.drag(last.path("right").asDouble() - 3, middle, last.path("right").asDouble() + 700, middle);
                assertThat(browser.evaluate("document.documentElement.scrollWidth <= innerWidth").asBoolean())
                        .as("the table scrolls, not the page of a %s", device).isTrue();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10645")
    @Test
    @DisplayName("the history tells what was done with each record also on an upright tablet and in a narrow window")
    void theHistoryTellsWhatWasDoneInANarrowWindow() throws Exception {
        Seeded project = seeds.project();
        seeds.issue(project, "An issue with a history");
        List<String> problems = new ArrayList<>();
        for (Windows windows : DEVICES) {
            if (windows.device() == Device.PHONE) {
                continue; // it shows cards, which tell it in words
            }
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                signIn(browser, windows.device());
                for (int[] size : windows.sizes()) {
                    browser.open(base() + "/history?project=" + project.project(), size[0], size[1], windows.device());
                    ConsolePages.drawn(browser);
                    String where = " at " + size[0] + "x" + size[1] + " on a " + windows.device();
                    if (!columns(browser).contains("op")) {
                        problems.add("the column is left out" + where);
                    }
                    if (browser.evaluate("(() => { const table = document.querySelector('main table'); "
                            + "return table.offsetWidth > table.parentElement.clientWidth; })()").asBoolean()) {
                        problems.add("the list is wider than its box" + where);
                    }
                    // a word that is broken into its letters makes a row of many lines
                    if (browser.evaluate("[...document.querySelectorAll('main tbody tr')].some((row) => row.offsetHeight > 72)")
                            .asBoolean()) {
                        problems.add("a row is higher than its two lines" + where + ": " + browser.evaluate(
                                "(() => [...[...document.querySelectorAll('main tbody tr')].find((row) => row.offsetHeight > 72).cells]"
                                        + ".map((cell) => cell.offsetWidth + ':' + Math.max(0, ...[...cell.children].map((one) => "
                                                + "one.offsetHeight))"
                                        + " + ':' + cell.textContent.slice(0, 30)).join(' | '))()").asString());
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** The columns of the list on the screen, from left to right. */
    private static List<String> columns(DevToolsBrowser browser) {
        List<String> keys = new ArrayList<>();
        browser.evaluate("[...document.querySelectorAll('th[data-column]')].filter((one) => one.checkVisibility())"
                + ".map((one) => one.dataset.column)").forEach(key -> keys.add(key.asString()));
        return keys;
    }

    /** Where the heading of a column stands in the window. */
    private static JsonNode box(DevToolsBrowser browser, String column) {
        return browser.evaluate("document.querySelector('th[data-column=\"" + column + "\"]').getBoundingClientRect().toJSON()");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10773")
    @Test
    @Tag("opened-parts-phone")
    @DisplayName("the walk of the opened parts stays on the page when closing a part brought back the state before it, and loads the "
            + "page again when anything was left behind")
    void theWalkOfTheOpenedPartsLoadsAPageAgainWhenSomethingWasLeft() throws Exception {
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, Device.DESKTOP);
            Windows windows = DEVICES.getLast();
            Visit visit = new Visit(browser, windows, windows.sizes().getFirst(), List.of(), "/projects", (one, where) -> {
            }, new HashSet<>(), new HashSet<>(), new ConcurrentHashMap<>(), new ArrayList<>());
            load(visit);
            String dialog = null;
            for (JsonNode opener : visit.evaluate(OPENERS_SCRIPT)) {
                if (opener.path("key").asString().startsWith("Add a project")) {
                    dialog = opener.path("key").asString();
                }
            }
            assertThat(dialog).isNotNull();
            List<String> marks = new ArrayList<>(List.of(mark(visit)));
            browser.evaluate("window.__notLoadedAgain = true");

            assertThat(press(visit, dialog, 1)).isEqualTo("dialog");
            close(visit, "dialog", 1);
            assertThat(returnTo(visit, List.of(), marks)).isTrue();
            assertThat(browser.evaluate("Boolean(window.__notLoadedAgain)").asBoolean()).as("closed, so not loaded again").isTrue();

            for (String left : List.of("document.querySelector('main').append('left behind')", "localStorage.setItem('left', 'behind')")) {
                browser.evaluate("window.__notLoadedAgain = true, " + left);
                assertThat(returnTo(visit, List.of(), marks)).isTrue();
                assertThat(browser.evaluate("Boolean(window.__notLoadedAgain)").asBoolean()).as("loaded again after %s", left).isFalse();
                assertThat(browser.evaluate("!document.body.innerText.includes('left behind') && !localStorage.getItem('left')")
                        .asBoolean()).isTrue();
            }
        }
    }

    /** A client with the longest ID that the ledger holds, which has no place to break in: the list of clients shows it whole. */
    private void clientWithTheLongestId() {
        jdbc.sql("INSERT INTO oauth_client (client_id, client_name, redirect_uris_json, reg_kind, auth_method, created_at, created_by) "
                + "VALUES (:id, 'Client with a long ID', :uris, 'MANUAL', 'NONE', :now, 'token:owner')")
                .param("id", ("oc_viewport-" + UUID.randomUUID() + UUID.randomUUID()).substring(0, 64))
                .param("uris", "[\"" + CALLBACK_URI + "\"]")
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10731")
    @Test
    @DisplayName("a column that is made as narrow as it gets breaks what its cells hold into lines: nothing leaves a cell, "
            + "where the box of the cell would cut it unsaid")
    void aNarrowColumnShowsItsCellsWhole() throws Exception {
        clientWithTheLongestId();
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, Device.DESKTOP);
            browser.open(base() + "/oauth", 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            for (String column : List.of("id", "created")) {
                JsonNode head = box(browser, column);
                double middle = head.path("top").asDouble() + head.path("height").asDouble() / 2;
                browser.drag(head.path("right").asDouble() - 3, middle, head.path("left").asDouble(), middle);
                assertThat(box(browser, column).path("width").asDouble()).as("the column %s got narrow", column)
                        .isCloseTo(NARROWEST_COLUMN, within(1.0));
                assertThat(browser.evaluate(OUT_OF_ITS_CELL).asString()).as("what leaves its cell beside %s", column).isEmpty();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10515")
    @Test
    @DisplayName("an issue with long texts and dozens of deliverables, observed cases and links opens in a page of a few windows, and "
            + "so does each of its tabs")
    void aRecordWithVeryMuchStaysShort() throws Exception {
        Seeded project = seeds.project();
        String paragraph = "The saved file loses its extension when its name is longer than the file system takes.\n\n- first\n- "
                + "second\n\n";
        String text = paragraph.repeat(4000 / paragraph.length());
        String issue = seeds.issue(project, "A name of a record that goes on and on ".repeat(7).strip());
        saves.save(Seeds.AUTHOR, SaveCommand.of(UUID.randomUUID().toString(), "issue", issue, 1L,
                Seeds.fieldsOf(Map.of("symptom", text, "root_cause", text)), Seeds.REASON));
        for (int number = 1; number <= 40; number++) {
            deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(), "issue", issue,
                    "code_change", "commit-" + number, Seeds.REASON, "https://example.org/commits/" + number, "Change " + number,
                    "https://example.org/ci/" + number, "passed", null, false, seeds.archivedAttachment()));
            seeds.observe(issue, "Seen for the time number " + number, "https://example.org/logs/" + number);
        }
        for (int number = 1; number <= 60; number++) {
            links.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), "issue_task", issue,
                    seeds.task(project, "Work " + number), Seeds.REASON, false));
        }
        for (Windows windows : DEVICES) {
            int[] size = windows.sizes().get(1);
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                signIn(browser, windows.device());
                browser.open(base() + "/issues/" + encode(issue), size[0], size[1], windows.device());
                ConsolePages.drawn(browser);
                assertThat(browser.evaluate("document.documentElement.scrollHeight / innerHeight").asDouble())
                        .as("windows of the page on a %s", windows.device()).isLessThan(windows.device() == Device.PHONE ? 10 : 6);
                for (String part : List.of("Observed cases40", "Deliverables40", "Links60")) {
                    pressButton(browser, part);
                    browser.settle();
                    JsonNode shown = browser.evaluate("""
                            (() => {
                              const part = document.querySelector('[role="tabpanel"]:not([hidden])');
                              return { top: part.getBoundingClientRect().top / innerHeight, windows: \
                            document.documentElement.scrollHeight / innerHeight };
                            })()""");
                    assertThat(shown.path("top").asDouble()).as("%s is on the screen of a %s", part, windows.device()).isBetween(0.0, 0.9);
                    assertThat(shown.path("windows").asDouble()).as("windows of %s on a %s", part, windows.device())
                            .isLessThan(windows.device() == Device.PHONE ? 10 : 6);
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10774")
    @Test
    @DisplayName("the record coverage, the review guidelines, the rule sets, a verification record, the permissions of a session, the "
            + "files of an attachment and the rule proposals stay within a few windows and never scroll sideways when they hold many "
            + "records")
    void screensOfManyRecordsStayShort() throws Exception {
        @Nullable ReviewGuidelines before = guidelines.newest().orElse(null);
        List<String> sharedSets = new ArrayList<>();
        try {
            lookAtScreensOfManyRecords(screensOfManyRecords(before == null ? 0 : before.version(), sharedSets));
        } finally {
            // the guidelines and the shared sets are of the whole server
            guidelines.newest().ifPresent(now -> guidelines.save(before == null ? "" : before.text(), now.version(), TestOwners.OWNER));
            sharedSets.forEach(set -> workRuleSets.retireSharedSet(set, TestOwners.OWNER));
        }
    }

    /** A screen that holds many records, and a text of one of them, which tells that the screen shows them. */
    private record LongScreen(String address, String shows) {
    }

    private void lookAtScreensOfManyRecords(List<LongScreen> screens) throws Exception {
        List<String> problems = new ArrayList<>();
        for (Windows windows : DEVICES) {
            int[] size = windows.sizes().get(1);
            int limit = windows.device() == Device.PHONE ? 10 : 6;
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                signIn(browser, windows.device());
                for (LongScreen screen : screens) {
                    browser.open(base() + screen.address(), size[0], size[1], windows.device());
                    ConsolePages.drawn(browser);
                    String where = screen.address() + " on a " + windows.device();
                    assertThat(browser.evaluate("document.querySelector('main').innerText").asString()).as(where)
                            .contains(screen.shows());
                    measure(browser, size[0], limit, where, problems);
                    // the tabs inside a tab are there once their tab is open
                    for (int tab = 0; tab < browser.evaluate("document.querySelectorAll('main [role=tab]').length").asInt(); tab++) {
                        browser.evaluate("document.querySelectorAll('main [role=tab]')[%d].click()".formatted(tab));
                        browser.settle();
                        measure(browser, size[0], limit, where + ", tab " + tab, problems);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** Notes a page that is wider than its window, or longer than the given number of windows. */
    private static void measure(DevToolsBrowser browser, int width, int limit, String where, List<String> problems) {
        JsonNode page = browser.evaluate("""
                ({ width: document.documentElement.scrollWidth, windows: document.documentElement.scrollHeight / innerHeight })""");
        if (page.path("width").asInt() > width) {
            problems.add(where + " scrolls sideways: " + page.path("width").asInt() + "px in a window of " + width + "px");
        }
        if (page.path("windows").asDouble() >= limit) {
            problems.add(where + " is " + page.path("windows").asDouble() + " windows long, not less than " + limit);
        }
    }

    /**
     * Makes the records of the screens of {@link #screensOfManyRecordsStayShort}: the guidelines over the version that was read, and
     * the shared rule sets, whose codes are added to {@code sharedSets}.
     */
    private List<LongScreen> screensOfManyRecords(long guidelinesVersion, List<String> sharedSets) {
        Seeded project = seeds.project();
        String id = project.project();
        attributes.set(id, List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, id, List.of("test_sync", "test_scope", "verification_record"), null, null),
                TestOwners.OWNER);
        seeds.milestone(project, "1.0.0");
        seeds.saveAll(IntStream.rangeClosed(1, 40).<BatchOpInput>mapToObj(number -> new BatchOpInput.Save("spec",
                Seeds.fieldsOf(Map.of("project_id", id, "title", "Covered record with a title that takes some room " + number,
                        "summary", "s", "acceptance_criteria", "Works")), Seeds.REASON, null, 0L, "1.0.0", null)).toList());

        guidelines.save(IntStream.rangeClosed(1, 300)
                .mapToObj(number -> "## Guideline section " + number + "\n\nRead the whole record before the verdict.\n")
                .collect(Collectors.joining("\n")), guidelinesVersion, TestOwners.OWNER);

        for (int number = 1; number <= 40; number++) {
            String set = "LS" + project.code() + "N" + number;
            workRuleSets.addSharedSet(set, "Long list set with a name that takes some room " + number, TestOwners.OWNER);
            sharedSets.add(set);
        }
        String ruleSet = sharedSets.getFirst();
        for (int number = 1; number <= 40; number++) {
            seeds.stageDraft(ruleSet, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "QUALITY",
                    null, null, null, number, "Long rule with a title that takes some room " + number, "The body of the rule."));
        }
        workRulePublish.publishAsOwner(ruleSet, "Many rules", null, TestOwners.OWNER);

        attachmentStore.prepare();
        String files = seeds.bundle(IntStream.rangeClosed(1, 30).mapToObj(number -> new Seeds.BundleFile(
                "long-screen-file-" + number + "-of-the-inspection-of-every-device.txt", "text/plain",
                ("file " + number).getBytes(StandardCharsets.UTF_8))).toList());
        for (int number = 1; number <= 8; number++) {
            String issue = seeds.issue(project, "An issue that names the same files, with a title that takes some room " + number);
            deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(), "issue", issue,
                    "code_change", "shared-commit-" + number, Seeds.REASON, "https://example.org/commits/" + number,
                    "Change " + number, "https://example.org/ci/" + number, "passed", null, false, files));
        }

        List<TargetInput> targets = IntStream.rangeClosed(1, 40)
                .mapToObj(number -> new TargetInput("task", seeds.task(project, "Task of a long record " + number))).toList();
        for (int number = 1; number <= 30; number++) {
            verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(), id,
                    targets.subList(0, 1), "Earlier method " + number,
                    List.of(ItemInput.of("The task is done", "Read it", "done", "done", "PASS")), "PASS", Seeds.REASON, null,
                    "A desk", null));
        }
        String verification = verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), id, targets, "Long method: read each task.",
                IntStream.rangeClosed(1, 40).mapToObj(number -> ItemInput.of("Check item with a text that takes some room " + number,
                        "Read it", "done", "done", "PASS")).toList(),
                "PASS", Seeds.REASON, null, "A desk", List.of(files))).id();

        String host = "long" + project.code().toLowerCase(Locale.ROOT);
        String session = host + ":session-0";
        for (int number = 1; number <= 30; number++) {
            grants.grant(new GrantCommand(session, seeds.project().project(), List.of("read"), null, null), TestOwners.OWNER);
            grants.grant(new GrantCommand(host + ":session-" + number, id, List.of("read"), null, null), TestOwners.OWNER);
        }

        String projectSet = workRulesRead.findProjectSet(id).setCode();
        String proposer = "codex:" + host + "-proposer";
        grants.grant(new GrantCommand(proposer, id, List.of("rule_propose"), null, null), TestOwners.OWNER);
        for (int number = 1; number <= 40; number++) {
            var proposal = workRuleWrites.propose(proposer, new RuleProposeCommand(UUID.randomUUID().toString(), id, projectSet,
                    "ADD", null, "Proposed rule with a title that takes some room " + number, "The body of the proposal.",
                    "SHOULD", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, "A proposal among many"));
            if (number % 2 == 0) {
                workRuleDrafts.decideProposalAsOwner(projectSet, proposal.proposalId(), false, Seeds.REASON, 0L,
                        seeds.shownDraftRev(projectSet), TestOwners.OWNER);
            }
        }

        return List.of(new LongScreen("/coverage?project=" + id + "&milestone=1.0.0", "Covered record"),
                new LongScreen("/reviews/guidelines", "Guideline section 1"),
                new LongScreen("/rule-sets", "Long list set"),
                new LongScreen("/rule-sets/" + ruleSet, "Long rule"),
                new LongScreen("/verifications/" + encode(verification), "Long method"),
                new LongScreen("/grants?host=" + host + "&session=" + encode(session), "session-0"),
                new LongScreen("/attachments/" + encode(files) + "/details", "long-screen-file-"),
                new LongScreen("/projects/" + id + "/rules?tab=proposals", "Proposed rule"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10513")
    @Test
    @DisplayName("in the forced colors of a high contrast theme and under the pointer, the current page and the chosen tab still look "
            + "different from the others, and the control with the focus has its ring")
    void theCurrentItemShowsWithoutColors() throws Exception {
        List<String> problems = new ArrayList<>();
        for (Windows windows : DEVICES) {
            int[] size = windows.sizes().get(1);
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                signIn(browser, windows.device());
                browser.open(base() + "/oauth?tab=keys", size[0], size[1], windows.device());
                ConsolePages.drawn(browser);
                for (boolean forced : List.of(false, true)) {
                    if (forced) {
                        browser.forceColors("dark");
                    }
                    // the pointer rests on each current item in turn
                    int current = browser.evaluate("[...document.querySelectorAll('nav a[aria-current=page]')]"
                            + ".filter((one) => one.checkVisibility()).length").asInt();
                    assertThat(current).as("current items on a %s", windows.device()).isPositive();
                    for (int i = 0; i < current; i++) {
                        JsonNode at = browser.evaluate("""
                                (() => {
                                  const links = [...document.querySelectorAll("nav a[aria-current=page]")];
                                  const box = links.filter((one) => one.checkVisibility())[%d].getBoundingClientRect();
                                  return [box.left + box.width / 2, box.top + box.height / 2];
                                })()""".formatted(i));
                        browser.hover(at.path(0).asDouble(), at.path(1).asDouble());
                        told(browser.evaluate(CURRENT_SCRIPT.formatted(i)), (forced ? "forced colors" : "pointer") + " on a "
                                + windows.device(), problems);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7699")
    @Test
    @DisplayName("on a desktop the list of sessions with permissions shows ten sessions on the first screen, and stays beside the "
            + "details of a chosen one")
    void theSessionsStandBesideTheirDetailsOnADesktop() throws Exception {
        String list = "/grants?host=" + twelveSessions();
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, Device.DESKTOP);
            browser.open(base() + list, 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate(SESSIONS_ON_SCREEN).asInt()).as("sessions on the first screen").isGreaterThanOrEqualTo(10);
            browser.open(base() + list + "&session=" + encode(list.substring("/grants?host=".length()) + ":session-3"), 1366, 768,
                    Device.DESKTOP);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate(SESSIONS_ON_SCREEN).asInt()).as("sessions beside the details").isGreaterThanOrEqualTo(10);
            assertThat(browser.evaluate("document.querySelector('main section').innerText").asString()).contains("session-3");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7701")
    @Test
    @DisplayName("on a phone the list of sessions with permissions shows five sessions on the first screen, and a chosen one shows "
            + "its details in place of the list")
    void theDetailsOfASessionTakeThePlaceOfTheListOnAPhone() throws Exception {
        String list = "/grants?host=" + twelveSessions();
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, Device.PHONE);
            browser.open(base() + list, 390, 844, Device.PHONE);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate(SESSIONS_ON_SCREEN).asInt()).as("sessions on the first screen").isGreaterThanOrEqualTo(5);
            browser.open(base() + list + "&session=" + encode(list.substring("/grants?host=".length()) + ":session-3"), 390, 844,
                    Device.PHONE);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate("document.querySelector('main').innerText").asString()).contains("session-3")
                    .doesNotContain("session-4");
        }
    }

    /** Twelve sessions with a permission, of a host of their own, whose name is the answer. */
    private String twelveSessions() {
        Seeded project = seeds.project();
        String host = "layout" + project.code().toLowerCase(Locale.ROOT);
        for (int i = 0; i < 12; i++) {
            grants.grant(new GrantCommand(host + ":session-" + i, project.project(), List.of("read"), null, null), TestOwners.OWNER);
        }
        return host;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10691")
    @Test
    @DisplayName("with the text of the browser at twice its size every page of the console fits the window of a phone, a tablet and a "
            + "desktop: nothing scrolls sideways, no text is cut or covered, and a list that scrolls keeps the button of its columns "
            + "in sight")
    void everyPageFitsWithTwiceTheText() throws Exception {
        assertThat(sideBySide(inHalves(pagesOf(records(), projectWithAWaiver()), this::lookAtLargeText))).isEmpty();
    }

    private List<String> lookAtLargeText(Windows windows, List<Map.Entry<String, String>> pages) throws Exception {
        List<String> problems = new ArrayList<>();
        // a desktop also has its narrow window, where the pages of the console have the least room
        List<int[]> sizes = windows.device() == Device.DESKTOP
                ? List.of(windows.sizes().getFirst(), new int[] {481, 800}) : List.of(windows.sizes().getFirst());
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, windows.device());
            browser.textSize(32);
            for (Map.Entry<String, String> page : pages) {
                for (int[] size : sizes) {
                    browser.open(base() + page.getValue(), size[0], size[1], windows.device());
                    ConsolePages.drawn(browser);
                    browser.settleRequests();
                    String where = page.getValue() + " with twice the text at " + size[0] + "x" + size[1] + " on a " + windows.device();
                    if (!"32px".equals(browser.evaluate("getComputedStyle(document.documentElement).fontSize").asString())) {
                        problems.add(where + ": the text did not grow");
                    }
                    told(browser.evaluate(LARGE_TEXT_SCRIPT), where, problems);
                    told(browser.evaluate(OVERLAP_SCRIPT), where, problems);
                }
                watched(browser, page.getKey() + " with twice the text", problems);
            }
        }
        return problems;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10692")
    @Test
    @DisplayName("on a phone the first record of the deliverables is on the first screen, below the filters of the list")
    void theFiltersOfTheDeliverablesLeaveRoomForTheListOnAPhone() throws Exception {
        String list = "/deliverables?project=" + records().project().project();
        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, Device.PHONE);
            for (int[] size : DEVICES.getFirst().sizes()) {
                browser.open(base() + list, size[0], size[1], Device.PHONE);
                ConsolePages.drawn(browser);
                browser.settleRequests();
                assertThat(browser.evaluate("document.querySelector('main ul[aria-label] > li').getBoundingClientRect().bottom "
                        + "<= innerHeight").asBoolean()).as("the first deliverable at %sx%s", size[0], size[1]).isTrue();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9777")
    @Test
    @DisplayName("a browser in Korean gets the pages in Korean, and they fit every window of each device")
    void koreanPagesFitEveryWindow() throws Exception {
        Map<String, String> pages = pagesOf(records(), projectWithAWaiver());
        List<String> problems = new ArrayList<>();
        try (DevToolsBrowser korean = DevToolsBrowser.start(chrome.folder().resolve("ko"), 1440, 900, "ko-KR", "ko-KR,ko;q=0.9,en;q=0.5")) {
            for (Windows windows : DEVICES) {
                try (DevToolsBrowser browser = korean.page(1440, 900)) {
                    browser.setLanguage("ko-KR", "ko-KR,ko;q=0.9,en;q=0.5");
                    signIn(browser, windows.device());
                    for (String path : pages.values()) {
                        look(browser, windows, path, problems);
                        if (!"ko".equals(browser.evaluate("document.documentElement.lang").asString())) {
                            problems.add(path + ": not in Korean");
                        }
                    }
                    watched(browser, "Korean on a " + windows.device(), problems);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9776")
    @Test
    @DisplayName("the owner writes a test case in the browser and finds it among those without a test until a test carries its number")
    void aCaseGetsItsNumberAndItsTest() throws Exception {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync"), null, null), TestOwners.OWNER);
        String withoutTest = "/tests?project=" + project.project() + "&withoutTest=true";

        try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
            signIn(browser, Device.DESKTOP);
            browser.open(base() + "/tests/new?project=" + project.project());
            ConsolePages.drawn(browser);
            write(browser, "title", "An amount is stored");
            write(browser, "purpose", "A typed amount must not change.");
            write(browser, "inputs", "amount = 10");
            browser.evaluate("document.querySelector('main form [name=title]').form.requestSubmit()");
            browser.until("/^\\/tests\\/.+-TC-/.test(location.pathname)");
            browser.settle();
            String number = browser.evaluate("decodeURIComponent(location.pathname.split('/').pop())").asString();
            assertThat(number).startsWith(project.code() + "-TC-");
            assertThat(browser.evaluate("document.querySelector('main').innerText").asString())
                    .contains("An amount is stored", "amount = 10");

            String listed = "document.querySelector('main').innerText.includes(" + quoted(number) + ")";
            browser.open(base() + withoutTest);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate(listed).asBoolean()).as("listed as a case without a test").isTrue();
            seeds.syncSuite(project, "backend", new TestInput("org.example.AmountTest#isStored", number.replaceAll(".*-TC-|-\\d+$", ""),
                    List.of(number), "junit", "src/test/java/org/example/AmountTest.java", false));
            browser.open(base() + withoutTest);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate(listed).asBoolean()).as("a test carries the number now").isFalse();
            browser.open(base() + "/tests/" + encode(number));
            ConsolePages.drawn(browser);
            pressButton(browser, "Test in code");
            browser.settle();
            assertThat(browser.evaluate("document.querySelector('main').innerText").asString())
                    .contains("org.example.AmountTest#isStored", "backend");
            assertThat(browser.runtimeExceptions()).isEmpty();
        }
    }

    /** A verification record that checks seventeen tasks. */
    private String recordOfManyTargets(Seeded project) {
        List<TargetInput> targets = IntStream.rangeClosed(1, 17)
                .mapToObj(no -> new TargetInput("task", seeds.task(project, "Task to check with the title number " + no))).toList();
        return verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(), project.project(),
                targets, "Read each task.", List.of(ItemInput.of("Every task is done", "Read it", "done", "done", "PASS")), "PASS",
                Seeds.REASON, null, "A desk", null)).id();
    }

    /** Types into a field of the page as a person does. */
    private static void write(DevToolsBrowser browser, String name, String text) {
        browser.evaluate("document.querySelector('main [name=" + name + "]').focus()");
        browser.type(text);
    }

    /** Signs in as the device; the browser then stays on the page that would send it back to the app. */
    private void signIn(DevToolsBrowser browser, Device device) {
        browser.onNewDocuments(STAY_ON_THE_READY_PAGE);
        ConsolePages.signIn(browser, base(), device);
    }

    /**
     * Goes round the page with the Tab key: each thing that takes the focus is in the window and no bar hides it, and the key
     * leads out again, so that nothing holds it.
     */
    private static void tabThrough(DevToolsBrowser browser, String where, List<String> problems) {
        // the key visits an element of the page once before it leaves the page, so no walk is longer than the page has elements
        for (int left = browser.evaluate("document.querySelectorAll('*').length").asInt(); left > 0; left--) {
            browser.press(DevToolsBrowser.Key.TAB);
            JsonNode step = browser.evaluate(TAB_STEP_SCRIPT);
            step.path("hidden").forEach(hidden -> problems.add(where + ": the focus is out of sight: " + hidden.asString()));
            if (step.path("end").asBoolean()) {
                if (step.path("reached").asInt() == 0) {
                    problems.add(where + ": nothing takes the Tab key");
                }
                if (step.has("trapped")) {
                    problems.add(where + ": the Tab key goes back before it left the page, at " + step.path("trapped").asString());
                }
                return;
            }
        }
        problems.add(where + ": the Tab key never comes round");
    }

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
                    "main :is(a[href], button, input, select, textarea, summary, [tabindex='0'])")];
                  for (const el of [...controls, ...controls.toReversed()]) {
                    if (el.disabled || el.type === "hidden" || !el.checkVisibility({ visibilityProperty: true })) continue;
                    el.focus();
                    if (document.activeElement !== el) continue;
                    focused++;
                    const top = 0;
                    const bottom = window.innerHeight;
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
        deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(), "issue", issue,
                "code_change", "b".repeat(40), Seeds.REASON, "https://example.org/commits/2", titles.get(2), "https://example.org/ci/2",
                "passed", null, false, seeds.archivedAttachment()));
        verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(), project.project(),
                List.of(new TargetInput("issue", issue)), titles.get(2),
                List.of(ItemInput.of(titles.get(1), unbroken, unbroken, unbroken, "PASS")), "PASS", Seeds.REASON, null,
                titles.get(1), null));
        adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(), unbroken, titles.get(1),
                titles.get(1), titles.get(1), titles.get(1), Seeds.AUTHOR, null, "ACCEPTED", null, null, null, Seeds.REASON));
        // the newest row of the history is of a record with the long milestone
        if (Seeds.newIssue(project, titles.get(0)) instanceof BatchOpInput.Save one) {
            seeds.saveAll(List.of(new BatchOpInput.Save(one.entity(), one.fields(), one.reason(), null, 0L, LONG_MILESTONE, null)));
        }
        return project;
    }

    private record SeededData(Seeded project, String milestoneId, String issueId, String specId, String taskId,
            String adrId, long deliverableId, String verificationId, String consentPath, String entryPath, String readyPath,
            String attachmentId, String testCaseId, String testRunId, String sharedRuleSetCode) {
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
        attachmentStore.prepare();
        String attachmentId = seeds.attachment("responsive-viewport-inspection-report-of-every-device-and-theme.md",
                "text/markdown", ("# Inspection of the viewports\n\n| device | width |\n| --- | --- |\n| phone | 390 |\n\n"
                        + "org.example.console.ResponsiveLayoutTest#noScreenScrollsSideways\n").getBytes(StandardCharsets.UTF_8));
        long deliverableId = deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(
                UUID.randomUUID().toString(), "issue", issueId, "code_change", "a".repeat(40), Seeds.REASON,
                "https://example.org/commits/1", "Updated responsive stylesheets.", "https://example.org/ci/1",
                "passed", null, false, attachmentId)).deliverableId();
        String verificationId = verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), project.project(), List.of(new TargetInput("issue", issueId)),
                "Checked nine viewports in headless Chromium.",
                List.of(ItemInput.of("No horizontal overflow", "Inspect scrollWidth across 9 viewports",
                        "scrollWidth <= clientWidth", "0 overflow across all screens", "PASS")),
                "PASS", Seeds.REASON, null, "Headless Chromium", null)).id();
        // the tests of the class share a database, and a name is added once
        attributes.define(new DefinitionCommand("deploy_env_" + project.project(), "배포 환경", "Deploy environment", "TEXT", null,
                false, false, false, 1, null, null, 20, "ACTIVE", null), TestOwners.OWNER);
        // a long value, which the list of the projects holds in a column
        attributes.set(project.project(), List.of(new ProjectAttrInput("deploy_env_" + project.project(),
                List.of("The staging environment of the console, rebuilt every night. ".repeat(8).strip()), null)), null,
                TestOwners.OWNER);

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
        TestResultsResult runResult = testSync.results(Seeds.AUTHOR, TestResultsCommand.of(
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
        clientWithTheLongestId();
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
        jdbc.sql("INSERT INTO oauth_key_request (id, requested_by, requested_at, fulfilled_at, new_key_id, note) VALUES (:id, :by, :ts, "
                + "NULL, NULL, :note)")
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
        String request = UriComponentsBuilder.newInstance()
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "vp-state")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", RESOURCE_URI)
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();
        String readyPath = UriComponentsBuilder.fromPath("/oauth/authorize/ready")
                .queryParam("denied", "true")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("state", "vp-state")
                .build().toUriString();

        return new SeededData(project, milestoneId, issueId, specId, taskId, adrId, deliverableId,
                verificationId, "/oauth/authorize/consent" + request, "/oauth/authorize" + request, readyPath, attachmentId,
                testCaseId, runResult.runId(), sharedRuleSetCode);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
