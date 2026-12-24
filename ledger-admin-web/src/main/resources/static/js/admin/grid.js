// SPDX-License-Identifier: AGPL-3.0-or-later

// The Tabulator v6.7.1 data grids of the admin lists: a server-rendered <table> inside a .table-wrap becomes a grid that
// keeps the server's DOM nodes (links, badges, CSRF forms) without reparsing them, sorts, filters and collapses columns on a
// narrow screen. Strict CSP: no eval, no inline style attribute in the markup, no <style> element.
//
// The width a column asks for comes from its content, measured in the font the page draws it with: the longest word that
// must not be cut, a badge or a button kept whole, an id kept on one line, the buttons of an action column side by side, and
// the space Tabulator puts around a header title and a cell. On a desktop the grid sets the widths of its columns so that
// they fill it: the room left over is shared out, and a crowded grid shrinks its columns in steps (an id may wrap, then a row
// of buttons, and a word is cut only when nothing else is left), so that no column collapses; a column the owner widens
// takes the room of its neighbors. The widths follow the grid's own size (ResizeObserver): a sidebar, a zoom level or a
// window size that changes the width of the grid lays the columns out again.

import { isSafeInternalHref, message } from "./dom.js";
import { isDesktopLayout, isMobileShell } from "./shell.js";
import { formatLocalTimes } from "./local-time.js";

// What the grids use of Tabulator (vendor/tabulator.min.js), which has no types of its own.
/**
 * @typedef {Object} GridRow
 * @property {function(): Object<string, *>} getData
 * @property {function(): HTMLElement} getElement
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
 * @property {{setMinWidth: function(number): void}} _column the column behind the public one
 */
/**
 * @typedef {Object} GridOptions
 * @property {Object[]} data
 * @property {Object[]} columns
 * @property {string} layout
 * @property {string} responsiveLayout
 * @property {boolean} responsiveLayoutCollapseStartOpen
 * @property {boolean} responsiveLayoutCollapseUseFormatters
 * @property {function(Object[]): (HTMLElement|string)} responsiveLayoutCollapseFormatter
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
 * @property {Object<string, *>} modules
 * @property {function(): GridColumn[]} getColumns
 * @property {function(string): GridColumn} getColumn
 * @property {function(Object[]): void} setColumns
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
 * @property {Object|null} appliedLayout
 * @property {number} observedWidth
 * @property {Object[]} rowsData
 * @property {number} total
 * @property {boolean} showProjectCol
 * @property {boolean} built
 * @property {boolean} destroyed
 * @property {boolean} needsRedraw
 * @property {(function(Object): boolean)|null} pendingFilter
 * @property {Promise<void>} buildSettled resolves once the grid is built, or its page was left before that
 * @property {(function(): void)|null} settleBuild
 * @property {function(): void} enhanceSortableHeaders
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

// Text that may break anywhere (ids, addresses, hashes), and text that is not shown.
const TOKEN_SELECTOR = ".cell-id, code, .code, .fingerprint, kbd, samp, pre";
const SKIPPED_SELECTOR = ".sr-only, .cell-label, [hidden], .verification-targets-full";
// Elements kept whole on one line.
const ATOMIC_SELECTOR = ".badge, button, a.button, summary.button";
const ACTION_GROUP_SELECTOR = ".project-actions, .action-btn-group";

function resolveReadyIfIdle(notify = true) {
  if (pendingBuilds === 0) {
    document.documentElement.dataset.vgGridsReady = "true";
    if (notify) {
      document.dispatchEvent(new CustomEvent("veridger:grids-ready"));
    }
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

const ruler = document.createElement("canvas").getContext("2d");

function px(value) {
  const parsed = Number.parseFloat(value);
  return Number.isFinite(parsed) ? parsed : 0;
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

/**
 * The width of the generated box {@code pseudo} ({@code ::before} or {@code ::after}) of {@code el} in its line with its
 * margins (the dot of a badge), or 0 when it has none.
 */
function pseudoWidth(el, pseudo) {
  const style = getComputedStyle(el, pseudo);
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
 * between them, its padding and border. An element without text (an icon, the track of a switch) takes the width its style
 * gives it.
 */
function oneLineWidth(el) {
  const style = getComputedStyle(el);
  if (!isShown(el, style)) { return 0; }
  if (!/\S/.test(el.textContent || "")) {
    // no text inside (an icon, the track of a switch with its thumb): the box is as wide as its style makes it
    const drawn = el.getBoundingClientRect().width;
    return drawn > 0 ? drawn : Math.max(px(style.width), px(style.minWidth));
  }
  let width = 0;
  let parts = 0;
  for (const pseudo of ["::before", "::after"]) {
    const box = pseudoWidth(el, pseudo);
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
      const childWidth = oneLineWidth(node);
      if (childWidth > 0) {
        const childStyle = getComputedStyle(node);
        width += childWidth + px(childStyle.marginLeft) + px(childStyle.marginRight);
        parts += 1;
      }
    }
  }
  if (parts === 0) {
    const drawn = el.getBoundingClientRect().width;
    return drawn > 0 ? drawn : Math.max(px(style.width), px(style.minWidth));
  }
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
function isUnbreakableRow(el) {
  if (!isOneLineRow(getComputedStyle(el))) { return false; }
  let pieces = 0;
  for (const child of el.querySelectorAll(":scope > *")) {
    if (!isShown(child, getComputedStyle(child))) { continue; }
    if (!child.matches(ATOMIC_SELECTOR) && !isFormOfOnePiece(child)) { return false; }
    pieces += 1;
  }
  return pieces > 1;
}

/**
 * Whether {@code el} is a form whose only shown child is a whole piece (a button, a badge).
 * @param {Element} el
 */
function isFormOfOnePiece(el) {
  if (el.tagName !== "FORM") { return false; }
  const shown = Array.from(el.children).filter((child) => isShown(child, getComputedStyle(child)));
  return shown.length === 1 && shown[0].matches(ATOMIC_SELECTOR);
}

/** The row a whole piece {@code el} sits in: its parent, or the parent of the form that holds nothing but it. */
function rowOf(el) {
  const parent = el.parentElement;
  return parent && isFormOfOnePiece(parent) && parent.parentElement ? parent.parentElement : parent;
}

/**
 * What the content of one column needs, from its cells (or the holders of their nodes in the grid): the widest piece that
 * must stay whole (a word, a badge, a button; {@code whole}), the widest row of buttons that a flex row keeps on one line,
 * which no step may cut ({@code fixed}), an id on one line ({@code token}), the buttons of a row side by side
 * ({@code row}) and the widest single button ({@code button}); and a width of "0" in the font of the cells.
 */
function measureContent(cells, { action, token }) {
  const content = { whole: 0, fixed: 0, token: 0, row: 0, button: 0, zero: 0 };
  for (const cell of cells) {
    if (content.zero === 0) { content.zero = textWidth("0", getComputedStyle(cell)); }
    const buttons = atomicElements(cell).map((el) => ({ el, width: oneLineWidth(el) })).filter((b) => b.width > 0);
    buttons.forEach(({ width }) => { content.whole = Math.max(content.whole, width); });
    // buttons in a flex row that does not wrap (the attachment actions) never part: the row is one piece no width cuts
    new Set(buttons.map(({ el }) => rowOf(el)).filter((p) => p !== cell && isUnbreakableRow(p)))
      .forEach((row) => { content.fixed = Math.max(content.fixed, oneLineWidth(row)); });
    if (action) {
      const group = cell.querySelector(ACTION_GROUP_SELECTOR);
      const row = group ? oneLineWidth(group)
        : buttons.reduce((sum, b) => sum + b.width, 0) + textWidth(" ", getComputedStyle(cell)) * Math.max(0, buttons.length - 1);
      content.row = Math.max(content.row, row);
      buttons.forEach(({ width }) => { content.button = Math.max(content.button, width); });
      continue;
    }
    const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const parent = node.parentElement;
      if (!parent || parent.closest(SKIPPED_SELECTOR) || parent.closest(ATOMIC_SELECTOR)) { continue; }
      if (parent.closest(TOKEN_SELECTOR)) {
        if (token) { content.token = Math.max(content.token, oneLineWidth(parent.closest(TOKEN_SELECTOR))); }
        continue;
      }
      if (endsInEllipsis(parent, cell)) { continue; }
      const style = getComputedStyle(parent);
      for (const word of (node.data || "").trim().split(/\s+/)) {
        const cleaned = word.replace(/^[(\[]+/, "").replace(/[.,;:!?)\]]+$/, "");
        if (cleaned) { content.whole = Math.max(content.whole, textWidth(cleaned, style)); }
      }
    }
  }
  return content;
}

/** Whether the page shortens the text of {@code el} with an ellipsis (it or an element up to {@code cell}): such text fits any width. */
function endsInEllipsis(el, cell) {
  for (let at = el; at && at !== cell.parentElement; at = at.parentElement) {
    const style = getComputedStyle(at);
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
function headerContentWidth(el) {
  const style = getComputedStyle(el);
  const row = isOneLineRow(style);
  let widest = 0;
  let sum = 0;
  let parts = 0;
  for (const node of el.childNodes) {
    let width = 0;
    if (node.nodeType === Node.TEXT_NODE) {
      width = widestWord(node.data, style);
    } else if (node.nodeType === Node.ELEMENT_NODE) {
      const childStyle = getComputedStyle(node);
      if (!isShown(node, childStyle)) { continue; }
      width = (childStyle.whiteSpace === "nowrap" ? oneLineWidth(node) : headerContentWidth(node) + inlineChrome(childStyle))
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
    token: ch("--vg-token-max-ch"),
    actions: ch("--vg-actions-max-ch"),
    column: ch("--vg-col-min-ch"),
    wide: ch("--vg-wide-min-ch")
  };
}

/**
 * The widths of one column on a desktop, from the widest to the narrowest step: {@code base} (an id on one line, the buttons
 * side by side), {@code wordSafe} (no word, badge or switch is cut), {@code buttonsWrap} (the buttons of a row may wrap),
 * {@code headerSafe} (a word of a cell may be broken onto two lines, one of the header, which would be cut off, not) and
 * {@code last} (the header may be cut too; a switch and a row of buttons that does not wrap never are).
 */
function columnWidths(spec, limits) {
  const { content, headerWord, chrome } = spec.measure;
  const cap = (value, chCount) => (chCount > 0 && content.zero > 0 ? Math.min(value, chCount * content.zero) : value);
  const header = Math.ceil(headerWord + chrome.header);
  const cell = (value) => Math.ceil(value + chrome.cell);
  const fixed = content.fixed > 0 ? cell(content.fixed) : 0;
  const wordSafe = Math.max(header, fixed, cell(cap(content.whole, limits.word)));
  let base = wordSafe;
  let buttonsWrap = wordSafe;
  if (spec.isAction) {
    base = Math.max(header, fixed, cell(cap(content.row, limits.actions)));
    buttonsWrap = Math.max(header, fixed, cell(content.button));
  } else if (spec.isToken) {
    base = Math.max(wordSafe, cell(cap(content.token, limits.token)));
  }
  if (spec.hasToggle) {
    return { base, wordSafe: base, buttonsWrap: base, headerSafe: base, last: base };
  }
  const last = Math.max(fixed, limits.column > 0 ? Math.min(buttonsWrap, cell(limits.column * content.zero)) : buttonsWrap);
  return { base, wordSafe, buttonsWrap, headerSafe: Math.max(header, last), last };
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
    || c.classList.contains("cell-criterion")
    || c.classList.contains("cell-reason")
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

function detectColumnSpec(th, colIndex, sampleCells) {
  const kind = classify(th, sampleCells);
  let responsive = 0;
  if (colIndex > 0) {
    if (th.classList.contains("col-p3")) {
      responsive = 3;
    } else if (th.classList.contains("col-p2")) {
      responsive = 2;
    } else {
      responsive = 1;
    }
  }

  const sortLink = th.querySelector("a.date-sort");
  const titleText = (th.textContent || "").replace(/\s+/g, " ").trim();
  const sampleCell = sampleCells[0];
  const measure = {
    headerWord: headerContentWidth(th),
    content: measureContent(sampleCells, { action: kind.isAction, token: kind.isToken }),
    chrome: {
      header: inlineChrome(getComputedStyle(th)),
      cell: sampleCell ? inlineChrome(getComputedStyle(sampleCell)) : 0
    }
  };

  const sortKind = kind.isTime ? "time" : (kind.isNum ? "number" : "text");
  const field = "c" + colIndex;
  const colDef = {
    title: titleText,
    field,
    responsive,
    widthGrow: growOf(kind),
    hozAlign: kind.isNum ? "right" : "left",
    headerHozAlign: kind.isNum ? "right" : "left",
    headerSort: !kind.isAction && !sortLink,
    resizable: !kind.isAction,
    variableHeight: true,
    formatter: (/** @type {GridCell} */ cell) => {
      const data = cell.getRow().getData();
      const node = data["__n_" + colIndex];
      return node instanceof Node ? node : "";
    }
  };

  if (sortLink) {
    const linkClone = sortLink.cloneNode(true);
    colDef.titleFormatter = () => {
      const wrap = document.createElement("span");
      wrap.dataset.vgSortHeader = "";
      wrap.appendChild(linkClone.cloneNode(true));
      return wrap;
    };
  } else {
    colDef.titleFormatter = () => {
      const span = document.createElement("span");
      span.textContent = titleText;
      return span;
    };
  }

  if (sortKind === "number") {
    colDef.sorter = "number";
  } else {
    colDef.sorter = (a, b) => String(a ?? "").localeCompare(String(b ?? ""), undefined, { numeric: true });
  }

  return { colDef, sortKind, title: titleText, measure, ...kind };
}

/**
 * Measures the columns again inside the grid, where the nodes of the cells are drawn: the content in its own styles, and
 * the space Tabulator puts around a header title (padding, sort arrow, border) and inside a cell. What is not drawn keeps
 * what was measured before: a column of a hidden grid, and a row out of the document, where a node has no font. So does a
 * collapsed column, whose nodes are in the collapse list under the row, in the smaller font of that list.
 * Answers whether a header was drawn for the first time: until then its column has only the measure of the server's table,
 * which has no sort arrow.
 * @param {GridRecord} record
 */
function remeasure(record) {
  let firstDrawn = false;
  record.tabulator.getColumns().forEach((column) => {
    const spec = record.specs.find((s) => s.colDef.field === column.getField());
    if (!spec) { return; }
    const colEl = column.getElement();
    const titleEl = colEl?.querySelector(".tabulator-col-title");
    const holder = colEl?.querySelector(".tabulator-col-title-holder");
    const colWidth = colEl ? colEl.getBoundingClientRect().width : 0;
    if (titleEl && holder && colWidth > 0) {
      // the title has the width of the holder less the sort arrow and the gap before it
      const sorter = holder.querySelector(".tabulator-col-sorter");
      const sorterWidth = sorter && getComputedStyle(sorter).display !== "none"
        ? sorter.getBoundingClientRect().width + px(getComputedStyle(holder).columnGap) : 0;
      spec.measure.chrome.header = colWidth - holder.getBoundingClientRect().width + sorterWidth;
      spec.measure.headerWord = headerContentWidth(titleEl);
      firstDrawn ||= !spec.drawn;
      spec.drawn = true;
    }
    const index = spec.colDef.field.slice(1);
    const drawn = column.getCells().map((cell) => ({ el: cell.getElement(), node: cell.getRow().getData()["__n_" + index] }))
      .filter(({ el, node }) => el && el.isConnected && node instanceof Element && node.parentElement === el);
    const holders = drawn.map(({ node }) => node);
    if (holders.length > 0) {
      // the holder of the nodes keeps the classes of the server's cell, and with them the padding some lists give a cell
      spec.measure.chrome.cell = inlineChrome(getComputedStyle(drawn[0].el)) + inlineChrome(getComputedStyle(holders[0]));
      spec.measure.content = measureContent(holders, { action: spec.isAction, token: spec.isToken });
    }
  });
  return firstDrawn;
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
 * The layout of the columns of a grid {@code containerWidth} wide: the minimum width of each column, and on a desktop its
 * width. On a desktop the grid sets the widths itself, so that they fill it exactly and a column the owner widens takes the
 * room of its neighbors (resizableColumnFit) instead of being pushed back. When the content fits, the minimum width is what
 * the content asks for and the room left over goes first to the columns of long texts, up to a readable line
 * (--vg-wide-min-ch), and then to all of them by {@link growOf}; that room is what a neighbor gives. When it does not, the
 * columns shrink step by step to the width of the grid and the minimum width is the narrowest step, the room a neighbor
 * gives down to it. Elsewhere, and when even the narrowest steps do not fit, Tabulator shares the room above the minimum
 * widths itself and collapses the columns that do not fit.
 *
 * A column the owner resized keeps that width: the room left over goes to the other columns, and it gives room only in the
 * last step, once the other columns have no more to give.
 */
function columnLayout(record, containerWidth) {
  const limits = limitsOf(record.wrap);
  const content = record.specs.map((spec) => columnWidths(spec, limits));
  const flexible = (minWidths) => ({ minWidths, widths: minWidths.map(() => null) });
  if (!isDesktopLayout() || !Number.isFinite(containerWidth) || containerWidth <= 0) {
    return flexible(content.map((step) => step.base));
  }
  const chosen = record.specs.map((spec) => record.ownerWidths.get(spec.colDef.field));
  const steps = content.map((step, i) => {
    if (chosen[i] === undefined) { return step; }
    const width = Math.max(step.last, chosen[i]);
    return { base: width, wordSafe: width, buttonsWrap: width, headerSafe: width, last: step.last };
  });
  const widths = steps.map((step) => step.base);
  let excess = sumOf(widths) - Math.floor(containerWidth);
  if (excess <= 0) {
    const minWidths = widths.map((width, i) => Math.min(width, content[i].base));
    const everyColumnChosen = chosen.every((width) => width !== undefined);
    const weights = record.specs.map((spec, i) => (everyColumnChosen || chosen[i] === undefined ? growOf(spec) : 0));
    const add = (shares) => shares.forEach((extra, i) => { widths[i] += extra; });
    const readable = record.specs.map((spec, i) => (weights[i] > 0 && spec.isWide
      ? Math.max(0, Math.ceil(limits.wide * spec.measure.content.zero + spec.measure.chrome.cell) - widths[i]) : 0));
    const first = Math.min(-excess, sumOf(readable));
    add(wholeShares(readable, first));
    add(wholeShares(weights, -excess - first));
    return { minWidths, widths };
  }
  for (const step of ["wordSafe", "buttonsWrap", "headerSafe", "last"]) {
    excess = shrink(widths, steps.map((s) => s[step]), excess);
  }
  if (excess > 0) {
    return flexible(content.map((step) => step.last));
  }
  return { minWidths: steps.map((step, i) => Math.min(step.last, widths[i])), widths };
}

function clearCellHeights(host) {
  if (!host) { return; }
  if (host.style.height) {
    host.style.removeProperty("height");
  }
  host.querySelectorAll(".tabulator-cell, .tabulator-row, .tabulator-tableholder").forEach((el) => {
    if (el.style.height) {
      el.style.removeProperty("height");
    }
    if (el.style.maxHeight) {
      el.style.removeProperty("max-height");
    }
    if (el.style.minHeight) {
      el.style.removeProperty("min-height");
    }
  });
}

function syncGridAria(host) {
  if (!host) { return; }
  host.setAttribute("role", "table");
  host.querySelectorAll(".tabulator-header, .tabulator-table").forEach((el) => {
    el.setAttribute("role", "rowgroup");
  });
  host.querySelectorAll(".tabulator-header > *, .tabulator-header-contents, .tabulator-col-resize-handle").forEach((el) => {
    if (!el.classList.contains("tabulator-headers")) {
      el.setAttribute("role", "none");
    }
  });
  host.querySelectorAll(".tabulator-tableholder").forEach((el) => {
    el.setAttribute("role", "none");
    if (el.hasAttribute("tabindex")) {
      el.removeAttribute("tabindex");
    }
  });
  host.querySelectorAll(".tabulator-headers, .tabulator-row, .tabulator-placeholder").forEach((el) => {
    el.setAttribute("role", "row");
  });
  host.querySelectorAll(".tabulator-col").forEach((el) => {
    el.setAttribute("role", "columnheader");
  });
  host.querySelectorAll(".tabulator-cell, .tabulator-responsive-collapse, [data-vg-waiver-note], .tabulator-placeholder > *").forEach((el) => {
    el.setAttribute("role", "cell");
  });
  // a cell that was the header of its row (<th scope="row">) stays the header of its row, with the name the server gave it
  host.querySelectorAll(".tabulator-cell").forEach((el) => {
    const holder = el.querySelector(":scope > [data-vg-cell][data-vg-row-header]");
    if (!holder) { return; }
    el.setAttribute("role", "rowheader");
    if (holder.dataset.vgRowLabel) {
      el.setAttribute("aria-label", holder.dataset.vgRowLabel);
    }
  });
}

function hostWidth(record) {
  return record.host.clientWidth || record.wrap.clientWidth || 0;
}

/** Puts {@code layout} ({@link columnLayout}) into the column definitions of {@code record}. */
function setLayout(record, layout) {
  record.appliedLayout = layout;
  record.specs.forEach((s, i) => {
    s.colDef.minWidth = layout.minWidths[i];
    if (layout.widths[i] === null) {
      delete s.colDef.width;
    } else {
      s.colDef.width = layout.widths[i];
    }
  });
}

function sameLayout(a, b) {
  return Boolean(a) && ["minWidths", "widths"].every((key) => a[key].every((value, i) => b[key][i] === value));
}

/**
 * Lays the columns out for the width of the grid; answers whether that changed them. A column that is shown for the first time,
 * by this layout or by Tabulator when the window got wider, is then measured with its sort arrow and all are laid out again.
 */
function applyColumnLayout(record) {
  if (record.destroyed || !record.built) { return false; }
  const width = hostWidth(record);
  if (width <= 0) { return false; }
  const layout = columnLayout(record, width);
  const changed = !sameLayout(record.appliedLayout, layout);
  if (changed) { layOutColumns(record, layout); }
  const measured = record.specs.some((s) => !s.drawn) && remeasure(record);
  return (measured && applyColumnLayout(record)) || changed;
}

/**
 * Sets the columns of {@code record} again, with {@code layout}, in the order they have now.
 * @param {GridRecord} record
 * @param {Object} layout what {@link columnLayout} chose
 */
function layOutColumns(record, layout) {
  setLayout(record, layout);
  const specByField = new Map(record.specs.map((s) => [s.colDef.field, s.colDef]));
  const orderedDefs = [];
  const seenFields = new Set();
  record.tabulator.getColumns().forEach((col) => {
    const field = col.getField();
    const def = field ? specByField.get(field) : null;
    if (def) {
      orderedDefs.push(def);
      seenFields.add(field);
    }
  });
  record.specs.forEach((s) => {
    if (!seenFields.has(s.colDef.field)) {
      orderedDefs.push(s.colDef);
    }
  });
  // The responsive layout of Tabulator 6.7.1 counts the columns it has collapsed and does not start that count over when
  // the columns are set again: the new columns, all shown, would then never be collapsed and a narrow grid would cut its
  // cells. No public call starts it over, so the count of the new columns, all shown, is set to zero here; a Tabulator
  // without that count fails here loudly (an error of the page) instead of collapsing nothing.
  const responsive = record.tabulator.modules?.responsiveLayout;
  if (!responsive || typeof responsive.index !== "number") {
    throw new Error("grid.js: the responsive layout of Tabulator has no collapse count (index) to reset; "
      + "check the column layout after a Tabulator upgrade");
  }
  responsive.index = 0;
  record.tabulator.setColumns(orderedDefs);
  record.enhanceSortableHeaders();
  syncGridAria(record.host);
  clearCellHeights(record.host);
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
    if (child.nodeType === 1 && child.classList.contains("cell-label")) {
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
 * Draws a grid again; one that is hidden or not built yet is drawn when it is shown.
 * @param {GridRecord} record
 */
function redrawRecord(record) {
  if (!record || record.destroyed) { return false; }
  if (!record.built || record.wrap.hidden || record.host.offsetWidth === 0) {
    record.needsRedraw = true;
    return false;
  }
  record.needsRedraw = false;
  // a grid that was hidden is drawn now, and the styles of the page may have changed: measure again
  remeasure(record);
  applyColumnLayout(record);
  // the rows are drawn again too: a grid that was hidden may not have drawn the rows its filter now shows
  record.tabulator.redraw(true);
  return true;
}

/**
 * Lays the columns out around the width the owner gave {@code column}, so that they still fill the grid without scrolling. On
 * a desktop the other columns give room, or take it, as {@link columnLayout} says; the column elements stay, as the owner may
 * hold or focus one. Elsewhere the neighbors gave what they had above their minimum widths (resizableColumnFit), and what
 * the column took beyond that is given back.
 * @param {GridRecord} record
 * @param {GridColumn} column
 */
function fitAroundResized(record, column) {
  const width = hostWidth(record);
  if (width <= 0) { return; }
  record.ownerWidths.set(column.getField(), column.getWidth());
  const layout = columnLayout(record, width);
  if (layout.widths.every((w) => w !== null)) {
    setLayout(record, layout);
    record.specs.forEach((spec, i) => {
      const resized = record.tabulator.getColumn(spec.colDef.field);
      // no public call changes the minimum width of a column that is there
      resized._column.setMinWidth(layout.minWidths[i]);
      resized.setWidth(layout.widths[i]);
    });
    return;
  }
  const total = sumOf(record.tabulator.getColumns().filter((c) => c.isVisible()).map((c) => c.getWidth()));
  const over = Math.ceil(total - width);
  if (over > 0) {
    column.setWidth(column.getWidth() - over);
    record.ownerWidths.set(column.getField(), column.getWidth());
  }
}

// The grid's own width changed (the window, the sidebar, the zoom level, a hidden list shown): lay the columns out again. The first
// call tells the width at the first frame, which may already differ from the width that the grid was built for. The columns are laid
// out in the next frame: that changes the height of the grid, which the browser reports as an error when an observer does it.
function onGridResize(entries) {
  requestAnimationFrame(() => entries.forEach((entry) => {
    const record = instances.get(entry.target);
    if (!record || !record.built || record.destroyed) { return; }
    const width = Math.floor(entry.contentRect.width);
    if (width === record.observedWidth) { return; }
    record.observedWidth = width;
    if (width === 0) {
      record.needsRedraw = true;
    } else if (record.needsRedraw) {
      redrawRecord(record);
    } else {
      applyColumnLayout(record);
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
  tableEl.replaceWith(host);

  const lang = (document.documentElement.lang || "en").toLowerCase().startsWith("ko") ? "ko" : "en";
  const emptyText = lang === "ko" ? "표시할 항목이 없습니다." : "No records to display.";

  /** @type {GridRecord} */
  const record = {
    tabulator: null,
    host,
    wrap,
    tbodyId,
    specs,
    ownerWidths: new Map(),
    appliedLayout: null,
    observedWidth: -1,
    rowsData,
    total: rowsData.length,
    showProjectCol: headerCells.length >= 7,
    built: false,
    destroyed: false,
    needsRedraw: false,
    pendingFilter: null,
    buildSettled: Promise.resolve(),
    settleBuild: null,
    enhanceSortableHeaders: () => {},
    sortNote: null,
    sortStatus: null
  };
  setLayout(record, columnLayout(record, hostWidth(record)));
  let endOfBuild = () => {};
  record.buildSettled = new Promise((resolve) => { endOfBuild = resolve; });

  const tabulator = new Tabulator(host, {
    data: rowsData,
    columns: specs.map((s) => s.colDef),
    layout: "fitColumns",
    responsiveLayout: "collapse",
    responsiveLayoutCollapseStartOpen: true,
    responsiveLayoutCollapseUseFormatters: true,
    responsiveLayoutCollapseFormatter: (data) => {
      if (!Array.isArray(data) || data.length === 0) { return ""; }
      const list = document.createElement("dl");
      list.dataset.vgCollapseList = "";
      data.forEach((item) => {
        const row = document.createElement("div");
        row.dataset.vgCollapseItem = "";
        const dt = document.createElement("dt");
        dt.textContent = item.title == null ? "" : String(item.title);
        const dd = document.createElement("dd");
        if (item.value instanceof Node) {
          dd.appendChild(item.value);
        } else {
          dd.textContent = item.value == null ? "" : String(item.value);
        }
        row.append(dt, dd);
        list.appendChild(row);
      });
      return list;
    },
    movableColumns: true,
    resizableColumnFit: true,
    renderHorizontal: "basic",
    renderVertical: "basic",
    headerSortClickElement: "header",
    columnDefaults: {
      tooltip: false,
      vertAlign: "middle",
      headerWordWrap: true
    },
    placeholder: () => {
      const el = document.createElement("div");
      el.dataset.vgEmpty = "";
      el.textContent = emptyText;
      return el;
    },
    // The state of a row (a failed check, the selected session) is a class of the Tabulator row that the styles of the
    // pages color: the server's row classes are carried over from the table row.
    rowFormatter: (row) => {
      const meta = row.getData().__meta;
      if (!meta) { return; }
      const el = row.getElement();
      if (meta.rowClass) {
        meta.rowClass.split(/\s+/).filter(Boolean).forEach((cls) => el.classList.add(cls));
      }
      if (meta.selected) {
        el.dataset.vgSelected = "";
      }
      if (meta.verificationRow) {
        el.dataset.verificationRow = meta.verificationRow;
      }
      if (meta.waiverNode instanceof Node && meta.waiverNode.parentElement !== el) {
        el.appendChild(meta.waiverNode);
      }
    }
  });
  record.tabulator = tabulator;

  pendingBuilds += 1;
  document.documentElement.dataset.vgGridsReady = "false";
  host.dataset.vgReady = "false";
  let builtSettled = false;

  const syncAriaSort = () => {
    const activeSorters = new Map();
    tabulator.getSorters().forEach((s) => {
      if (s && s.field) { activeSorters.set(s.field, s.dir === "desc" ? "descending" : "ascending"); }
    });
    tabulator.getColumns().forEach((col) => {
      const def = col.getDefinition();
      if (!def || !def.headerSort) { return; }
      const colEl = col.getElement();
      if (!colEl) { return; }
      colEl.setAttribute("aria-sort", activeSorters.get(col.getField()) || "none");
    });
  };

  record.enhanceSortableHeaders = () => {
    tabulator.getColumns().forEach((col) => {
      const def = col.getDefinition();
      if (!def || !def.headerSort) { return; }
      const colEl = col.getElement();
      if (!colEl) { return; }
      colEl.setAttribute("tabindex", "0");
      if (!colEl.hasAttribute("aria-sort")) {
        colEl.setAttribute("aria-sort", "none");
      }
      if (colEl.dataset.vgKeyBound === "true") { return; }
      colEl.dataset.vgKeyBound = "true";
      colEl.addEventListener("keydown", (event) => {
        if (event.key !== "Enter" && event.key !== " ") { return; }
        if (event.target instanceof Element && event.target !== colEl
            && event.target.closest("a, button, input, select, textarea")) {
          return;
        }
        event.preventDefault();
        const field = col.getField();
        if (!field) { return; }
        const current = tabulator.getSorters().find((s) => s.field === field);
        const nextDir = current && current.dir === "asc" ? "desc" : "asc";
        tabulator.setSort(field, nextDir);
      });
    });
    syncAriaSort();
  };

  record.settleBuild = () => {
    if (builtSettled) { return; }
    builtSettled = true;
    endOfBuild();
    pendingBuilds = Math.max(0, pendingBuilds - 1);
    resolveReadyIfIdle();
  };

  const ensureSortScopeNotice = () => {
    if (record.sortNote || !wrap.parentElement || !pagerOf(wrap)) { return; }
    const hasSortable = tabulator.getColumns().some((col) => Boolean(col.getDefinition()?.headerSort));
    if (!hasSortable) { return; }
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
    record.enhanceSortableHeaders();
    ensureSortScopeNotice();
    syncGridAria(host);
    if (record.pendingFilter) {
      const pred = record.pendingFilter;
      record.pendingFilter = null;
      tabulator.setFilter((data) => pred(data.__meta || {}));
    }
    remeasure(record);
    if (record.wrap.hidden || host.offsetWidth === 0) {
      record.needsRedraw = true;
    } else if (!applyColumnLayout(record) && record.needsRedraw) {
      record.needsRedraw = false;
      tabulator.redraw(true);
    }
    clearCellHeights(host);
    host.dataset.vgReady = "true";
    resizeObserver?.observe(host);
    record.settleBuild();
  });
  tabulator.on("dataSorted", (sorters) => {
    syncAriaSort();
    clearCellHeights(host);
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
    syncGridAria(host);
    clearCellHeights(host);
  });
  tabulator.on("dataProcessed", () => {
    syncGridAria(host);
    clearCellHeights(host);
  });
  tabulator.on("columnResized", (column) => {
    fitAroundResized(record, column);
    clearCellHeights(host);
  });
  host.addEventListener("toggle", () => clearCellHeights(host), true);
  tabulator.on("columnVisibilityChanged", (column, visible) => {
    // the collapse list of a row and the cells of a shown column are new elements: they get their roles too
    syncGridAria(host);
    if (!visible) { return; }
    const field = column.getField();
    if (!field || !field.startsWith("c")) { return; }
    const idx = field.slice(1);
    column.getCells().forEach((cell) => {
      const node = cell.getRow().getData()["__n_" + idx];
      const cellEl = cell.getElement();
      if (node instanceof Node && cellEl && node.parentElement !== cellEl) {
        cellEl.replaceChildren(node);
      }
    });
  });

  instances.set(host, record);
  byWrap.set(wrap, record);
  if (tbodyId) { byTargetId.set(tbodyId, record); }
}

function destroyAll() {
  resizeObserver?.disconnect();
  instances.forEach((record) => {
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
  });
  instances.clear();
  byTargetId.clear();
  byWrap.clear();
  pendingBuilds = 0;
  resolveReadyIfIdle(false);
}

/** Turns the tables of the page into grids, until the page is left (desktop shell only). */
export function connectGrids(signal) {
  signal.addEventListener("abort", destroyAll, { once: true });
  if (typeof gridClass() !== "function" || isMobileShell()) {
    resolveReadyIfIdle();
    return;
  }
  resizeObserver ??= typeof ResizeObserver === "function" ? new ResizeObserver(onGridResize) : null;
  document.querySelectorAll(".table-wrap:not(.table-wrap--matrix) > table").forEach(upgradeTable);
  resolveReadyIfIdle();
  // A web font that arrives after the build changes the widths of the text.
  document.fonts?.ready.then(() => {
    instances.forEach((record) => {
      if (!record.built || record.destroyed) { return; }
      remeasure(record);
      applyColumnLayout(record);
    });
  });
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
    const visible = record.rowsData.reduce((count, row) => count + (predicate(row.__meta || {}) ? 1 : 0), 0);
    return { visible, total: record.total };
  }
  record.pendingFilter = null;
  record.tabulator.setFilter((data) => predicate(data.__meta || {}));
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
  // 0: Kind, 1: Title (link), 2: ID (link), 3: Entity, 4: Owner, 5: Updated, [6: Project]
  const safeHref = isSafeInternalHref(item.itemHref) ? item.itemHref : "";
  const nKind = linkOrText("cell-kind", "", item.kindLabel || item.kind || "");
  const nTitle = linkOrText("cell-title", safeHref,
    safeHref ? (item.title || item.id || "") : (item.title || ""));
  const nId = linkOrText("cell-id", safeHref, item.id || "");

  const nEntity = cellContent("cell-nowrap");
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
    c0: (item.kindLabel || item.kind || "").toLowerCase(),
    __n_0: nKind,
    c1: (item.title || item.id || "").toLowerCase(),
    __n_1: nTitle,
    c2: (item.id || "").toLowerCase(),
    __n_2: nId,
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
/** Lays out the grid of the tbody {@code targetId} again (after it was hidden). */
export const redrawTarget = (targetId) => redrawRecord(byTargetId.get(targetId));
/** {@link redrawTarget} by the .table-wrap of the grid. */
export const redrawWrap = (wrapEl) => redrawRecord(byWrap.get(wrapEl));
