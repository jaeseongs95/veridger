// SPDX-License-Identifier: AGPL-3.0-or-later

// The Tabulator v6.7.1 data grids of the admin lists: a server-rendered <table> inside a .table-wrap becomes a grid that
// keeps the server's DOM nodes (links, badges, CSRF forms) without reparsing them, sorts, filters and collapses columns on a
// narrow screen. Strict CSP: no eval, no inline style attribute in the markup, no <style> element.
//
// The width a column asks for comes from its content, measured in the font the page draws it with: the longest word that
// must not be cut, a badge or a button kept whole, an id kept on one line, the buttons of an action column side by side, and
// the space Tabulator puts around a header title and a cell. The grid sets the widths of its columns itself, so that they
// fill it: the room left over is shared out, and a crowded grid on a desktop shrinks its columns in steps (first a long word
// of a long text is broken, then an id may wrap, then a row of buttons, then any word is broken onto two lines while the
// number of a record stays whole, and only when nothing else can give is such a number wrapped, too; a title of a column, a
// badge and a button stay whole). A column of long texts that breaks its words takes room from the columns that are wider
// than it. The columns that do not fit even then are collapsed: their content moves, with its title, into a list under the
// cells of its row. A column
// the owner widens takes the room of the others. The widths follow the grid's own size (ResizeObserver): a sidebar, a zoom
// level or a window size that changes the width of the grid lays the columns out again. The rows and the headers stay the
// same elements then, so a focused button keeps its focus.

import { isSafeInternalHref, message } from "./dom.js";
import { isDesktopLayout, isMobileShell, whenLayoutChanges } from "./shell.js";
import { formatLocalTimes } from "./local-time.js";

// What the grids use of Tabulator (vendor/tabulator.min.js), which has no types of its own: its documented calls only.
/**
 * @typedef {Object} GridRow
 * @property {function(): Object<string, *>} getData
 * @property {function(): HTMLElement} getElement
 * @property {function(string): GridCell} getCell
 */
/**
 * @typedef {Object} GridCell
 * @property {function(): GridRow} getRow
 * @property {function(): HTMLElement} getElement
 */
/**
 * @typedef {Object} GridColumn
 * @property {function(): string} getField
 * @property {function(): Object<string, *>} getDefinition
 * @property {function(): HTMLElement} getElement
 * @property {function(): GridCell[]} getCells
 * @property {function(): number} getWidth
 * @property {function(number): void} setWidth
 * @property {function(): boolean} isVisible
 * @property {function(): void} show
 * @property {function(): void} hide
 */
/**
 * @typedef {Object} GridOptions
 * @property {Object[]} data
 * @property {Object[]} columns
 * @property {string} layout
 * @property {boolean} autoResize
 * @property {boolean} movableColumns
 * @property {boolean} resizableColumnFit
 * @property {string} renderHorizontal
 * @property {string} renderVertical
 * @property {string} headerSortClickElement
 * @property {Object} columnDefaults
 * @property {function(): HTMLElement} placeholder
 * @property {function(GridRow): void} rowFormatter
 */
/**
 * @typedef {Object} Grid
 * @property {boolean} destroyed
 * @property {function(): GridColumn[]} getColumns
 * @property {function(string): GridColumn} getColumn
 * @property {function(): {field: string, dir: string}[]} getSorters
 * @property {function(string, string): void} setSort
 * @property {function(function(Object): boolean): void} setFilter
 * @property {function(string): number} getDataCount
 * @property {function(Object[]): Promise<void>} replaceData
 * @property {function(boolean): void} redraw
 * @property {function(string, function(...*): void): void} on
 * @property {function(): void} destroy
 */
/**
 * An item of the attention queue, as the server sends it.
 * @typedef {Object} AttentionItem
 * @property {string} id
 * @property {string} title
 * @property {string} itemHref
 * @property {string} kind
 * @property {string} kindLabel
 * @property {string} entity
 * @property {string} entityLabel
 * @property {string} ownerLabel
 * @property {string} updatedAtIso
 * @property {string} projectId
 * @property {string} projectName
 */
/**
 * One table of the page and the grid that took its place.
 * @typedef {Object} GridRecord
 * @property {Grid|null} tabulator
 * @property {HTMLElement} host
 * @property {HTMLElement} wrap
 * @property {string} tbodyId
 * @property {Object[]} specs
 * @property {Map<string, number>} ownerWidths the widths of the columns the owner resized, by field: they outlive the layouts
 * @property {Set<string>} collapsed the fields of the columns whose content is in the lists under the rows
 * @property {number} observedWidth
 * @property {Object[]} rowsData
 * @property {number} total
 * @property {boolean} showProjectCol
 * @property {boolean} built
 * @property {boolean} destroyed
 * @property {string} fontSize the size of the text that the columns were measured with
 * @property {boolean} needsLayout whether the columns wait to be measured until the grid is shown
 * @property {(function(Object): boolean)|null} pendingFilter
 * @property {Promise<void>} buildSettled resolves once the grid is built, or its page was left before that
 * @property {(function(): void)|null} settleBuild
 * @property {HTMLElement|null} sortNote
 * @property {HTMLElement|null} sortStatus
 */

/**
 * The class that vendor/tabulator.min.js makes a global of the page; undefined when that script did not load.
 * @returns {(new (host: HTMLElement, options: GridOptions) => Grid)|undefined}
 */
function gridClass() {
  const page = /** @type {{Tabulator: (new (host: HTMLElement, options: GridOptions) => Grid)|undefined}} */ (window);
  return page.Tabulator;
}

const instances = new Map();
let sortNoteSeq = 0;
const byTargetId = new Map();
const byWrap = new Map();
let pendingBuilds = 0;
let resizeObserver = null;
const collator = new Intl.Collator(undefined, { numeric: true });

// The narrowest a column gets (px), also while the owner drags its edge: the least size of a target.
const NARROWEST = 24;

// Text that may break anywhere (ids, addresses, hashes), and text that is not shown.
const TOKEN_SELECTOR = ".cell-id, code, .code, .fingerprint, .session-id, kbd, samp, pre";
const SKIPPED_SELECTOR = ".sr-only, .cell-label, [hidden], .verification-targets-full";
// Elements kept whole on one line.
const ATOMIC_SELECTOR = ".badge, button, a.button, summary.button, .time-part";
const ACTION_GROUP_SELECTOR = ".project-actions, .action-btn-group";

function resolveReadyIfIdle() {
  if (pendingBuilds === 0) {
    document.documentElement.dataset.vgGridsReady = "true";
    document.dispatchEvent(new CustomEvent("veridger:grids-ready"));
  }
}

function textOfCell(cellEl) {
  const clone = cellEl.cloneNode(true);
  clone.querySelectorAll(".cell-label, .sr-only").forEach((el) => el.remove());
  return (clone.textContent || "").replace(/\s+/g, " ").trim();
}

function extractSortValue(cellEl, kind) {
  if (cellEl.dataset.sortValue !== undefined) {
    return cellEl.dataset.sortValue;
  }
  if (kind === "time") {
    const timeEl = cellEl.querySelector("time[datetime]");
    return timeEl ? (timeEl.getAttribute("datetime") || "") : "";
  }
  const raw = textOfCell(cellEl);
  if (kind === "number") {
    const match = raw.match(/[+-]?(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?/);
    if (!match) { return Number.NEGATIVE_INFINITY; }
    const parsed = Number(match[0].replace(/,/g, ""));
    return Number.isFinite(parsed) ? parsed : Number.NEGATIVE_INFINITY;
  }
  return raw.toLowerCase();
}

// ---- Measuring text in the font of the page -------------------------------------------------------------------------

// null when the browser has no canvas (it is out of memory, or an extension blocks it): the tables then stay tables
const ruler = document.createElement("canvas").getContext("2d");

function px(value) {
  const parsed = Number.parseFloat(value);
  return Number.isFinite(parsed) ? parsed : 0;
}

/**
 * The styles of the elements inside {@code root}, for one round of measuring that changes nothing on the page. Elements of
 * one kind (the same tag, classes and column, inside elements of one kind) are drawn alike, so the browser is asked for the
 * style and the drawn width of each kind once: how often depends on what the columns hold, not on how many rows there are.
 * @param {HTMLElement} root
 */
function styleReader(root) {
  const kinds = new Map();
  const kindOfElement = new Map([[root, 0]]);
  const styles = new Map();
  const widths = new Map();
  const kindOf = (el) => {
    let kind = kindOfElement.get(el);
    if (kind === undefined) {
      const looks = [kindOf(el.parentElement), el.tagName, el.getAttribute("class"), el.getAttribute("tabulator-field"),
        el.hasAttribute("hidden")].join("|");
      kind = kinds.get(looks) ?? kinds.size + 1;
      kinds.set(looks, kind);
      kindOfElement.set(el, kind);
    }
    return kind;
  };
  const once = (map, key, read) => {
    if (!map.has(key)) { map.set(key, read()); }
    return map.get(key);
  };
  return {
    /** The style of {@code el}, or of its generated box {@code pseudo}. */
    of: (el, pseudo = "") => once(styles, kindOf(el) + pseudo, () => getComputedStyle(el, pseudo || null)),
    /** The width {@code el} is drawn with. */
    drawnWidth: (el) => once(widths, kindOf(el), () => el.getBoundingClientRect().width)
  };
}

function fontOf(style) {
  return style.font || [style.fontStyle, style.fontWeight, style.fontSize, style.fontFamily].join(" ");
}

/** The width of {@code text} drawn with the font, the case and the letter spacing of {@code style}. */
function textWidth(text, style) {
  ruler.font = fontOf(style);
  const shown = style.textTransform === "uppercase" ? text.toUpperCase() : text;
  return ruler.measureText(shown).width + px(style.letterSpacing) * Array.from(shown).length;
}

/** The padding and border of {@code style} at the start and at the end of a line. */
function inlineChrome(style) {
  return px(style.paddingLeft) + px(style.paddingRight) + px(style.borderLeftWidth) + px(style.borderRightWidth);
}

function isShown(el, style) {
  return !el.matches(SKIPPED_SELECTOR) && style.display !== "none" && style.position !== "absolute"
    && style.position !== "fixed";
}

/** The width of a box without text (an icon, the track of a switch): as wide as it is drawn, or as its style makes it. */
function boxWidth(el, styles) {
  const drawn = styles.drawnWidth(el);
  const style = styles.of(el);
  return drawn > 0 ? drawn : Math.max(px(style.width), px(style.minWidth));
}

/**
 * The width of the generated box {@code pseudo} ({@code ::before} or {@code ::after}) of {@code el} in its line with its
 * margins (the dot of a badge), or 0 when it has none.
 */
function pseudoWidth(el, pseudo, styles) {
  const style = styles.of(el, pseudo);
  if (!style.content || style.content === "none" || style.content === "normal" || style.display === "none"
      || style.position === "absolute" || style.position === "fixed") {
    return 0;
  }
  const text = /^".*"$/.test(style.content) ? style.content.slice(1, -1) : "";
  const box = text ? textWidth(text, style) : Math.max(px(style.width), px(style.minWidth));
  return box > 0 ? box + inlineChrome(style) + px(style.marginLeft) + px(style.marginRight) : 0;
}

/**
 * The width of {@code el} laid out on one line: its text, its children and its generated boxes side by side with the gap
 * between them, its padding and border.
 */
function oneLineWidth(el, styles) {
  const style = styles.of(el);
  if (!isShown(el, style)) { return 0; }
  if (!/\S/.test(el.textContent || "")) { return boxWidth(el, styles); }
  let width = 0;
  let parts = 0;
  for (const pseudo of ["::before", "::after"]) {
    const box = pseudoWidth(el, pseudo, styles);
    if (box > 0) {
      width += box;
      parts += 1;
    }
  }
  for (const node of el.childNodes) {
    if (node.nodeType === Node.TEXT_NODE) {
      const text = node.data.replace(/\s+/g, " ").trim();
      if (text) {
        width += textWidth(text, style);
        parts += 1;
      }
    } else if (node.nodeType === Node.ELEMENT_NODE) {
      const childWidth = oneLineWidth(node, styles);
      if (childWidth > 0) {
        const childStyle = styles.of(node);
        width += childWidth + px(childStyle.marginLeft) + px(childStyle.marginRight);
        parts += 1;
      }
    }
  }
  if (parts === 0) { return boxWidth(el, styles); }
  if (parts > 1) {
    const laidOut = /flex|grid/.test(style.display);
    width += (laidOut ? px(style.columnGap) : textWidth(" ", style)) * (parts - 1);
  }
  return width + inlineChrome(style);
}

function atomicElements(root) {
  return Array.from(root.querySelectorAll(ATOMIC_SELECTOR)).filter((el) =>
    !el.closest(SKIPPED_SELECTOR) && !el.parentElement.closest(ATOMIC_SELECTOR));
}

/** Whether {@code style} puts its children side by side on one line: a flex row that does not wrap. */
function isOneLineRow(style) {
  return /flex/.test(style.display) && !style.flexDirection.startsWith("column") && style.flexWrap === "nowrap";
}

/**
 * Whether {@code el} is a row that no width can cut: a flex row that does not wrap and holds nothing but whole pieces
 * (buttons, badges), as the attachment actions do. A form that holds nothing but one such piece (a button that sends its
 * hidden fields) is that piece. A row that also holds text or a link may shrink that part instead.
 */
function isUnbreakableRow(el, styles) {
  if (!isOneLineRow(styles.of(el))) { return false; }
  const shown = Array.from(el.children).filter((child) => isShown(child, styles.of(child)));
  return shown.length > 1 && shown.every((child) => child.matches(ATOMIC_SELECTOR) || isFormOfOnePiece(child, styles));
}

/** Whether {@code el} is a form whose only shown child is a whole piece (a button, a badge). */
function isFormOfOnePiece(el, styles) {
  if (el.tagName !== "FORM") { return false; }
  const shown = Array.from(el.children).filter((child) => isShown(child, styles.of(child)));
  return shown.length === 1 && shown[0].matches(ATOMIC_SELECTOR);
}

/** The row a whole piece {@code el} sits in: its parent, or the parent of the form that holds nothing but it. */
function rowOf(el, styles) {
  const parent = el.parentElement;
  return isFormOfOnePiece(parent, styles) ? parent.parentElement : parent;
}

/**
 * What the content of one column needs, from the holders of its nodes in the grid: the widest piece that must stay whole (a
 * word, a badge, a button; {@code whole}), the widest badge or button alone ({@code piece}), the widest row of buttons that a
 * flex row keeps on one line, which no step may cut ({@code fixed}), an id on one line ({@code token}), the number of a record
 * in a list on one line ({@code number}), the buttons of a row
 * side by side ({@code row}) and the widest single button ({@code button}); and a width of "0" in the font of the cells.
 */
function measureContent(cells, { isAction, isToken }, styles) {
  const content = { whole: 0, piece: 0, fixed: 0, token: 0, number: 0, row: 0, button: 0, zero: 0 };
  for (const cell of cells) {
    if (content.zero === 0) { content.zero = textWidth("0", styles.of(cell)); }
    const buttons = atomicElements(cell).map((el) => ({ el, width: oneLineWidth(el, styles) })).filter((b) => b.width > 0);
    buttons.forEach(({ width }) => { content.piece = Math.max(content.piece, width); });
    content.whole = Math.max(content.whole, content.piece);
    // buttons in a flex row that does not wrap (the attachment actions) never part: the row is one piece no width cuts
    new Set(buttons.map(({ el }) => rowOf(el, styles)).filter((p) => p !== cell && isUnbreakableRow(p, styles)))
      .forEach((row) => { content.fixed = Math.max(content.fixed, oneLineWidth(row, styles)); });
    if (isAction) {
      const group = cell.querySelector(ACTION_GROUP_SELECTOR);
      const row = group ? oneLineWidth(group, styles)
        : buttons.reduce((sum, b) => sum + b.width, 0) + textWidth(" ", styles.of(cell)) * Math.max(0, buttons.length - 1);
      content.row = Math.max(content.row, row);
      buttons.forEach(({ width }) => { content.button = Math.max(content.button, width); });
      continue;
    }
    const number = cell.matches(".results-table .cell-id") ? cell.querySelector(":scope > a") : null;
    if (number) { content.number = Math.max(content.number, oneLineWidth(number, styles)); }
    const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const parent = node.parentElement;
      if (parent.closest(SKIPPED_SELECTOR) || parent.closest(ATOMIC_SELECTOR)) { continue; }
      if (parent.closest(TOKEN_SELECTOR)) {
        if (isToken) { content.token = Math.max(content.token, oneLineWidth(parent.closest(TOKEN_SELECTOR), styles)); }
        continue;
      }
      if (endsInEllipsis(parent, cell, styles)) { continue; }
      const style = styles.of(parent);
      const around = chromeAround(parent, cell, styles);
      for (const word of node.data.trim().split(/\s+/)) {
        const cleaned = word.replace(/^[(\[]+/, "").replace(/[.,;:!?)\]]+$/, "");
        if (cleaned) { content.whole = Math.max(content.whole, textWidth(cleaned, style) + around); }
      }
    }
  }
  return content;
}

/** The padding and border of the boxes that a text of {@code el} is in (the tag of a milestone), without {@code cell} itself. */
function chromeAround(el, cell, styles) {
  let width = 0;
  for (let at = el; at !== cell; at = at.parentElement) { width += inlineChrome(styles.of(at)); }
  return width;
}

/** Whether the page shortens the text of {@code el} with an ellipsis (it or an element up to {@code cell}): such text fits any width. */
function endsInEllipsis(el, cell, styles) {
  for (let at = el; at !== cell.parentElement; at = at.parentElement) {
    const style = styles.of(at);
    if (style.textOverflow === "ellipsis" && style.overflowX !== "visible") { return true; }
  }
  return false;
}

function widestWord(text, style) {
  return text.trim().split(/\s+/).filter(Boolean).reduce((max, word) => Math.max(max, textWidth(word, style)), 0);
}

/**
 * The narrowest width the content of a header title {@code el} is laid out in without cutting a word: the widest word of its
 * text or of a child, and in a row of flex items (a sort link: its label, the gap and the arrow) the items side by side, each
 * at its own narrowest. Upper case and letter spacing are included; the padding and border of {@code el} are not.
 */
function headerContentWidth(el, styles) {
  const style = styles.of(el);
  const row = isOneLineRow(style);
  let widest = 0;
  let sum = 0;
  let parts = 0;
  for (const node of el.childNodes) {
    let width = 0;
    if (node.nodeType === Node.TEXT_NODE) {
      width = widestWord(node.data, style);
    } else if (node.nodeType === Node.ELEMENT_NODE) {
      const childStyle = styles.of(node);
      if (!isShown(node, childStyle)) { continue; }
      width = (childStyle.whiteSpace === "nowrap" ? oneLineWidth(node, styles)
        : headerContentWidth(node, styles) + inlineChrome(childStyle))
        + px(childStyle.marginLeft) + px(childStyle.marginRight);
    }
    if (width > 0) {
      widest = Math.max(widest, width);
      sum += width;
      parts += 1;
    }
  }
  return row ? sum + px(style.columnGap) * Math.max(0, parts - 1) : widest;
}

/**
 * The upper limits of what one column asks for, as numbers of "0" widths of the cell font: --vg-word-max-ch (a word or a
 * badge), --vg-token-max-ch (an id) and --vg-actions-max-ch (a row of buttons) of the .table-wrap, and --vg-col-min-ch, the
 * narrowest a column gets on a desktop when even cut words do not make the columns fit. --vg-wide-min-ch is what a column of
 * long texts gets first out of the room left over.
 */
function limitsOf(wrap) {
  const style = getComputedStyle(wrap);
  const ch = (name) => px(style.getPropertyValue(name));
  return {
    word: ch("--vg-word-max-ch"),
    longWord: ch("--vg-long-word-ch"),
    token: ch("--vg-token-max-ch"),
    actions: ch("--vg-actions-max-ch"),
    column: ch("--vg-col-min-ch"),
    wide: ch("--vg-wide-min-ch")
  };
}

/**
 * The widths of one column on a desktop, from the widest to the narrowest step: {@code base} (an id on one line, the buttons
 * side by side), {@code longWordsBreak} (a column of long texts may break a word longer than an ordinary one, so that the ids of
 * the other columns stay whole), {@code wordSafe} (no word, badge or switch is cut; an id may wrap), {@code buttonsWrap} (the
 * buttons of a row may wrap), {@code last} (a word of a cell may be broken onto two lines, but not the number of a record) and
 * {@code tight} (the number of a record may be broken, too; only this decides whether the columns fit). What would be cut off
 * instead of broken, a word of the header, a badge, a button, a switch and a row of buttons that does not wrap, never is.
 */
function columnWidths(spec, limits) {
  const { content, headerWord, chrome } = spec.measure;
  const cap = (value, chCount) => (chCount > 0 && content.zero > 0 ? Math.min(value, chCount * content.zero) : value);
  const header = Math.ceil(headerWord + chrome.header);
  const cell = (value) => Math.max(NARROWEST, Math.ceil(value + chrome.cell));
  const fixed = content.fixed > 0 ? cell(content.fixed) : 0;
  const uncut = Math.max(header, fixed, cell(content.piece));
  const numbered = content.number > 0 ? cell(content.number) : 0;
  const wordSafe = Math.max(uncut, numbered, cell(cap(content.whole, limits.word)));
  let base = wordSafe;
  let buttonsWrap = wordSafe;
  if (spec.isAction) {
    base = Math.max(header, fixed, cell(cap(content.row, limits.actions)));
    buttonsWrap = Math.max(header, fixed, cell(content.button));
  } else if (spec.isToken) {
    base = Math.max(wordSafe, cell(cap(content.token, limits.token)));
  }
  if (spec.hasToggle) { return unshrinking(base); }
  const tight = Math.max(uncut, limits.column > 0 ? Math.min(buttonsWrap, cell(limits.column * content.zero)) : buttonsWrap);
  const last = Math.max(tight, numbered);
  let longWordsBreak = wordSafe;
  if (spec.isToken) {
    longWordsBreak = base;
  } else if (spec.isWide) {
    longWordsBreak = Math.max(uncut, cell(cap(content.whole, limits.longWord)));
  }
  return { base, longWordsBreak, wordSafe, buttonsWrap, last, tight };
}

/** The steps of a column that keeps {@code width}, down to {@code floor} once the other columns have no more to give. */
function unshrinking(width, floor = width) {
  return { base: width, longWordsBreak: width, wordSafe: width, buttonsWrap: width, last: floor, tight: floor };
}

function classify(th, sampleCells) {
  const isAction = th.classList.contains("col-actions")
    || sampleCells.some((c) => c.classList.contains("cell-actions"))
    || th.querySelector(".sr-only") !== null;
  const isNum = th.classList.contains("num")
    || sampleCells.some((c) => c.classList.contains("num"));
  const isTime = th.classList.contains("col-time")
    || th.classList.contains("col-expiry")
    || sampleCells.some((c) => c.classList.contains("cell-time") || c.querySelector("time[datetime]") !== null);
  const isWide = sampleCells.some((c) =>
    c.classList.contains("cell-title")
    || c.classList.contains("cell-reason")
    || c.classList.contains("session-cell")
    || c.classList.contains("project-description")
    || c.classList.contains("cell-deliverable-target")
    || c.classList.contains("oauth-redirects")
    || c.classList.contains("pre-wrap"));
  const isTarget = sampleCells.some((c) => c.querySelector(".cell-target") !== null || c.classList.contains("cell-targets"));
  const isId = th.classList.contains("col-id")
    || sampleCells.some((c) => c.classList.contains("cell-id") || c.classList.contains("code"));
  const hasToggle = sampleCells.some((c) => c.querySelector(".project-toggle-btn") !== null);
  return { isAction, isNum, isTime, isWide, isTarget, isToken: isId && !isWide, hasToggle };
}

// How much of the space left over a column takes: the long texts and the buttons more than the short values.
function growOf(kind) {
  if (kind.isAction || kind.isWide) { return 3; }
  return kind.isTarget ? 2 : 1;
}

function detectColumnSpec(th, colIndex, cells) {
  const kind = classify(th, cells);
  const priority = th.classList.contains("col-p3") ? 3 : (th.classList.contains("col-p2") ? 2 : 1);

  const sortLink = th.querySelector("a.date-sort");
  const titleText = (th.textContent || "").replace(/\s+/g, " ").trim();
  const sortKind = kind.isTime ? "time" : (kind.isNum ? "number" : "text");
  const colDef = {
    title: titleText,
    field: "c" + colIndex,
    hozAlign: kind.isNum ? "right" : "left",
    headerHozAlign: kind.isNum ? "right" : "left",
    headerSort: !kind.isAction && !sortLink,
    // an edge to drag in the header alone: one in every cell would be thousands of elements in a long list
    resizable: kind.isAction ? false : "header",
    sorter: sortKind === "number" ? "number" : (a, b) => collator.compare(String(a ?? ""), String(b ?? "")),
    formatter: (/** @type {GridCell} */ cell) => cell.getRow().getData()["__n_" + colIndex],
    titleFormatter: () => {
      const span = document.createElement("span");
      if (sortLink) {
        span.dataset.vgSortHeader = "";
        span.appendChild(sortLink);
      } else {
        span.textContent = titleText;
      }
      return span;
    }
  };
  return { colDef, sortKind, title: titleText, collapseOrder: colIndex === 0 ? 0 : priority, measure: null, ...kind };
}

/**
 * Measures the columns inside the grid, where the nodes of the cells are drawn: the content in its own styles, and the space
 * Tabulator puts around a header title (padding, sort arrow, border) and inside a cell. A collapsed column keeps what was
 * measured before: its header is not drawn, and its nodes are in the list under the row, in the smaller font of that list.
 * @param {GridRecord} record
 */
function measureColumns(record) {
  const styles = styleReader(record.host);
  record.specs.forEach((spec) => {
    const column = record.tabulator.getColumn(spec.colDef.field);
    const colEl = column.getElement();
    const holder = colEl.querySelector(".tabulator-col-title-holder");
    // the title has the width of the holder less the sort arrow and the gap before it
    const sorter = holder.querySelector(".tabulator-col-sorter");
    const sorterWidth = sorter && styles.of(sorter).display !== "none"
      ? sorter.getBoundingClientRect().width + px(styles.of(holder).columnGap) : 0;
    // the holders of the nodes, in the rows that are drawn (a row that the filter leaves out has no font); a holder keeps the
    // classes of the server's cell, and with them the padding some lists give a cell
    const cells = column.getCells().map((cell) => cell.getElement()).filter((el) => el.isConnected);
    const holders = cells.map((el) => el.firstElementChild).filter((el) => el?.matches("[data-vg-cell]"));
    spec.measure = {
      headerWord: headerContentWidth(holder.querySelector(".tabulator-col-title"), styles),
      content: measureContent(holders, spec, styles),
      chrome: {
        header: colEl.getBoundingClientRect().width - holder.getBoundingClientRect().width + sorterWidth,
        cell: holders.length > 0 ? inlineChrome(styles.of(cells[0])) + inlineChrome(styles.of(holders[0])) : 0
      }
    };
  });
}

const sumOf = (values) => values.reduce((sum, value) => sum + value, 0);

/**
 * {@code amount} whole pixels shared out in proportion to {@code weights}, the remainders to the largest fractions. No share
 * is larger than its weight when {@code amount} is not larger than the sum of the weights.
 */
function wholeShares(weights, amount) {
  const total = sumOf(weights);
  if (amount <= 0 || total <= 0) { return weights.map(() => 0); }
  const exact = weights.map((weight) => (weight * amount) / total);
  const shares = exact.map(Math.floor);
  let rest = amount - sumOf(shares);
  exact.map((value, i) => ({ i, fraction: value - shares[i] }))
    .filter(({ fraction }) => fraction > 0)
    .sort((a, b) => b.fraction - a.fraction)
    .forEach(({ i }) => {
      if (rest > 0) { shares[i] += 1; rest -= 1; }
    });
  return shares;
}

/**
 * Takes {@code excess} pixels off {@code widths}, no column below its floor, each column in proportion to the room it has
 * above its floor. Answers the pixels still over.
 */
function shrink(widths, floors, excess) {
  const rooms = widths.map((width, i) => Math.max(0, width - floors[i]));
  const taken = Math.min(Math.max(0, excess), sumOf(rooms));
  wholeShares(rooms, taken).forEach((cut, i) => { widths[i] -= cut; });
  return Math.max(0, excess - taken);
}

/**
 * Gives a column of long texts that is narrower than it needs to keep its words whole the room of the columns that are wider
 * than it, pixel by pixel from the widest, none below its {@code last} step: the long text does not pay for what a less
 * important column keeps. A row of buttons and a width the owner chose stay as they are.
 */
function favourLongText(columns, widths) {
  for (;;) {
    let text = -1;
    columns.forEach(({ spec, chosen, steps }, i) => {
      if (spec.isWide && !chosen && widths[i] < steps.wordSafe && (text < 0 || widths[i] < widths[text])) { text = i; }
    });
    if (text < 0) { return; }
    let donor = -1;
    columns.forEach(({ spec, chosen, steps }, i) => {
      if (!spec.isWide && !spec.isAction && !chosen && widths[i] > steps.last && widths[i] >= widths[text]
          && (donor < 0 || widths[i] > widths[donor])) { donor = i; }
    });
    if (donor < 0) { return; }
    widths[donor] -= 1;
    widths[text] += 1;
  }
}

/**
 * The widths of the columns of a grid {@code containerWidth} wide, by field; a column that is not in the answer does not fit
 * and is collapsed. The widths fill the grid exactly. Columns that do not fit even at their narrowest step (on a desktop; at
 * the width their content asks for elsewhere) are left out, those of the lowest priority (col-p3 before col-p2) and the last
 * ones first, never the first column. When the content of the others fits, the room left over goes first to the columns of
 * long texts, up to a readable line (--vg-wide-min-ch), and then to all of them by {@link growOf}; when it does not, they
 * shrink step by step to the width of the grid.
 *
 * A column the owner resized keeps that width: the room left over goes to the other columns, and it gives room only in the
 * last step, once the other columns have no more to give.
 * @param {GridRecord} record
 * @param {number} containerWidth
 * @returns {Map<string, number>}
 */
function columnLayout(record, containerWidth) {
  const limits = limitsOf(record.wrap);
  const desktop = isDesktopLayout();
  const room = Math.floor(containerWidth);
  let columns = record.specs.map((spec) => {
    const asked = columnWidths(spec, limits);
    const steps = desktop ? asked : unshrinking(asked.base);
    const chosen = record.ownerWidths.get(spec.colDef.field);
    return { spec, chosen: chosen !== undefined,
      steps: chosen === undefined ? steps : unshrinking(Math.max(steps.tight, chosen), steps.tight) };
  });
  while (columns.length > 1 && sumOf(columns.map(({ steps }) => steps.tight)) > room) {
    const first = columns.reduce((a, b) => (b.spec.collapseOrder >= a.spec.collapseOrder ? b : a));
    columns = columns.filter((column) => column !== first);
  }
  const widths = columns.map(({ steps }) => steps.base);
  let excess = sumOf(widths) - room;
  if (excess <= 0) {
    const everyColumnChosen = columns.every(({ chosen }) => chosen);
    const weights = columns.map(({ spec, chosen }) => (everyColumnChosen || !chosen ? growOf(spec) : 0));
    const add = (shares) => shares.forEach((extra, i) => { widths[i] += extra; });
    const readable = columns.map(({ spec }, i) => (weights[i] > 0 && spec.isWide
      ? Math.max(0, Math.ceil(limits.wide * spec.measure.content.zero + spec.measure.chrome.cell) - widths[i]) : 0));
    const first = Math.min(-excess, sumOf(readable));
    add(wholeShares(readable, first));
    add(wholeShares(weights, -excess - first));
  } else {
    for (const step of ["longWordsBreak", "wordSafe", "buttonsWrap", "last", "tight"]) {
      excess = shrink(widths, columns.map(({ steps }) => steps[step]), excess);
    }
    favourLongText(columns, widths);
    // the first column alone in a grid that is narrower than it: it has the width of the grid
    widths[0] = Math.max(NARROWEST, widths[0] - excess);
  }
  return new Map(columns.map(({ spec }, i) => [spec.colDef.field, widths[i]]));
}

/**
 * Puts the content of each cell of {@code row} where it is shown: into the cell of its column, or, when the column is
 * collapsed, with the title of the column into the list under the cells.
 * @param {GridRecord} record
 * @param {GridRow} row
 */
function placeContent(record, row) {
  const data = row.getData();
  const rowEl = row.getElement();
  const items = [];
  record.specs.forEach(({ colDef, title }) => {
    const node = data["__n_" + colDef.field.slice(1)];
    if (record.collapsed.has(colDef.field)) {
      const item = document.createElement("div");
      item.dataset.vgCollapseItem = "";
      const dt = document.createElement("dt");
      dt.textContent = title;
      const dd = document.createElement("dd");
      dd.append(node);
      item.append(dt, dd);
      items.push(item);
    } else {
      const cellEl = row.getCell(colDef.field).getElement();
      if (node.parentElement !== cellEl) { cellEl.replaceChildren(node); }
    }
  });
  rowEl.querySelector(":scope > .tabulator-responsive-collapse")?.remove();
  if (items.length === 0) { return; }
  const under = document.createElement("div");
  under.className = "tabulator-responsive-collapse";
  under.setAttribute("role", "cell");
  const list = document.createElement("dl");
  list.dataset.vgCollapseList = "";
  list.append(...items);
  under.append(list);
  rowEl.insertBefore(under, rowEl.querySelector(":scope > [data-vg-waiver-note]"));
}

/** The roles of a table around the rows: Tabulator marks its elements up as a grid, whose cells the arrow keys would walk. */
function syncTableRoles(host) {
  const setRole = (selector, role) => host.querySelectorAll(selector).forEach((el) => el.setAttribute("role", role));
  host.setAttribute("role", "table");
  // a table owns its rows by where they stand; Tabulator says so once more, as a grid would
  host.removeAttribute("aria-owns");
  setRole(".tabulator-header, .tabulator-table", "rowgroup");
  setRole(".tabulator-header > *, .tabulator-header-contents, .tabulator-col-resize-handle, .tabulator-tableholder", "none");
  setRole(".tabulator-headers", "row");
  setRole(".tabulator-col", "columnheader");
  host.querySelector(".tabulator-tableholder").removeAttribute("tabindex");
}

/** The roles of the cells of a row; a cell that was the header of its row (<th scope="row">) stays it, with the name the server gave it. */
function syncRowRoles(rowEl) {
  rowEl.setAttribute("role", "row");
  rowEl.querySelectorAll(":scope > .tabulator-cell").forEach((cell) => {
    const header = cell.querySelector(":scope > [data-vg-row-header]");
    cell.setAttribute("role", header ? "rowheader" : "cell");
    if (header?.dataset.vgRowLabel) { cell.setAttribute("aria-label", header.dataset.vgRowLabel); }
  });
}

/**
 * Lays the columns out for the width of the grid: only what differs is set, on the columns that are there, so that the
 * elements the owner holds or focuses stay.
 * @param {GridRecord} record
 */
function layOutColumns(record) {
  const width = record.host.clientWidth;
  if (width <= 0) { return; }
  const widths = columnLayout(record, width);
  keepFocus(record, () => {
    collapseColumns(record, record.specs.map((spec) => spec.colDef.field).filter((field) => !widths.has(field)));
    widths.forEach((columnWidth, field) => {
      const column = record.tabulator.getColumn(field);
      if (column.getWidth() !== columnWidth) { column.setWidth(columnWidth); }
    });
  });
}

/** Hides the columns {@code fields}, whose content the rows then show below their cells, and shows the others. */
function collapseColumns(record, fields) {
  const moved = fields.length !== record.collapsed.size || fields.some((field) => !record.collapsed.has(field));
  if (!moved) { return; }
  record.collapsed = new Set(fields);
  record.specs.forEach(({ colDef: { field } }) => {
    const column = record.tabulator.getColumn(field);
    if (record.collapsed.has(field)) { column.hide(); } else { column.show(); }
  });
  // the first column never collapses, so its cells tell the rows that are drawn
  record.tabulator.getColumn("c0").getCells().forEach((cell) => placeContent(record, cell.getRow()));
}

/** Runs {@code work}; a control of the grid that loses the focus because its cell is hidden or it is moved gets it back. */
function keepFocus(record, work) {
  const focused = record.host.contains(document.activeElement) ? document.activeElement : null;
  work();
  if (focused && focused !== document.activeElement) { focused.focus({ preventScroll: true }); }
}

function wrapCellDom(cellEl) {
  const holder = document.createElement("div");
  holder.dataset.vgCell = "";
  const classes = [];
  cellEl.classList.forEach((cls) => {
    if (cls !== "col-p1" && cls !== "col-p2" && cls !== "col-p3") {
      classes.push(cls);
    }
  });
  holder.className = classes.join(" ");
  if (cellEl.title) { holder.title = cellEl.title; }
  if (cellEl.tagName === "TH") {
    holder.dataset.vgRowHeader = "true";
    const label = cellEl.getAttribute("aria-label");
    if (label) { holder.dataset.vgRowLabel = label; }
  }
  while (cellEl.firstChild) {
    const child = cellEl.firstChild;
    if (child.nodeType === Node.ELEMENT_NODE && child.classList.contains("cell-label")) {
      cellEl.removeChild(child);
    } else {
      holder.appendChild(child);
    }
  }
  return holder;
}

function createRowNodesFromTable(tr, specs) {
  const cells = Array.from(tr.children).filter((el) => el.tagName === "TD" || el.tagName === "TH");
  if (cells.length !== specs.length) {
    return null;
  }
  const rowData = {
    __meta: {
      rowClass: tr.className || "",
      searchText: (tr.dataset.searchText || tr.textContent || "").toLowerCase(),
      projectActive: tr.dataset.projectActive || "",
      codeGroup: tr.dataset.codeGroup || "",
      codeState: tr.dataset.codeState || "",
      verificationRow: tr.dataset.verificationRow || "",
      selected: tr.classList.contains("is-selected")
    }
  };
  specs.forEach((spec, idx) => {
    const cellEl = cells[idx];
    rowData["c" + idx] = extractSortValue(cellEl, spec.sortKind);
    rowData["__n_" + idx] = wrapCellDom(cellEl);
  });
  return rowData;
}

/**
 * Measures the columns of a grid and lays them out; a grid that is hidden or not built yet waits until it is shown.
 * @param {GridRecord|undefined} record
 */
function layOutAnew(record) {
  if (!record || record.destroyed) { return; }
  record.needsLayout = !record.built || record.host.offsetWidth === 0;
  if (record.needsLayout) { return; }
  record.fontSize = getComputedStyle(record.host).fontSize;
  keepFocus(record, () => {
    // every column is measured in its own cells
    collapseColumns(record, []);
    measureColumns(record);
    layOutColumns(record);
  });
}

/**
 * Draws the rows of a grid that is shown again, and lays its columns out: Tabulator draws no row while the grid is hidden, so the
 * rows that a filter or an answer has changed since then are not there yet.
 * @param {GridRecord|undefined} record
 */
function drawAnew(record) {
  if (record?.built && !record.destroyed && record.host.offsetWidth > 0) {
    keepFocus(record, () => record.tabulator.redraw(true));
  }
  layOutAnew(record);
}

// The grid's own width changed (the window, the sidebar, the zoom level, a hidden list shown): lay the columns out again. The first
// call tells the width at the first frame, which may already differ from the width that the grid was built for. The columns are laid
// out in the next frame: that changes the height of the grid, which the browser reports as an error when an observer does it.
function onGridResize(entries) {
  requestAnimationFrame(() => entries.forEach((entry) => {
    const record = instances.get(entry.target);
    if (!record || record.destroyed) { return; }
    const width = Math.floor(entry.contentRect.width);
    // a reader who asks the browser for larger text changes what the columns need and not the width of the grid
    const measured = !record.needsLayout && getComputedStyle(record.host).fontSize === record.fontSize;
    if (width === record.observedWidth && measured) { return; }
    record.observedWidth = width;
    if (record.needsLayout) {
      drawAnew(record);
    } else if (!measured) {
      layOutAnew(record);
    } else {
      layOutColumns(record);
    }
  }));
}

// The pager of the list in wrap: it follows the list, before the next list of the page. A page may hold several lists, and
// a list without a pager shows all of its rows.
function pagerOf(wrap) {
  for (let next = wrap.nextElementSibling; next && !next.matches(".table-wrap"); next = next.nextElementSibling) {
    if (next.matches(".pager")) { return next; }
  }
  return null;
}

function stopDescribing(host, noteId) {
  const rest = (host.getAttribute("aria-describedby") || "").split(/\s+/).filter((id) => id && id !== noteId);
  if (rest.length > 0) { host.setAttribute("aria-describedby", rest.join(" ")); }
  else { host.removeAttribute("aria-describedby"); }
}

function upgradeTable(tableEl) {
  const Tabulator = gridClass();
  if (typeof Tabulator !== "function") { return; }
  if (!tableEl || tableEl.dataset.vgUpgraded === "true") { return; }
  const wrap = tableEl.closest(".table-wrap");
  if (!wrap || wrap.classList.contains("table-wrap--matrix")) { return; }
  if (tableEl.classList.contains("grant-matrix")) { return; }

  const thead = tableEl.querySelector(":scope > thead");
  const tbody = tableEl.querySelector(":scope > tbody");
  if (!thead || !tbody) { return; }

  const headerCells = Array.from(thead.querySelectorAll(":scope > tr:first-child > th"));
  if (headerCells.length === 0) { return; }

  const bodyRows = Array.from(tbody.querySelectorAll(":scope > tr"));
  const sampleMatrix = headerCells.map((_, colIdx) =>
    bodyRows
      .filter((tr) => !tr.classList.contains("waiver-row"))
      .map((tr) => Array.from(tr.children).filter((el) => el.tagName === "TD" || el.tagName === "TH")[colIdx])
      .filter(Boolean));

  const specs = headerCells.map((th, idx) => detectColumnSpec(th, idx, sampleMatrix[idx]));
  const rowsData = [];
  for (const tr of bodyRows) {
    if (tr.classList.contains("waiver-row") && rowsData.length > 0) {
      const subTd = tr.querySelector("td");
      if (subTd) {
        const note = document.createElement("div");
        note.className = "waiver-row";
        note.setAttribute("role", "cell");
        note.dataset.vgWaiverNote = "";
        if (subTd.id) { note.id = subTd.id; }
        while (subTd.firstChild) { note.appendChild(subTd.firstChild); }
        rowsData[rowsData.length - 1].__meta.waiverNode = note;
      }
      continue;
    }
    const rowData = createRowNodesFromTable(tr, specs);
    if (rowData) { rowsData.push(rowData); }
  }

  const tableId = tableEl.id || "";
  const tbodyId = tbody.id || "";
  const tableClass = tableEl.className || "";
  const gridKind = tableEl.dataset.gridKind || "";
  const host = document.createElement("div");
  if (tableId) { host.id = tableId; }
  host.className = "veridger-grid" + (tableClass ? " " + tableClass.replace(/\badaptive-table\b/g, "").trim() : "");
  host.dataset.vgHost = "true";
  if (tbodyId) { host.dataset.vgTarget = tbodyId; }
  if (gridKind) { host.dataset.gridKind = gridKind; }
  const ariaLabel = wrap.getAttribute("aria-label") || tableEl.querySelector("caption")?.textContent?.trim();
  if (ariaLabel) { host.setAttribute("aria-label", ariaLabel); }

  tableEl.dataset.vgUpgraded = "true";
  // the page keeps its height until the rows are drawn, so nothing below the list moves up and down again
  wrap.style.minHeight = `${wrap.offsetHeight}px`;
  tableEl.replaceWith(host);

  /** @type {GridRecord} */
  const record = {
    tabulator: null,
    host,
    wrap,
    tbodyId,
    specs,
    ownerWidths: new Map(),
    collapsed: new Set(),
    observedWidth: -1,
    rowsData,
    total: rowsData.length,
    showProjectCol: headerCells.length >= 7,
    built: false,
    destroyed: false,
    fontSize: "",
    needsLayout: true,
    pendingFilter: null,
    buildSettled: Promise.resolve(),
    settleBuild: null,
    sortNote: null,
    sortStatus: null
  };
  let endOfBuild = () => {};
  record.buildSettled = new Promise((resolve) => { endOfBuild = resolve; });

  const tabulator = new Tabulator(host, {
    data: rowsData,
    columns: specs.map((s) => s.colDef),
    layout: "fitColumns",
    // the grid follows its width itself (onGridResize): Tabulator would draw all rows again and drop the focus in them
    autoResize: false,
    movableColumns: true,
    resizableColumnFit: true,
    renderHorizontal: "basic",
    renderVertical: "basic",
    headerSortClickElement: "header",
    columnDefaults: {
      tooltip: false,
      vertAlign: "middle",
      headerWordWrap: true,
      minWidth: NARROWEST,
      // the width until the drawn cells are measured; a column without one is laid out by Tabulator
      width: NARROWEST
    },
    placeholder: () => {
      const el = document.createElement("div");
      el.dataset.vgEmpty = "";
      el.textContent = message("gridEmpty", "No items match the current filters.");
      return el;
    },
    // The state of a row (a failed check, the selected session) is a class of the Tabulator row that the styles of the
    // pages color: the server's row classes are carried over from the table row.
    rowFormatter: (row) => {
      const meta = row.getData().__meta;
      const el = row.getElement();
      if (meta.rowClass) { el.classList.add(...meta.rowClass.split(/\s+/).filter(Boolean)); }
      if (meta.selected) { el.dataset.vgSelected = ""; }
      if (meta.verificationRow) { el.dataset.verificationRow = meta.verificationRow; }
      if (meta.waiverNode) { el.appendChild(meta.waiverNode); }
      if (record.collapsed.size > 0) { placeContent(record, row); }
      syncRowRoles(el);
    }
  });
  record.tabulator = tabulator;

  pendingBuilds += 1;
  document.documentElement.dataset.vgGridsReady = "false";
  host.dataset.vgReady = "false";
  let builtSettled = false;

  const sortableColumns = () => tabulator.getColumns().filter((col) => col.getDefinition().headerSort);

  const syncAriaSort = () => {
    const activeSorters = new Map(tabulator.getSorters()
      .map((s) => [s.field, s.dir === "desc" ? "descending" : "ascending"]));
    sortableColumns().forEach((col) => {
      col.getElement().setAttribute("aria-sort", activeSorters.get(col.getField()) || "none");
    });
  };

  const enhanceSortableHeaders = () => {
    sortableColumns().forEach((col) => {
      const colEl = col.getElement();
      colEl.setAttribute("tabindex", "0");
      colEl.addEventListener("keydown", (event) => {
        if (event.target !== colEl || (event.key !== "Enter" && event.key !== " ")) { return; }
        event.preventDefault();
        const field = col.getField();
        const current = tabulator.getSorters().find((s) => s.field === field);
        tabulator.setSort(field, current && current.dir === "asc" ? "desc" : "asc");
      });
    });
    syncAriaSort();
  };

  record.settleBuild = () => {
    if (builtSettled) { return; }
    builtSettled = true;
    wrap.style.minHeight = "";
    endOfBuild();
    pendingBuilds = Math.max(0, pendingBuilds - 1);
    resolveReadyIfIdle();
  };

  const ensureSortScopeNotice = () => {
    if (record.sortNote || !wrap.parentElement || !pagerOf(wrap)) { return; }
    if (sortableColumns().length === 0) { return; }
    const noteId = "vg-sort-scope-" + (++sortNoteSeq);
    const note = document.createElement("p");
    note.id = noteId;
    note.className = "hint";
    note.dataset.vgSortNote = "";
    note.textContent = message("sortScopeNotice", "Sorting applies to rows on the current page only.");
    const statusEl = document.createElement("span");
    statusEl.className = "sr-only";
    statusEl.setAttribute("role", "status");
    statusEl.setAttribute("aria-live", "polite");
    wrap.parentElement.insertBefore(note, wrap);
    wrap.parentElement.insertBefore(statusEl, wrap);
    const described = host.getAttribute("aria-describedby");
    host.setAttribute("aria-describedby", described ? described + " " + noteId : noteId);
    record.sortNote = note;
    record.sortStatus = statusEl;
  };

  tabulator.on("tableBuilt", () => {
    if (record.destroyed || !host.isConnected) {
      if (!tabulator.destroyed) { tabulator.destroy(); }
      host.replaceChildren();
      record.settleBuild();
      return;
    }
    record.built = true;
    syncTableRoles(host);
    enhanceSortableHeaders();
    ensureSortScopeNotice();
    layOutAnew(record);
    if (record.pendingFilter) {
      const pred = record.pendingFilter;
      record.pendingFilter = null;
      tabulator.setFilter((data) => pred(data.__meta));
    }
    host.dataset.vgReady = "true";
    resizeObserver.observe(host);
    record.settleBuild();
  });
  tabulator.on("dataSorted", (sorters) => {
    syncAriaSort();
    if (record.sortStatus && record.sortNote && Array.isArray(sorters) && sorters.length > 0) {
      const active = sorters[0];
      const col = tabulator.getColumn(active.field);
      const title = col?.getDefinition()?.title || "";
      const dirMark = active.dir === "desc" ? "↓" : "↑";
      record.sortStatus.textContent = title ? title + " " + dirMark + " — " + record.sortNote.textContent
        : record.sortNote.textContent;
    }
  });
  tabulator.on("renderComplete", () => {
    const empty = host.querySelector(".tabulator-placeholder");
    empty?.setAttribute("role", "row");
    empty?.firstElementChild?.setAttribute("role", "cell");
  });
  tabulator.on("columnResized", (column) => {
    record.ownerWidths.set(column.getField(), column.getWidth());
    layOutColumns(record);
  });

  instances.set(host, record);
  byWrap.set(wrap, record);
  if (tbodyId) { byTargetId.set(tbodyId, record); }
}

// Ends the grids whose list is no longer on the page.
function destroyGone() {
  instances.forEach((record, host) => {
    if (record.wrap.isConnected) { return; }
    resizeObserver?.unobserve(host);
    record.destroyed = true;
    record.pendingFilter = null;
    if (record.built && !record.tabulator.destroyed) {
      record.tabulator.destroy();
    }
    if (record.sortNote) { stopDescribing(record.host, record.sortNote.id); }
    record.sortNote?.remove();
    record.sortStatus?.remove();
    record.sortNote = null;
    record.sortStatus = null;
    record.host.replaceChildren();
    record.settleBuild();
    instances.delete(host);
    byWrap.delete(record.wrap);
    if (byTargetId.get(record.tbodyId) === record) { byTargetId.delete(record.tbodyId); }
  });
}

/** Turns the tables of the page into grids (desktop shell only); a grid lasts as long as its list is on the page. */
export function connectGrids(signal) {
  destroyGone();
  if (typeof gridClass() !== "function" || !ruler || isMobileShell()) {
    resolveReadyIfIdle();
    return;
  }
  resizeObserver ??= new ResizeObserver(onGridResize);
  // the sidebar comes or goes with the layout, so the grid may be as wide after the change as it was before
  whenLayoutChanges(() => instances.forEach((record) => {
    if (record.built && !record.needsLayout) { layOutColumns(record); }
  }), signal);
  document.querySelectorAll(".table-wrap:not(.table-wrap--matrix) > table").forEach(upgradeTable);
  resolveReadyIfIdle();
}

/**
 * Shows only the rows of {@code record} whose data matches {@code predicate}, now or once the grid is built.
 * @param {GridRecord|undefined} record
 * @param {function(Object): boolean} predicate
 */
function applyFilterRecord(record, predicate) {
  if (!record) { return null; }
  if (!record.built) {
    record.pendingFilter = predicate;
    const visible = record.rowsData.reduce((count, row) => count + (predicate(row.__meta) ? 1 : 0), 0);
    return { visible, total: record.total };
  }
  record.pendingFilter = null;
  record.tabulator.setFilter((data) => predicate(data.__meta));
  const visible = record.tabulator.getDataCount("active");
  return { visible, total: record.total };
}

function makeBadge(text, extraClass) {
  const span = document.createElement("span");
  span.className = extraClass ? "badge " + extraClass : "badge";
  span.textContent = text;
  return span;
}

/** The content of a grid cell, as {@link wrapCellDom} makes it from a cell of the server. */
function cellContent(className) {
  const cell = document.createElement("div");
  cell.className = className;
  cell.dataset.vgCell = "";
  return cell;
}

function linkOrText(className, href, text) {
  const cell = cellContent(className);
  const inner = document.createElement(href ? "a" : "span");
  if (href) { inner.href = href; }
  inner.textContent = text;
  cell.appendChild(inner);
  return cell;
}

/**
 * The row of the attention grid that shows {@code item}.
 * @param {AttentionItem} item
 * @param {boolean} includeProject whether the grid has a project column
 */
function buildAttentionRowData(item, includeProject) {
  // Column order matches overview.html:
  // 0: ID (link), 1: Kind, 2: Title (link), 3: Entity, 4: Owner, 5: Updated, [6: Project]
  const safeHref = isSafeInternalHref(item.itemHref) ? item.itemHref : "";
  const nKind = linkOrText("", "", item.kindLabel || item.kind || "");
  const nTitle = linkOrText("cell-title", safeHref,
    safeHref ? (item.title || item.id || "") : (item.title || ""));
  const nId = linkOrText("cell-id", safeHref, item.id || "");

  const nEntity = cellContent("cell-tight");
  nEntity.appendChild(makeBadge(item.entityLabel || item.entity || ""));

  const nOwner = linkOrText("cell-owner", "", item.ownerLabel || "—");

  const nTime = cellContent("cell-time");
  if (item.updatedAtIso) {
    const timeEl = document.createElement("time");
    timeEl.setAttribute("datetime", item.updatedAtIso);
    timeEl.textContent = item.updatedAtIso;
    nTime.appendChild(timeEl);
  } else {
    const none = document.createElement("span");
    none.className = "muted";
    none.textContent = "—";
    nTime.appendChild(none);
  }

  const row = {
    __meta: { rowClass: "", searchText: ((item.title || "") + " " + (item.id || "")).toLowerCase() },
    c0: (item.id || "").toLowerCase(),
    __n_0: nId,
    c1: (item.kindLabel || item.kind || "").toLowerCase(),
    __n_1: nKind,
    c2: (item.title || item.id || "").toLowerCase(),
    __n_2: nTitle,
    c3: (item.entityLabel || item.entity || "").toLowerCase(),
    __n_3: nEntity,
    c4: (item.ownerLabel || "").toLowerCase(),
    __n_4: nOwner,
    c5: item.updatedAtIso || "",
    __n_5: nTime
  };

  if (includeProject) {
    row.c6 = (item.projectName || item.projectId || "").toLowerCase();
    row.__n_6 = linkOrText("", "", item.projectName || item.projectId || "");
  }

  return row;
}

/**
 * Replaces the rows of the attention grid in {@code wrapEl} with {@code items}. The answer comes once the grid has taken the
 * rows: true, or false when there is no such grid (any more) or {@code signal} has ended the request for the rows. A grid
 * that refuses the rows rejects.
 */
export async function replaceAttentionRows(wrapEl, items, signal) {
  const record = byWrap.get(wrapEl);
  if (!record) { return false; }
  await record.buildSettled;
  if (record.destroyed || signal.aborted) { return false; }
  const includeProject = record.showProjectCol;
  const mapped = (items || []).map((item) => buildAttentionRowData(item, includeProject));
  await record.tabulator.replaceData(mapped);
  if (record.destroyed || signal.aborted) { return false; }
  record.rowsData = mapped;
  record.total = mapped.length;
  formatLocalTimes(record.host);
  // the new rows need other widths than the old ones: an ID of five digits does not fit a column measured for four
  layOutAnew(record);
  return true;
}

/** Whether the rows of the tbody {@code targetId} are now a grid. */
export const hasGrid = (targetId) => byTargetId.has(targetId);
/** Whether the table of {@code wrapEl} is now a grid. */
export const hasWrap = (wrapEl) => byWrap.has(wrapEl);
/** Shows only the rows whose data matches {@code predicate}; answers the visible and total counts. */
export const applyFilter = (targetId, predicate) => applyFilterRecord(byTargetId.get(targetId), predicate);
/** {@link applyFilter} by the .table-wrap of the grid. */
export const applyWrapFilter = (wrapEl, predicate) => applyFilterRecord(byWrap.get(wrapEl), predicate);
/** Draws and lays out the grid of the tbody {@code targetId} again (after it was hidden, or its cells were changed). */
export const redrawTarget = (targetId) => drawAnew(byTargetId.get(targetId));
/** {@link redrawTarget} by the .table-wrap of the grid. */
export const redrawWrap = (wrapEl) => drawAnew(byWrap.get(wrapEl));
