// SPDX-License-Identifier: AGPL-3.0-or-later

// Milestones: the bulk selection and the lifecycle confirmation dialog (close, archive, reopen) of one milestone or of the
// selected ones; the milestone choices of a filter, loaded for the chosen project; and the project switch of a form, which
// keeps what the owner typed across the reload.

import { parseJsonObject, showToast } from "./dom.js";
import { openModal, sendOnce } from "./modal.js";

const STATES = ["READY_TO_CLOSE", "EMPTY", "BLOCKED"];

function openLifecycleModal(msModal, targetStatus, items, mode, triggerEl) {
  if (!items || items.length === 0) { return; }
  const form = msModal.querySelector("#milestone-lifecycle-modal-form");
  const statusInput = msModal.querySelector("[data-ms-modal-status]");
  const forceInput = msModal.querySelector("[data-ms-modal-force]");
  const inputsBox = msModal.querySelector("[data-ms-modal-inputs]");
  const titleEl = msModal.querySelector("[data-ms-modal-title]");
  const subtitleEl = msModal.querySelector("[data-ms-modal-subtitle]");
  const submitBtn = msModal.querySelector("[data-ms-modal-submit]");
  const archiveWarn = msModal.querySelector("[data-ms-archive-warning]");
  const forceNotice = msModal.querySelector("[data-ms-force-notice]");
  if (!form || !statusInput || !forceInput || !inputsBox) { return; }

  // the texts of the target status: data-title-closed, data-subtitle-archived, data-submit-active, ...
  const suffix = targetStatus.charAt(0) + targetStatus.slice(1).toLowerCase();
  const textOf = (kind) => msModal.dataset[kind + suffix];
  if (titleEl && textOf("title")) { titleEl.textContent = textOf("title"); }
  if (subtitleEl && textOf("subtitle")) {
    subtitleEl.textContent = textOf("subtitle").replace("{0}", String(items.length));
  }
  if (submitBtn && textOf("submit")) { submitBtn.textContent = textOf("submit"); }

  const groups = { READY_TO_CLOSE: [], EMPTY: [], BLOCKED: [] };
  let hasNonReady = false;
  let hidesCriteria = false;
  let closedUnverified = 0;
  items.forEach((item) => {
    const bucket = groups[item.state] ? item.state : "BLOCKED";
    groups[bucket].push(item);
    if (bucket !== "READY_TO_CLOSE") { hasNonReady = true; }
    if (item.hidesCriteria) { hidesCriteria = true; }
    closedUnverified += item.closedUnverified;
  });

  const groupLabels = {
    READY_TO_CLOSE: msModal.dataset.groupReady || "Ready ({0})",
    EMPTY: msModal.dataset.groupEmpty || "Empty ({0})",
    BLOCKED: msModal.dataset.groupBlocked || "Blocked ({0})"
  };
  STATES.forEach((state) => {
    const section = msModal.querySelector(`[data-ms-group="${state}"]`);
    if (!section) { return; }
    const list = section.querySelector("[data-ms-group-list]");
    const heading = section.querySelector("[data-ms-group-title]");
    const entries = groups[state];
    section.hidden = entries.length === 0;
    if (heading) { heading.textContent = groupLabels[state].replace("{0}", String(entries.length)); }
    if (list) {
      list.replaceChildren(...entries.map((entry) => {
        const li = document.createElement("li");
        li.textContent = entry.name;
        return li;
      }));
    }
  });

  const needsForce = targetStatus !== "ACTIVE" && hasNonReady;
  if (forceNotice) { forceNotice.hidden = !needsForce; }
  if (archiveWarn) { archiveWarn.hidden = !(targetStatus === "ARCHIVED" && hidesCriteria); }

  const unverifiedNotice = msModal.querySelector("[data-ms-closed-unverified]");
  if (unverifiedNotice) {
    unverifiedNotice.hidden = targetStatus === "ACTIVE" || closedUnverified === 0;
    unverifiedNotice.textContent = (msModal.dataset.closedUnverified || "{0}").replace("{0}", String(closedUnverified));
  }

  form.setAttribute("action", mode === "single" ? msModal.dataset.singleAction : msModal.dataset.bulkAction);
  statusInput.value = targetStatus;
  forceInput.value = needsForce ? "true" : "false";

  const fieldName = mode === "single" ? "milestoneId" : "milestoneIds";
  inputsBox.replaceChildren(...items.map((item) => {
    const hidden = document.createElement("input");
    hidden.type = "hidden";
    hidden.name = fieldName;
    hidden.value = item.id;
    return hidden;
  }));

  openModal(msModal, triggerEl);
}

function connectBulkSelection(msModal, msBulkRoot) {
  const maxBulk = Number(msBulkRoot.dataset.maxBulk) || 50;
  const countEl = msBulkRoot.querySelector("[data-milestone-selected-count]");
  const actionButtons = Array.from(msBulkRoot.querySelectorAll("[data-milestone-bulk-action]"));
  const checkboxes = () => Array.from(msBulkRoot.querySelectorAll("input.milestone-select-box"));
  const tellLimit = () => {
    const pattern = msBulkRoot.dataset.limitPattern || "Maximum {0} selected.";
    showToast(pattern.replace("{0}", String(maxBulk)));
  };

  function syncMilestoneSelection() {
    const selected = checkboxes().filter((box) => box.checked);
    if (countEl) {
      const pattern = msBulkRoot.dataset.selectedPattern || "{0} / {1} selected";
      countEl.textContent = pattern.replace("{0}", String(selected.length)).replace("{1}", String(maxBulk));
    }
    actionButtons.forEach((btn) => { btn.disabled = selected.length === 0; });
  }

  msBulkRoot.addEventListener("change", (event) => {
    const box = event.target;
    if (!box.matches("input.milestone-select-box")) { return; }
    if (box.checked && checkboxes().filter((item) => item.checked).length > maxBulk) {
      box.checked = false;
      tellLimit();
    }
    syncMilestoneSelection();
  });

  msBulkRoot.addEventListener("click", (event) => {
    const selectBtn = event.target.closest("[data-milestone-select]");
    if (selectBtn) {
      const mode = selectBtn.dataset.milestoneSelect;
      let count = 0;
      let capped = false;
      checkboxes().forEach((box) => {
        if (mode === "CLEAR") {
          box.checked = false;
          return;
        }
        const matches = box.dataset.readinessState === mode;
        if (matches && count < maxBulk) {
          box.checked = true;
          count += 1;
        } else {
          box.checked = false;
          if (matches) { capped = true; }
        }
      });
      if (capped) { tellLimit(); }
      syncMilestoneSelection();
      return;
    }

    const bulkBtn = event.target.closest("[data-milestone-bulk-action]");
    if (bulkBtn && msModal) {
      const selected = checkboxes().filter((box) => box.checked).map((box) => ({
        id: box.value,
        name: box.dataset.milestoneName || box.value,
        state: box.dataset.readinessState || "BLOCKED",
        hidesCriteria: box.dataset.hidesCriteria === "true",
        closedUnverified: Number(box.dataset.closedUnverified) || 0
      }));
      openLifecycleModal(msModal, bulkBtn.dataset.milestoneBulkAction, selected, "bulk", bulkBtn);
    }
  });

  syncMilestoneSelection();
}

/** Connects the bulk selection and the lifecycle confirmation of the milestones of the page. */
export function connectMilestoneLifecycle(signal) {
  const msModal = document.getElementById("modal-milestone-lifecycle");
  const msBulkRoot = document.querySelector("[data-milestone-bulk-root]");
  if (msBulkRoot) { connectBulkSelection(msModal, msBulkRoot); }
  if (!msModal) { return; }
  // the confirmation is sent once: while it is sent the dialog stays open and cannot be canceled
  const lifecycleForm = msModal.querySelector("#milestone-lifecycle-modal-form");
  if (lifecycleForm) { sendOnce(lifecycleForm, signal); }
  // Closing or archiving one milestone that is not ready, or that has items nobody verified, asks first, in the dialog.
  document.addEventListener("submit", (event) => {
    const form = event.target;
    if (!form || !form.matches("form[data-milestone-single-form]")) { return; }
    const state = form.dataset.readinessState || "BLOCKED";
    const targetStatus = form.dataset.targetStatus || "CLOSED";
    const closedUnverified = Number(form.dataset.closedUnverified) || 0;
    if (targetStatus === "ACTIVE" || (state === "READY_TO_CLOSE" && closedUnverified === 0)) { return; }
    event.preventDefault();
    openLifecycleModal(msModal, targetStatus, [{
      id: form.dataset.milestoneId || "",
      name: form.dataset.milestoneName || "",
      state,
      hidesCriteria: form.dataset.hidesCriteria === "true",
      closedUnverified
    }], "single", event.submitter || form);
  }, { capture: true, signal });
}

/** The milestone choices of a filter follow its project (select[data-milestone-source]); a failed request says so there. */
export function connectMilestoneFilter(source) {
  const select = source.form?.querySelector("select[data-options-url]");
  if (!select) { return; }
  const milestoneNames = async (project) => {
    const url = new URL(select.dataset.optionsUrl, window.location.href);
    url.searchParams.set("project", project);
    const response = await fetch(url, { cache: "no-store", headers: { Accept: "application/json" } });
    if (!response.ok) { throw new Error("Milestone choices request failed"); }
    return response.json();
  };
  let revision = 0;
  source.addEventListener("change", async () => {
    const request = ++revision;
    const placeholder = new Option(source.value ? select.dataset.any : select.dataset.unscoped, "");
    select.replaceChildren(placeholder);
    select.disabled = true;
    if (!source.value) { return; }
    try {
      const names = await milestoneNames(source.value);
      if (revision !== request) { return; }
      select.append(...names.map((name) => new Option(name, name)));
      select.disabled = false;
    } catch (err) {
      console.error("Failed to load milestone options", err);
      // the page states the sentence in its language (data-load-error); without it the failure is still said
      if (revision === request) { placeholder.text = select.dataset.loadError || "Could not load the milestones."; }
    }
  });
}

const DRAFT_SKIPPED = new Set(["project", "operationKey", "_csrf", "milestoneIds"]);

function restoreDraft(form, draftKey) {
  let saved;
  try {
    saved = window.sessionStorage.getItem(draftKey);
    if (!saved) { return; }
    window.sessionStorage.removeItem(draftKey);
  } catch (err) {
    // a storage the browser refuses is no fault: there is no draft then
    if (err instanceof DOMException && err.name === "SecurityError") { return; }
    throw err;
  }
  // a draft that cannot be read is dropped (the failure is logged)
  const draft = parseJsonObject(saved, "a form draft");
  if (!draft.ok) { return; }
  Object.entries(draft.value).forEach(([name, value]) => {
    if (DRAFT_SKIPPED.has(name)) { return; }
    const field = form.elements.namedItem(name);
    if (!field || typeof value !== "string" || !("value" in field)) { return; }
    // a choice list always has a value (its first option), so it takes the saved choice whenever that option is still
    // there; a typed field takes the saved text only when the new page left it empty
    if (field instanceof HTMLSelectElement) {
      if ([...field.options].some((option) => option.value === value)) { field.value = value; }
    } else if (!field.value) {
      field.value = value;
    }
  });
}

function saveDraft(form, draftKey) {
  const snapshot = {};
  new FormData(form).forEach((val, key) => {
    if (typeof val === "string" && !DRAFT_SKIPPED.has(key)) {
      snapshot[key] = val;
    }
  });
  try {
    window.sessionStorage.setItem(draftKey, JSON.stringify(snapshot));
  } catch (err) {
    if (!(err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError"))) {
      console.warn("Could not preserve form draft across project switch", err);
    }
  }
}

/**
 * The project of a form (select[data-project-reload]): switching it reloads the page for that project, with the typed values
 * of a write form kept.
 */
export function connectProjectReload(select, signal) {
  const form = select.closest("form");
  const isFilterForm = Boolean(form && form.classList.contains("list-filters"));
  const draftKey = "veridger:draft:" + window.location.pathname;
  if (!isFilterForm && form) { restoreDraft(form, draftKey); }
  select.addEventListener("change", () => {
    if (isFilterForm && form) {
      const ms = form.querySelector('select[name="milestoneId"]:not([data-milestone-source])');
      if (ms) { ms.value = ""; }
    }
  }, { signal });
  const triggerBtn = form ? form.querySelector("[data-project-reload-trigger]") : null;
  if (!triggerBtn) { return; }
  triggerBtn.addEventListener("click", () => {
    const target = select.dataset.projectReload;
    if (!target || !select.value) { return; }
    const url = new URL(target, window.location.href);
    if (url.origin !== window.location.origin) { return; }
    if (!isFilterForm && form) { saveDraft(form, draftKey); }
    url.searchParams.set("project", select.value);
    window.location.assign(url.toString());
  }, { signal });
}
