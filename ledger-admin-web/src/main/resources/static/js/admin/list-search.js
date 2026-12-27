// SPDX-License-Identifier: AGPL-3.0-or-later

// The search box of a list that is filtered in the browser (projects), with its active-only switch; Korean IME-safe. The
// SPA navigation may replace the filter controls with a part of the page after a form is saved: the values are kept across pages.

import { formatCount, onSettledInput } from "./dom.js";
import { applyFilter, hasGrid, redrawTarget } from "./grid.js";

const listFilterValues = new Map();

/** Connects a search box ([data-table-search]) to the list it filters. */
export function connectSearch(input, signal) {
  const targetId = input.dataset.tableSearch;
  const gridded = Boolean(targetId && hasGrid(targetId));
  const tbody = targetId ? document.getElementById(targetId) : null;
  if (!gridded && !tbody) { return; }
  const rows = tbody ? Array.from(tbody.querySelectorAll("[data-search-item]")) : [];
  const wrap = document.querySelector('[data-table-wrap="' + targetId + '"]');
  const countEl = document.querySelector('[data-search-count="' + targetId + '"]');
  const emptyEl = document.getElementById(targetId + "-empty");
  const resetBtn = document.querySelector('[data-search-reset="' + targetId + '"]');
  const activeFilter = document.querySelector('[data-project-active-filter="' + targetId + '"]');

  function applyTableSearch() {
    listFilterValues.set(input.id, input.value);
    if (activeFilter && activeFilter.id) {
      listFilterValues.set(activeFilter.id, String(activeFilter.checked));
    }
    const q = input.value.trim().toLowerCase();
    const activeOnly = activeFilter ? activeFilter.checked : false;
    const matches = (text, active) => (!activeOnly || active !== "false") && (!q || text.includes(q));
    let visible = 0;
    let total = rows.length;
    if (gridded) {
      const res = applyFilter(targetId, (meta) => matches(meta.searchText || "", meta.projectActive));
      if (res) {
        visible = res.visible;
        total = res.total;
      }
    } else {
      rows.forEach((row) => {
        const show = matches((row.dataset.searchText || row.textContent || "").toLowerCase(), row.dataset.projectActive);
        row.hidden = !show;
        if (show) { visible += 1; }
      });
    }
    formatCount(countEl, visible, total);
    if (wrap) {
      const wasHidden = wrap.hidden;
      wrap.hidden = visible === 0 && total > 0;
      if (gridded && wasHidden && !wrap.hidden) {
        redrawTarget(targetId);
      }
    }
    if (emptyEl) { emptyEl.hidden = visible > 0 || total === 0; }
  }

  input.value = listFilterValues.get(input.id) ?? input.value;
  if (activeFilter && activeFilter.id && listFilterValues.has(activeFilter.id)) {
    activeFilter.checked = listFilterValues.get(activeFilter.id) === "true";
  }
  applyTableSearch();
  onSettledInput(input, applyTableSearch, signal);
  if (activeFilter) {
    activeFilter.addEventListener("change", applyTableSearch, { signal });
  }
  if (resetBtn) {
    resetBtn.addEventListener("click", () => {
      input.value = "";
      if (activeFilter) { activeFilter.checked = false; }
      applyTableSearch();
      input.focus();
    }, { signal });
  }
}
