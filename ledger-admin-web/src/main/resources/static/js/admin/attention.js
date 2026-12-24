// SPDX-License-Identifier: AGPL-3.0-or-later

// The attention card of the overview: a kind chip narrows the attention list in place (no page navigation) with the rows the
// server answers; a request that fails says so above the list. The address keeps the chosen kind. Where the list is no grid
// (the mobile shell), the chip is a plain link to the page of the kind.

import { isSafeInternalHref } from "./dom.js";
import { hasWrap, replaceAttentionRows } from "./grid.js";

const isPlainClick = (event) => !(event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0);

/** Connects the attention card of the page. */
export function connectAttention(signal) {
  const attentionSection = document.getElementById("attention");
  if (!attentionSection || !attentionSection.dataset.attentionApi || attentionSection.dataset.attentionBound === "true") {
    return;
  }
  attentionSection.dataset.attentionBound = "true";
  const apiUrl = attentionSection.dataset.attentionApi;
  const projectScope = attentionSection.dataset.attentionProject || "";
  const rowCountPattern = attentionSection.dataset.rowCountPattern || "{0}";
  const countDisplay = document.getElementById("attention-row-count");
  const tableWrap = document.getElementById("attention-table-wrap");
  const toolbar = document.getElementById("attention-filter-toolbar");
  const toolbarLabel = document.getElementById("attention-filter-label");
  const toolbarAllLink = document.getElementById("attention-filter-open-list");
  const resetChipBtn = document.getElementById("attention-filter-reset");
  const chips = Array.from(attentionSection.querySelectorAll("[data-attention-chip]"));
  let activeKind = attentionSection.dataset.selectedKind || "";
  let fetchCtrl = null;
  let requestSeq = 0;

  function buildAttentionPageHref(kind) {
    const nextUrl = new URL(window.location.href);
    if (projectScope) { nextUrl.searchParams.set("project", projectScope); }
    if (kind) { nextUrl.searchParams.set("attentionKind", kind); }
    else { nextUrl.searchParams.delete("attentionKind"); }
    nextUrl.hash = "attention";
    return nextUrl.pathname + nextUrl.search + nextUrl.hash;
  }

  function clearAttentionError() {
    attentionSection.querySelector("[data-attention-error]")?.remove();
  }

  function showAttentionError() {
    const msg = document.getElementById("navigation-status")?.dataset.loadFailed || "Could not load the page.";
    clearAttentionError();
    const banner = document.createElement("p");
    banner.className = "alert alert-danger";
    banner.setAttribute("role", "alert");
    banner.dataset.attentionError = "true";
    banner.textContent = msg;
    if (tableWrap && tableWrap.parentElement) {
      tableWrap.parentElement.insertBefore(banner, tableWrap);
    } else {
      attentionSection.prepend(banner);
    }
  }

  function syncAttentionChips(kind) {
    activeKind = kind || "";
    chips.forEach((chip) => {
      const chipKind = chip.dataset.attentionKind || "";
      const selected = activeKind !== "" && chipKind === activeKind;
      if (selected) { chip.setAttribute("aria-current", "true"); }
      else { chip.removeAttribute("aria-current"); }
      chip.href = buildAttentionPageHref(selected ? "" : chipKind);
    });
    if (resetChipBtn && resetChipBtn.tagName === "A") {
      resetChipBtn.href = buildAttentionPageHref("");
    }
  }

  function showResult(data) {
    syncAttentionChips(data.kind || "");
    if (countDisplay) {
      const itemCount = (data.items || []).length;
      countDisplay.textContent = rowCountPattern.replace("{0}", String(itemCount) + (data.truncated ? "+" : ""));
    }
    if (toolbar) {
      toolbar.hidden = !data.kind;
    }
    if (toolbarLabel) {
      toolbarLabel.textContent = data.kindLabel || "";
    }
    if (toolbarAllLink) {
      const safeAllHref = isSafeInternalHref(data.allHref) ? data.allHref : "";
      if (safeAllHref) {
        toolbarAllLink.href = safeAllHref;
        toolbarAllLink.hidden = false;
      } else {
        toolbarAllLink.hidden = true;
      }
    }
    if (window.history && window.history.replaceState) {
      const nextUrl = new URL(window.location.href);
      if (data.kind) { nextUrl.searchParams.set("attentionKind", data.kind); }
      else { nextUrl.searchParams.delete("attentionKind"); }
      window.history.replaceState(window.history.state, "", nextUrl);
      document.dispatchEvent(new CustomEvent("veridger:url-replaced"));
    }
  }

  async function loadAttentionKind(nextKind) {
    if (fetchCtrl) { fetchCtrl.abort(); }
    const localCtrl = new AbortController();
    const localSeq = ++requestSeq;
    fetchCtrl = localCtrl;
    const superseded = () => localSeq !== requestSeq || localCtrl.signal.aborted;
    clearAttentionError();
    const params = new URLSearchParams();
    if (projectScope) { params.set("project", projectScope); }
    if (nextKind) { params.set("kind", nextKind); }
    const url = apiUrl + (params.toString() ? "?" + params.toString() : "");
    tableWrap.setAttribute("aria-busy", "true");
    try {
      const resp = await fetch(url, {
        headers: { Accept: "application/json" },
        credentials: "same-origin",
        signal: localCtrl.signal
      });
      if (superseded()) { return; }
      const contentType = (resp.headers.get("content-type") || "").toLowerCase();
      if (resp.status === 401 || resp.status === 403 || (resp.redirected && !contentType.includes("application/json"))) {
        window.location.assign(resp.url || window.location.href);
        return;
      }
      if (!resp.ok) {
        showAttentionError();
        return;
      }
      const data = await resp.json();
      if (superseded()) { return; }
      const shown = await replaceAttentionRows(tableWrap, data.items || [], localCtrl.signal);
      if (superseded()) { return; }
      if (!shown) {
        showAttentionError();
        return;
      }
      clearAttentionError();
      showResult(data);
    } catch (err) {
      // a request that a later one or the end of the page replaced has nothing to tell, however it ended
      if (localCtrl.signal.aborted) { return; }
      console.error("Failed to load attention drilldown", err);
      showAttentionError();
    } finally {
      if (localSeq === requestSeq) {
        if (fetchCtrl === localCtrl) { fetchCtrl = null; }
        tableWrap.removeAttribute("aria-busy");
      }
    }
  }

  chips.forEach((chip) => {
    chip.addEventListener("click", (event) => {
      if (!isPlainClick(event) || !hasWrap(tableWrap)) { return; }
      event.preventDefault();
      const clicked = chip.dataset.attentionKind || "";
      void loadAttentionKind(clicked === activeKind ? "" : clicked);
    });
  });
  if (resetChipBtn) {
    resetChipBtn.addEventListener("click", (event) => {
      if (!isPlainClick(event) || !hasWrap(tableWrap)) { return; }
      event.preventDefault();
      void loadAttentionKind("");
    });
  }
  signal.addEventListener("abort", () => {
    requestSeq += 1;
    if (fetchCtrl) { fetchCtrl.abort(); fetchCtrl = null; }
  }, { once: true });
  syncAttentionChips(activeKind);
}
