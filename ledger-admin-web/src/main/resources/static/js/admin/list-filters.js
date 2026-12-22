// SPDX-License-Identifier: AGPL-3.0-or-later

// The compact filter bar of a list: the main search field (or project choice) stays in the bar, the full filter form opens
// in a sheet dialog, and each active filter is a chip that removes it. The form, its GET request and the URL stay the same.

import { isComposingKey, message } from "./dom.js";
import { bindDialogBehavior, closeModal, isImeComposing, openModal } from "./modal.js";

const IGNORED_FILTERS = new Set(["size", "dateZone", "sort", "direction", "dateField"]);

function labelForControl(form, control) {
  if (control.id) {
    const label = form.querySelector(`label[for="${CSS.escape(control.id)}"]`);
    if (label) { return label.textContent.trim(); }
  }
  const field = control.closest(".filter-field, .filter-field-check");
  const fallbackLabel = field?.querySelector("label, .filter-label");
  return fallbackLabel ? fallbackLabel.textContent.trim() : control.name;
}

function activeFiltersOf(form) {
  const entries = [];
  form.querySelectorAll("select[name], input[name]:not([type='hidden']):not([type='submit'])").forEach((control) => {
    if (control.disabled || !control.name || IGNORED_FILTERS.has(control.name)) { return; }
    if (control.type === "checkbox") {
      if (control.checked) {
        entries.push({ control, label: labelForControl(form, control), display: "" });
      }
      return;
    }
    const val = (control.value || "").trim();
    if (!val) { return; }
    let display = val;
    if (control.tagName === "SELECT") {
      const selected = control.options[control.selectedIndex];
      display = selected ? selected.textContent.trim() : val;
    }
    entries.push({ control, label: labelForControl(form, control), display });
  });
  return entries;
}

// A copy of the main field of the form in the bar: typing goes to the form, Enter (not while composing) sends it. A choice
// list only takes the choice (the arrow keys of a closed list change it one step at a time): its own button sends it. A
// change of the field in the filter sheet shows in the bar too.
function primaryProxy(form, primarySource) {
  const primaryWrap = document.createElement("div");
  primaryWrap.className = "filter-compact-primary";
  if (primarySource.tagName === "INPUT") {
    const proxy = document.createElement("input");
    proxy.type = primarySource.type === "search" ? "search" : "text";
    proxy.value = primarySource.value;
    proxy.placeholder = primarySource.placeholder || labelForControl(form, primarySource);
    proxy.setAttribute("aria-label", labelForControl(form, primarySource));
    proxy.setAttribute("enterkeyhint", "search");
    proxy.addEventListener("input", () => { primarySource.value = proxy.value; });
    primarySource.addEventListener("input", () => { proxy.value = primarySource.value; });
    proxy.addEventListener("keydown", (event) => {
      if (event.key === "Enter" && !isImeComposing() && !isComposingKey(event)) {
        event.preventDefault();
        primarySource.value = proxy.value;
        form.requestSubmit();
      }
    });
    primaryWrap.appendChild(proxy);
  } else {
    const proxy = document.createElement("select");
    proxy.setAttribute("aria-label", labelForControl(form, primarySource));
    Array.from(primarySource.options).forEach((opt) => {
      proxy.appendChild(new Option(opt.textContent, opt.value, opt.defaultSelected, opt.selected));
    });
    proxy.addEventListener("change", () => {
      primarySource.value = proxy.value;
      primarySource.dispatchEvent(new Event("change", { bubbles: true }));
    });
    primarySource.addEventListener("change", () => { proxy.value = primarySource.value; });
    const apply = document.createElement("button");
    apply.type = "button";
    apply.className = "secondary filter-compact-apply";
    apply.textContent = message("filterApply", "Search");
    apply.addEventListener("click", () => form.requestSubmit());
    primaryWrap.append(proxy, apply);
  }
  return primaryWrap;
}

function filterChips(form, active) {
  const chips = document.createElement("div");
  chips.className = "filter-chips";
  const removePattern = message("filterRemoveChip", "Remove filter {0}");
  active.forEach(({ control, label, display }) => {
    const chip = document.createElement("span");
    chip.className = "filter-chip";

    const text = document.createElement("span");
    text.className = "filter-chip-label";
    text.textContent = display ? `${label}: ${display}` : label;

    const removeBtn = document.createElement("button");
    removeBtn.type = "button";
    removeBtn.className = "filter-chip-remove";
    removeBtn.setAttribute("aria-label", removePattern.replace("{0}", label));
    removeBtn.textContent = "×";
    removeBtn.addEventListener("click", () => {
      if (control.type === "checkbox") { control.checked = false; }
      else { control.value = ""; }
      control.dispatchEvent(new Event("change", { bubbles: true }));
      form.requestSubmit();
    });

    chip.append(text, removeBtn);
    chips.appendChild(chip);
  });
  return chips;
}

function filterSheet(sheetId) {
  const sheet = document.createElement("dialog");
  sheet.id = sheetId;
  sheet.className = "modal-dialog modal-dialog-sheet";
  sheet.setAttribute("data-filter-sheet", "");
  sheet.setAttribute("aria-labelledby", `${sheetId}-title`);

  const header = document.createElement("div");
  header.className = "modal-header";
  const titleGroup = document.createElement("div");
  titleGroup.className = "modal-title-group";
  const heading = document.createElement("h2");
  heading.id = `${sheetId}-title`;
  heading.textContent = message("filterSheetTitle", "Filter list");
  titleGroup.appendChild(heading);

  const closeBtn = document.createElement("button");
  closeBtn.type = "button";
  closeBtn.className = "ghost btn-sm modal-close";
  closeBtn.setAttribute("data-modal-close", "");
  closeBtn.setAttribute("aria-label", message("filterClose", "Close"));
  closeBtn.textContent = "×";
  header.append(titleGroup, closeBtn);

  const body = document.createElement("div");
  body.className = "modal-body";
  sheet.append(header, body);
  return { sheet, body };
}

function enhanceFilterForm(form, index) {
  if (form.dataset.compactFiltersBound === "true") { return; }
  form.dataset.compactFiltersBound = "true";

  const bar = document.createElement("div");
  bar.className = "filter-compact-bar";
  bar.dataset.filterCompactBar = String(index);

  const row = document.createElement("div");
  row.className = "filter-compact-row";

  const active = activeFiltersOf(form);
  const primarySource = form.querySelector('input[type="search"]')
    || form.querySelector('input[name="q"]')
    || form.querySelector('input[type="text"]')
    || form.querySelector('select[name="project"]');
  if (primarySource && (primarySource.tagName === "INPUT" || primarySource.tagName === "SELECT")) {
    row.appendChild(primaryProxy(form, primarySource));
  }

  const trigger = document.createElement("button");
  trigger.type = "button";
  trigger.className = "secondary filter-sheet-trigger";
  trigger.dataset.filterSheetOpen = String(index);
  trigger.textContent = active.length > 0
    ? message("filterOpenCount", "Filters ({0})").replace("{0}", String(active.length))
    : message("filterOpen", "Filters");
  row.appendChild(trigger);
  bar.appendChild(row);
  if (active.length > 0) { bar.appendChild(filterChips(form, active)); }

  const anchor = document.createComment("filter-form-anchor");
  form.parentNode.insertBefore(bar, form);
  form.parentNode.insertBefore(anchor, form);
  form.classList.add("is-compact-enhanced");

  const { sheet, body } = filterSheet(`modal-list-filters-${index}`);
  document.getElementById("main")?.appendChild(sheet);
  bindDialogBehavior(sheet);

  sheet.addEventListener("close", () => {
    if (anchor.parentNode && form.parentNode === body) {
      anchor.parentNode.insertBefore(form, anchor.nextSibling);
    }
  });
  form.addEventListener("submit", () => {
    if (sheet.open) { closeModal(sheet, { force: true }); }
  });
  trigger.addEventListener("click", () => {
    body.appendChild(form);
    openModal(sheet, trigger);
  });
}

/** Connects the compact filter bar of every list filter form (form.list-filters) of the page. */
export function connectListFilters() {
  document.querySelectorAll("form.list-filters").forEach(enhanceFilterForm);
}
