"use strict";
// Progressive Tabulator v6.7.1 data-grid engine for Ledger Admin Web.
// Strict CSP safe (no eval, no inline style attributes, no dynamic <style> tags).
// Preserves server-rendered DOM nodes (links, badges, CSRF forms, modals) without innerHTML reparsing.
(() => {
  const instances = new Map();
  const byTargetId = new Map();
  const byWrap = new Map();
  let pendingBuilds = 0;
  let readyResolvers = [];

  function resolveReadyIfIdle(notify = true) {
    if (pendingBuilds === 0) {
      document.documentElement.dataset.vgGridsReady = "true";
      if (notify) {
        document.dispatchEvent(new CustomEvent("veridger:grids-ready"));
      }
      const list = readyResolvers;
      readyResolvers = [];
      list.forEach((fn) => fn());
    }
  }

  function ready() {
    if (pendingBuilds === 0) {
      return Promise.resolve(true);
    }
    return new Promise((resolve) => {
      readyResolvers.push(() => resolve(true));
    });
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

  const TOKEN_SELECTOR = ".cell-id, code, .code, .fingerprint, kbd, samp, pre, .cell-label, .sr-only";

  function estimateTextPx(text, wideScale) {
    let px = 0;
    for (const ch of text) {
      const cp = ch.codePointAt(0);
      if (cp > 0x2e7f) {
        px += wideScale ? 15.0 : 14.2;
      } else if (cp >= 65 && cp <= 90) {
        px += wideScale ? 10.8 : 9.4;
      } else {
        px += wideScale ? 8.8 : 8.5;
      }
    }
    return Math.ceil(px);
  }

  function visibleTextOf(el) {
    if (!el) { return ""; }
    const parts = [];
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const parent = node.parentElement;
      if (parent && parent.closest(".sr-only, .cell-label")) { continue; }
      parts.push(node.data || "");
    }
    return parts.join(" ").replace(/\s+/g, " ").trim();
  }

  function measureContentMinWidth(sampleCells, isTokenCol) {
    let longestWordPx = 0;
    let maxNowrapPx = 0;
    for (const cell of sampleCells) {
      const isNowrapCell = cell.classList.contains("cell-nowrap");
      if (!isTokenCol) {
        const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          const parent = node.parentElement;
          if (!parent || parent.closest(TOKEN_SELECTOR) || parent.closest("[hidden], .verification-targets-full")) { continue; }
          const inBadge = Boolean(parent.closest(".badge"));
          const raw = node.data || "";
          const words = raw.trim().split(/\s+/).filter(Boolean);
          for (const w of words) {
            const cleaned = w.replace(/^[(\[]+/, "").replace(/[.,;:!?)\]]+$/, "");
            if (!cleaned) { continue; }
            const px = estimateTextPx(cleaned, false) + (inBadge ? 24 : 0) + 28;
            if (px > longestWordPx) { longestWordPx = px; }
          }
        }
      }
      if (isNowrapCell) {
        const badges = cell.querySelectorAll(".badge");
        if (badges.length > 0) {
          badges.forEach((b) => {
            const t = (b.textContent || "").replace(/\s+/g, " ").trim();
            if (t) {
              const px = estimateTextPx(t, false) + 26 + 28;
              if (px > maxNowrapPx) { maxNowrapPx = px; }
            }
          });
        }
      }
      const toggleBtn = cell.querySelector(".project-toggle-btn");
      if (toggleBtn) {
        const txt = visibleTextOf(toggleBtn);
        const px = estimateTextPx(txt, false) + 80 + 28;
        if (px > maxNowrapPx) { maxNowrapPx = px; }
      }
    }
    return Math.min(205, Math.max(longestWordPx, maxNowrapPx));
  }

  function detectColumnSpec(th, colIndex, sampleCells) {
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
    const isTargetCol = sampleCells.some((c) => c.querySelector(".cell-target") !== null);
    const isVerificationTargets = sampleCells.some((c) => c.classList.contains("cell-targets"));
    const isChecks = sampleCells.some((c) => c.classList.contains("cell-checks"));
    const isChanges = sampleCells.some((c) => c.classList.contains("cell-changes"));
    const isId = th.classList.contains("col-id")
      || sampleCells.some((c) => c.classList.contains("cell-id") || c.classList.contains("code"));

    let responsive = colIndex === 0 ? 0 : 1;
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
    const headerWords = titleText.toUpperCase().split(/\s+/).filter(Boolean);
    const longestHeaderWordPx = headerWords.reduce((max, word) => Math.max(max, estimateTextPx(word, true)), 0);
    const headerMin = Math.max(68, Math.min(144, longestHeaderWordPx + 40));
    const contentMin = isAction ? 0 : measureContentMinWidth(sampleCells, isId && !isWide);

    let minWidth = Math.max(headerMin, Math.min(172, contentMin));
    let widthGrow = 1;
    if (isAction) {
      const maxRowWidth = sampleCells.reduce((max, c) => {
        const group = c.querySelector(".project-actions, .action-btn-group");
        const btns = group
          ? Array.from(group.children).filter((child) => !child.hidden).map((child) => (child.matches("button, a.button, summary.button")
              ? child
              : child.querySelector("button, a.button, summary.button"))).filter(Boolean)
          : Array.from(c.querySelectorAll("button, a.button, summary.button")).filter((el) => !el.closest("[hidden]"));
        const items = btns
          .map((btn) => ({ txt: visibleTextOf(btn), isSummary: btn.tagName === "SUMMARY" }))
          .filter((item) => item.txt.length > 0);
        const total = items.reduce((sum, item) => sum + estimateTextPx(item.txt, false) + 22 + (item.isSummary ? 14 : 0), 0)
          + Math.max(0, items.length - 1) * 6 + 20;
        return Math.max(max, total);
      }, 0);
      minWidth = Math.max(106, headerMin, Math.min(372, maxRowWidth));
      widthGrow = 3;
    } else if (isWide) {
      minWidth = Math.max(118, headerMin, Math.min(172, contentMin));
      widthGrow = 3;
    } else if (isVerificationTargets) {
      minWidth = Math.max(196, headerMin, Math.min(260, contentMin));
      widthGrow = 1.8;
    } else if (isTargetCol) {
      minWidth = Math.max(156, headerMin, Math.min(230, contentMin));
      widthGrow = 2;
    } else if (isChecks) {
      minWidth = Math.max(152, headerMin, Math.min(196, contentMin));
      widthGrow = 1.25;
    } else if (isChanges) {
      minWidth = Math.max(160, headerMin, Math.min(188, contentMin));
      widthGrow = 1;
    } else if (isTime) {
      const hasVerificationLink = sampleCells.some((c) => c.querySelector(".verification-link") !== null);
      if (hasVerificationLink) {
        minWidth = Math.max(156, headerMin, Math.min(192, contentMin));
        widthGrow = 1.5;
      } else {
        minWidth = Math.max(92, headerMin, Math.min(112, contentMin));
        widthGrow = 1;
      }
    } else if (isNum) {
      minWidth = Math.max(52, headerMin, Math.min(82, contentMin));
      widthGrow = 1;
    } else if (isId) {
      const maxIdPx = sampleCells.reduce((max, c) => {
        const txt = textOfCell(c);
        const px = Math.ceil(txt.length * 7.8) + 20;
        return Math.max(max, px);
      }, 100);
      minWidth = Math.max(100, headerMin, Math.min(152, maxIdPx));
      widthGrow = 1;
    }

    if (colIndex === 0 && !isTargetCol) {
      minWidth = Math.min(minWidth, 168);
    }

    const sortKind = isTime ? "time" : (isNum ? "number" : "text");
    const field = "c" + colIndex;
    const colDef = {
      title: titleText,
      field,
      responsive,
      minWidth,
      widthGrow,
      hozAlign: isNum ? "right" : "left",
      headerHozAlign: isNum ? "right" : "left",
      headerSort: !isAction && !sortLink,
      resizable: !isAction,
      variableHeight: true,
      formatter: (cell) => {
        const data = cell.getRow().getData();
        const node = data["__n_" + colIndex];
        return node instanceof Node ? node : "";
      }
    };

    if (sortLink) {
      const linkClone = sortLink.cloneNode(true);
      colDef.titleFormatter = () => {
        const wrap = document.createElement("span");
        wrap.className = "vg-sort-header";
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

    const hasToggle = sampleCells.some((c) => c.querySelector(".project-toggle-btn") !== null);
    const wordSafeMin = (isAction || hasToggle)
      ? minWidth
      : Math.max(headerMin, Math.min(172, contentMin));
    return { colDef, sortKind, isAction, isWide, hasToggle, baseMinWidth: minWidth, wordSafeMin };
  }

  function isMobileShell() {
    return Boolean(window.VeridgerShell && typeof window.VeridgerShell.isMobileShell === "function"
      && window.VeridgerShell.isMobileShell());
  }

  function isDesktopLayout() {
    return Boolean(window.VeridgerShell && typeof window.VeridgerShell.isDesktopLayout === "function"
      && window.VeridgerShell.isDesktopLayout());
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

  function computeFittedMinWidths(specs, containerWidth) {
    const widths = specs.map((s) => s.baseMinWidth);
    if (!isDesktopLayout() || !Number.isFinite(containerWidth) || containerWidth < 280) {
      return widths;
    }
    const target = Math.floor(containerWidth) - 12;
    const sumOf = () => widths.reduce((acc, w) => acc + w, 0);
    let total = sumOf();
    if (total <= target) { return widths; }

    // Pass 1: tighten extra slack down to each column's word-safe/control minimum.
    const pass1Floor = (s) => (s.hasToggle || s.isAction) ? s.baseMinWidth : Math.min(s.baseMinWidth, Math.max(56, s.wordSafeMin));
    let shrinkable = specs.reduce((acc, s, i) => acc + Math.max(0, widths[i] - pass1Floor(s)), 0);
    if (shrinkable > 0) {
      const ratio = Math.min(1, (total - target) / shrinkable);
      specs.forEach((s, i) => {
        const floor = pass1Floor(s);
        const room = Math.max(0, widths[i] - floor);
        if (room > 0) {
          widths[i] = Math.max(floor, Math.floor(widths[i] - room * ratio));
        }
      });
    }

    // Pass 2: if still over target (dense 8-9 col tables at 1280px), shrink non-toggle, non-action, non-wide columns first.
    total = sumOf();
    if (total > target) {
      const pass2Floor = (s) => {
        if (s.hasToggle || s.isAction) { return s.baseMinWidth; }
        if (s.isWide) { return Math.min(s.baseMinWidth, Math.max(114, s.wordSafeMin)); }
        return 48;
      };
      shrinkable = specs.reduce((acc, s, i) => acc + Math.max(0, widths[i] - pass2Floor(s)), 0);
      if (shrinkable > 0) {
        const ratio = Math.min(1, (total - target) / shrinkable);
        specs.forEach((s, i) => {
          const floor = pass2Floor(s);
          const room = Math.max(0, widths[i] - floor);
          if (room > 0) {
            widths[i] = Math.max(floor, Math.floor(widths[i] - room * ratio));
          }
        });
      }
    }

    // Pass 3: shave any rounding pixels from widest non-toggle columns so Tabulator never collapses on desktop.
    total = sumOf();
    let guard = 400;
    while (total > target && guard-- > 0) {
      let widestIdx = -1;
      for (let i = 0; i < specs.length; i++) {
        const hardMin = specs[i].hasToggle ? specs[i].baseMinWidth : (specs[i].isAction ? 96 : 42);
        if (widths[i] > hardMin && (widestIdx < 0 || widths[i] > widths[widestIdx])) {
          widestIdx = i;
        }
      }
      if (widestIdx < 0) { break; }
      widths[widestIdx] -= 1;
      total -= 1;
    }
    return widths;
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
    host.querySelectorAll(".tabulator-cell, .tabulator-responsive-collapse, .waiver-inline-note, .tabulator-placeholder > *").forEach((el) => {
      el.setAttribute("role", "cell");
    });
  }

  function applyFittedMinWidths(record) {
    if (!record || record.destroyed || !record.built) { return false; }
    const hostWidth = Math.floor(record.host.getBoundingClientRect().width || record.wrap.getBoundingClientRect().width || 0);
    if (hostWidth <= 0) { return false; }
    const nextWidths = computeFittedMinWidths(record.specs, hostWidth);
    let changed = false;
    for (let i = 0; i < nextWidths.length; i++) {
      if (record.appliedMinWidths[i] !== nextWidths[i]) {
        changed = true;
        break;
      }
    }
    if (!changed) { return false; }
    record.appliedMinWidths = nextWidths;
    const specByField = new Map();
    record.specs.forEach((s, i) => {
      s.colDef.minWidth = nextWidths[i];
      specByField.set(s.colDef.field, s.colDef);
    });
    const currentCols = typeof record.tabulator.getColumns === "function" ? record.tabulator.getColumns() : [];
    const orderedDefs = [];
    const seenFields = new Set();
    currentCols.forEach((col) => {
      const field = typeof col.getField === "function" ? col.getField() : null;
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
    record.tabulator.setColumns(orderedDefs);
    if (typeof record.enhanceSortableHeaders === "function") {
      record.enhanceSortableHeaders();
    }
    syncGridAria(record.host);
    clearCellHeights(record.host);
    return true;
  }

  function wrapCellDom(cellEl) {
    const holder = document.createElement("div");
    const classes = ["vg-cell-content"];
    cellEl.classList.forEach((cls) => {
      if (cls !== "col-p1" && cls !== "col-p2" && cls !== "col-p3") {
        classes.push(cls);
      }
    });
    holder.className = classes.join(" ");
    if (cellEl.title) { holder.title = cellEl.title; }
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

  function upgradeTable(tableEl) {
    if (typeof window.Tabulator !== "function") { return; }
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
          note.className = "waiver-row waiver-inline-note";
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

    const isSessionTable = tableEl.classList.contains("session-table");
    const initialHostWidth = Math.floor(host.getBoundingClientRect().width || wrap.getBoundingClientRect().width || 0);
    const initialWidths = computeFittedMinWidths(specs, initialHostWidth);
    specs.forEach((s, i) => { s.colDef.minWidth = initialWidths[i]; });

    const tabulator = new window.Tabulator(host, {
      data: rowsData,
      columns: specs.map((s) => s.colDef),
      layout: "fitColumns",
      responsiveLayout: "collapse",
      responsiveLayoutCollapseStartOpen: true,
      responsiveLayoutCollapseUseFormatters: true,
      responsiveLayoutCollapseFormatter: (data) => {
        if (!Array.isArray(data) || data.length === 0) { return ""; }
        const list = document.createElement("dl");
        list.className = "vg-collapse-list";
        data.forEach((item) => {
          const row = document.createElement("div");
          row.className = "vg-collapse-item";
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
        el.className = "vg-empty-placeholder";
        el.textContent = emptyText;
        return el;
      },
      rowFormatter: (row) => {
        const meta = row.getData().__meta;
        if (!meta) { return; }
        const el = row.getElement();
        if (meta.rowClass) {
          meta.rowClass.split(/\s+/).filter(Boolean).forEach((cls) => el.classList.add(cls));
        }
        if (meta.selected) {
          el.classList.add("vg-row-selected");
        }
        if (meta.verificationRow) {
          el.dataset.verificationRow = meta.verificationRow;
        }
        if (meta.waiverNode instanceof Node && meta.waiverNode.parentElement !== el) {
          el.appendChild(meta.waiverNode);
        }
      }
    });

    pendingBuilds += 1;
    document.documentElement.dataset.vgGridsReady = "false";
    host.dataset.vgReady = "false";
    let builtSettled = false;
    const record = {
      tabulator,
      host,
      wrap,
      tbodyId,
      specs,
      isSessionTable,
      appliedMinWidths: initialWidths.slice(),
      rowsData,
      total: rowsData.length,
      showProjectCol: headerCells.length >= 7,
      built: false,
      destroyed: false,
      needsRedraw: false,
      pendingFilter: null,
      pendingAttentionItems: null,
      settleBuild: null
    };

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

    const enhanceSortableHeaders = () => {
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
    record.enhanceSortableHeaders = enhanceSortableHeaders;

    const settleBuild = () => {
      if (builtSettled) { return; }
      builtSettled = true;
      pendingBuilds = Math.max(0, pendingBuilds - 1);
      resolveReadyIfIdle();
    };
    record.settleBuild = settleBuild;

    tabulator.on("tableBuilt", () => {
      if (record.destroyed || !host.isConnected) {
        if (!tabulator.destroyed) { tabulator.destroy(); }
        host.replaceChildren();
        settleBuild();
        return;
      }
      record.built = true;
      enhanceSortableHeaders();
      syncGridAria(host);
      if (record.pendingAttentionItems !== null) {
        const queuedItems = record.pendingAttentionItems;
        record.pendingAttentionItems = null;
        replaceAttentionRows(record.wrap, queuedItems);
      }
      if (record.pendingFilter) {
        const pred = record.pendingFilter;
        record.pendingFilter = null;
        tabulator.setFilter((data) => pred(data.__meta || {}));
      }
      if (record.wrap.hidden || host.offsetWidth === 0) {
        record.needsRedraw = true;
      } else if (!applyFittedMinWidths(record) && record.needsRedraw) {
        record.needsRedraw = false;
        tabulator.redraw(true);
      }
      clearCellHeights(host);
      host.dataset.vgReady = "true";
      settleBuild();
    });
    tabulator.on("dataSorted", () => {
      syncAriaSort();
      clearCellHeights(host);
    });
    tabulator.on("renderComplete", () => {
      syncGridAria(host);
      clearCellHeights(host);
    });
    tabulator.on("dataProcessed", () => {
      syncGridAria(host);
      clearCellHeights(host);
    });
    tabulator.on("columnResized", () => clearCellHeights(host));
    host.addEventListener("toggle", () => clearCellHeights(host), true);
    tabulator.on("columnVisibilityChanged", (column, visible) => {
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
    instances.forEach((record) => {
      record.destroyed = true;
      record.pendingFilter = null;
      record.pendingAttentionItems = null;
      if (record.built && !record.tabulator.destroyed) {
        record.tabulator.destroy();
      }
      record.host.replaceChildren();
      record.settleBuild();
    });
    instances.clear();
    byTargetId.clear();
    byWrap.clear();
    pendingBuilds = 0;
    resolveReadyIfIdle(false);
  }

  function redrawRecord(record) {
    if (!record || record.destroyed) { return false; }
    if (!record.built) {
      record.needsRedraw = true;
      return false;
    }
    if (record.wrap.hidden || record.host.offsetWidth === 0) {
      record.needsRedraw = true;
      return false;
    }
    record.needsRedraw = false;
    if (!applyFittedMinWidths(record)) {
      record.tabulator.redraw(true);
    }
    return true;
  }

  let resizeRaf = 0;
  function handleViewportResize() {
    if (resizeRaf) { window.cancelAnimationFrame(resizeRaf); }
    resizeRaf = window.requestAnimationFrame(() => {
      resizeRaf = 0;
      instances.forEach((record) => applyFittedMinWidths(record));
    });
  }
  window.addEventListener("resize", handleViewportResize);

  function initAll(root) {
    if (typeof window.Tabulator !== "function" || isMobileShell()) {
      resolveReadyIfIdle();
      return;
    }
    const scope = root || document;
    scope.querySelectorAll(".table-wrap:not(.table-wrap--matrix) > table").forEach(upgradeTable);
    resolveReadyIfIdle();
  }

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

  function isSafeInternalHref(href) {
    if (typeof href !== "string" || href.length === 0) { return false; }
    if (/[\u0000-\u001F\u007F\\]/.test(href)) { return false; }
    if (!href.startsWith("/") || href.startsWith("//")) { return false; }
    try {
      const parsed = new URL(href, window.location.origin);
      return parsed.origin === window.location.origin && parsed.pathname.startsWith("/");
    } catch (err) {
      if (err instanceof TypeError) { return false; }
      throw err;
    }
  }

  function buildAttentionRowData(item, includeProject) {
    // Column order matches overview.html:
    // 0: Kind, 1: Title (link), 2: ID (link), 3: Entity, 4: Owner, 5: Updated, [6: Project]
    const safeHref = isSafeInternalHref(item.itemHref) ? item.itemHref : "";
    const nKind = document.createElement("div");
    nKind.className = "vg-cell-content";
    const kindSpan = document.createElement("span");
    kindSpan.textContent = item.kindLabel || item.kind || "";
    nKind.appendChild(kindSpan);

    const nTitle = document.createElement("div");
    nTitle.className = "vg-cell-content cell-title";
    if (safeHref) {
      const a = document.createElement("a");
      a.href = safeHref;
      a.textContent = item.title || item.id || "";
      nTitle.appendChild(a);
    } else {
      const s = document.createElement("span");
      s.textContent = item.title || "";
      nTitle.appendChild(s);
    }

    const nId = document.createElement("div");
    nId.className = "vg-cell-content cell-id";
    if (safeHref) {
      const a = document.createElement("a");
      a.href = safeHref;
      a.textContent = item.id || "";
      nId.appendChild(a);
    } else {
      const s = document.createElement("span");
      s.textContent = item.id || "";
      nId.appendChild(s);
    }

    const nEntity = document.createElement("div");
    nEntity.className = "vg-cell-content cell-nowrap";
    nEntity.appendChild(makeBadge(item.entityLabel || item.entity || ""));

    const nOwner = document.createElement("div");
    nOwner.className = "vg-cell-content cell-owner";
    const ownerSpan = document.createElement("span");
    ownerSpan.textContent = item.ownerLabel || "—";
    nOwner.appendChild(ownerSpan);

    const nTime = document.createElement("div");
    nTime.className = "vg-cell-content cell-time";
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
      const nProj = document.createElement("div");
      nProj.className = "vg-cell-content";
      const pSpan = document.createElement("span");
      pSpan.textContent = item.projectName || item.projectId || "";
      nProj.appendChild(pSpan);
      row.c6 = (item.projectName || item.projectId || "").toLowerCase();
      row.__n_6 = nProj;
    }

    return row;
  }

  function replaceAttentionRows(wrapEl, items) {
    const record = byWrap.get(wrapEl);
    if (!record) { return false; }
    if (!record.built) {
      record.pendingAttentionItems = items || [];
      record.total = record.pendingAttentionItems.length;
      return true;
    }
    const includeProject = record.showProjectCol;
    const mapped = (items || []).map((item) => buildAttentionRowData(item, includeProject));
    record.rowsData = mapped;
    record.total = mapped.length;
    record.tabulator.replaceData(mapped);
    if (typeof window.veridgerFormatLocalTimes === "function") {
      window.veridgerFormatLocalTimes(record.host);
    }
    return true;
  }

  window.VeridgerGrid = {
    initAll,
    destroyAll,
    ready,
    isSafeInternalHref,
    hasGrid: (targetId) => byTargetId.has(targetId),
    hasWrap: (wrapEl) => byWrap.has(wrapEl),
    applyFilter: (targetId, predicate) => applyFilterRecord(byTargetId.get(targetId), predicate),
    applyWrapFilter: (wrapEl, predicate) => applyFilterRecord(byWrap.get(wrapEl), predicate),
    redrawTarget: (targetId) => redrawRecord(byTargetId.get(targetId)),
    redrawWrap: (wrapEl) => redrawRecord(byWrap.get(wrapEl)),
    replaceAttentionRows
  };

  initAll();
  document.addEventListener("veridger:before-page", destroyAll);
  document.addEventListener("veridger:page", () => initAll());
})();
