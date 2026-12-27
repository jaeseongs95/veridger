// SPDX-License-Identifier: AGPL-3.0-or-later

// The common codes and project attribute definitions pages: the code editor (the direction of a RELATION_KIND, the labels
// of the attribute slots of the group, the confirmation of a change to an operational attribute and of a reactivation), the
// deactivate/reactivate confirmation, the attribute definition editor, and the search with group and state filters.

import { CODE_STATE } from "./states.js";
import { formatCount, onSettledInput, parseJsonObject, setField, setText } from "./dom.js";
import { onModalOpen, setDialogTitle, setUnreadable } from "./modal.js";
import { wasKept } from "./parts.js";
import { applyWrapFilter, hasWrap, redrawWrap } from "./grid.js";

// The group whose codes have a direction, and the choice of every group and every state in the filters.
const RELATION_KIND = "RELATION_KIND";
const EVERY = "ALL";

const byId = (id) => document.getElementById(id);

// Metadata that cannot be read blocks the save: saving would replace the stored attributes. What it would affect is unknown
// too, so nothing is said about it.
function setCodeEditorCorrupt(corrupt) {
  const dialog = byId("code-editor-form")?.closest("dialog");
  if (dialog) { setUnreadable(dialog, corrupt); }
  if (!corrupt) { return; }
  const notice = byId("code-affected-notice");
  if (notice) { notice.hidden = true; }
  const impact = byId("impact-confirm-field");
  if (impact) { impact.hidden = true; }
}

function syncCodeSlotLabels(codeGroupSelect) {
  document.querySelectorAll("[data-code-slot]").forEach((slot) => {
    let named = false;
    slot.querySelectorAll("[data-slot-label]").forEach((label) => {
      const mine = label.dataset.group === codeGroupSelect.value;
      label.hidden = !mine;
      named = named || mine;
    });
    const plain = slot.querySelector("[data-slot-default]");
    if (plain) { plain.hidden = named; }
  });
}

// The attribute inputs take the stored values; attributes that cannot be read leave them empty instead of showing the
// values of the code opened before.
function fillCodeAttributes(json) {
  const parsed = parseJsonObject(json, "the attributes of a code");
  setCodeEditorCorrupt(!parsed.ok);
  const values = parsed.ok ? parsed.value : {};
  document.querySelectorAll("[data-code-slot] input[data-slot-column]").forEach((input) => {
    const value = values[input.dataset.slotColumn];
    input.value = typeof value === "string" ? value : "";
  });
}

// Whether an operational attribute slot of the group differs from the stored value.
function operationalChanged(codeEditorForm, opSlots, origAttrs) {
  return opSlots.some((col) => {
    const input = codeEditorForm.querySelector(`input[data-slot-column="${CSS.escape(col)}"]`);
    if (!input) { return false; }
    const orig = typeof origAttrs[col] === "string" ? origAttrs[col].trim() : "";
    return (input.value || "").trim() !== orig;
  });
}

function syncCodeFormState() {
  const codeGroupSelect = byId("group");
  if (!codeGroupSelect) { return; }
  const codeDirectionWrap = byId("direction-field");
  const codeDirectionSelect = byId("direction");
  const codeStateSelect = byId("state");
  const codeReactivationWrap = byId("reactivation-field");
  const codeImpactWrap = byId("impact-confirm-field");
  const codeImpactSummary = byId("impact-confirm-summary");
  const codeImpactBox = byId("confirmImpact");
  const codeAffectedNotice = byId("code-affected-notice");
  const codeEditorForm = byId("code-editor-form");

  syncCodeSlotLabels(codeGroupSelect);
  if (codeDirectionWrap) {
    const isRelation = codeGroupSelect.value === RELATION_KIND;
    codeDirectionWrap.classList.toggle("form-field-muted", !isRelation);
    if (!isRelation && codeDirectionSelect) {
      codeDirectionSelect.value = "";
    }
  }
  if (codeStateSelect && codeReactivationWrap && codeEditorForm) {
    const wasInactive = codeEditorForm.dataset.originalState === CODE_STATE.INACTIVE;
    const reactivating = wasInactive && codeStateSelect.value === CODE_STATE.ACTIVE;
    codeReactivationWrap.classList.toggle("alert-warning", reactivating);
    codeReactivationWrap.hidden = !wasInactive;
  }
  if (!codeEditorForm) { return; }
  const opSlotsParsed = parseJsonObject(codeEditorForm.dataset.operationalSlots, "the operational slots");
  const origAttrsParsed = parseJsonObject(codeEditorForm.dataset.originalAttrs, "the stored attributes of a code");
  if (!opSlotsParsed.ok || !origAttrsParsed.ok) {
    setCodeEditorCorrupt(true);
    return;
  }
  setCodeEditorCorrupt(false);
  const opSlotsByGroup = opSlotsParsed.value;
  const opSlots = Array.isArray(opSlotsByGroup[codeGroupSelect.value]) ? opSlotsByGroup[codeGroupSelect.value] : [];
  const isEdit = codeEditorForm.dataset.codeAction === "edit";
  const affected = codeEditorForm.dataset.affectedProjects || "0";
  if (codeAffectedNotice) {
    const showNotice = isEdit && opSlots.length > 0;
    codeAffectedNotice.hidden = !showNotice;
    if (showNotice && codeAffectedNotice.dataset.noticePattern) {
      codeAffectedNotice.textContent = codeAffectedNotice.dataset.noticePattern.replace("{0}", affected);
    }
  }
  if (codeImpactWrap && codeImpactBox) {
    const opChanged = isEdit && opSlots.length > 0 && operationalChanged(codeEditorForm, opSlots, origAttrsParsed.value);
    const showImpact = opChanged || Boolean(byId("confirm-impact-error"));
    codeImpactWrap.hidden = !showImpact;
    codeImpactBox.required = showImpact;
    if (!showImpact) { codeImpactBox.checked = false; }
    if (showImpact && codeImpactSummary && codeImpactSummary.dataset.summaryPattern) {
      codeImpactSummary.textContent = codeImpactSummary.dataset.summaryPattern.replace("{0}", affected);
    }
  }
}

onModalOpen("modal-code-editor", (trigger) => {
  const codeEditorForm = byId("code-editor-form");
  const edit = (trigger.dataset.codeAction || "add") !== "add";
  setDialogTitle("modal-code-editor-title", edit);
  if (!edit) {
    if (codeEditorForm) {
      codeEditorForm.reset();
      codeEditorForm.dataset.originalState = CODE_STATE.ACTIVE;
      codeEditorForm.dataset.codeAction = "add";
      codeEditorForm.dataset.originalAttrs = "{}";
      codeEditorForm.dataset.affectedProjects = "0";
    }
    lockCode(false);
    setField("code-version", "");
    setField("state", CODE_STATE.ACTIVE);
    setField("direction", "");
    fillCodeAttributes("");
  } else {
    // what is stored comes first: each field that is filled compares itself with it
    if (codeEditorForm) {
      codeEditorForm.dataset.originalState = trigger.dataset.state || CODE_STATE.ACTIVE;
      codeEditorForm.dataset.codeAction = "edit";
      codeEditorForm.dataset.originalAttrs = trigger.dataset.attrs || "{}";
      codeEditorForm.dataset.affectedProjects = trigger.dataset.affectedProjects || "0";
    }
    setField("code-version", trigger.dataset.version || "");
    setField("group", trigger.dataset.group || "");
    setField("code", trigger.dataset.code || "");
    lockCode(true);
    setField("nameKo", trigger.dataset.nameKo || "");
    setField("nameEn", trigger.dataset.nameEn || "");
    setField("descriptionKo", trigger.dataset.descriptionKo || "");
    setField("descriptionEn", trigger.dataset.descriptionEn || "");
    setField("sortOrder", trigger.dataset.sortOrder || "");
    setField("state", trigger.dataset.state || CODE_STATE.ACTIVE);
    setField("direction", trigger.dataset.direction || "");
    fillCodeAttributes(trigger.dataset.attrs || "");
  }
  const confirmBox = byId("confirmReactivation");
  if (confirmBox) { confirmBox.checked = false; }
  const codeImpactBox = byId("confirmImpact");
  if (codeImpactBox) { codeImpactBox.checked = false; }
  syncCodeFormState();
});

onModalOpen("modal-attr-def", (trigger) => {
  const editing = (trigger.dataset.attrDefAction || "add") === "edit";
  const form = byId("attr-def-form");
  setDialogTitle("modal-attr-def-title", editing);
  const d = trigger.dataset;
  if (!editing && form) { form.reset(); }
  const value = (stored, fallback) => (editing ? (stored || fallback) : fallback);
  setField("attr-def-version", value(d.version, ""));
  setField("attr-def-name", value(d.name, ""));
  setField("attr-def-nameKo", value(d.nameKo, ""));
  setField("attr-def-nameEn", value(d.nameEn, ""));
  setField("attr-def-type", value(d.type, "TEXT"));
  setField("attr-def-codeGroup", value(d.codeGroup, ""));
  setField("attr-def-multi", value(d.multi, "false"));
  setField("attr-def-main", value(d.main, "false"));
  setField("attr-def-required", value(d.required, "false"));
  setField("attr-def-maxCount", value(d.maxCount, ""));
  setField("attr-def-defaultValue", value(d.defaultValue, ""));
  setField("attr-def-showWhen", value(d.showWhen, ""));
  setField("attr-def-sortOrder", value(d.sortOrder, ""));
  setField("attr-def-state", value(d.state, CODE_STATE.ACTIVE));
  lockDefinition(editing, d.system === "true");
});

// The version that an edit carries is the one of the code it was opened for, so the edit cannot be turned to another code.
function lockCode(stored) {
  const codeInput = byId("code");
  if (codeInput) { codeInput.readOnly = stored; }
  lockChoice(byId("group"), stored);
}

// A stored attribute keeps its name; a system attribute keeps its format and code group too.
function lockDefinition(stored, system) {
  const nameInput = byId("attr-def-name");
  if (nameInput) { nameInput.readOnly = stored; }
  ["attr-def-type", "attr-def-codeGroup"].forEach((id) => lockChoice(byId(id), stored && system));
}

// A choice that cannot change is disabled, so it cannot be changed at all; a disabled field is not sent, so a hidden field
// of the same name sends its value instead.
function lockChoice(el, fixed) {
  if (!el || !el.form) { return; }
  el.disabled = fixed;
  let mirror = el.form.querySelector(`input[type="hidden"][data-locked-mirror="${CSS.escape(el.id)}"]`);
  if (!fixed) {
    mirror?.remove();
    return;
  }
  if (!mirror) {
    mirror = document.createElement("input");
    mirror.type = "hidden";
    mirror.dataset.lockedMirror = el.id;
    el.after(mirror);
  }
  mirror.name = el.name;
  mirror.value = el.value;
}

// The quick confirmation of a deactivation or a reactivation.
onModalOpen("modal-code-state", (trigger, dialog) => {
  const isDeactivate = (trigger.dataset.codeStateAction || "deactivate") === "deactivate";
  const pick = (el, deactivate, reactivate) => (isDeactivate ? (deactivate || el.textContent) : (reactivate || el.textContent));
  const titleEl = byId("modal-code-state-title");
  const descEl = byId("modal-code-state-desc");
  const submitEl = byId("code-state-submit");
  const summaryBox = byId("code-state-summary");
  const reactivateWrap = byId("code-state-reactivate-wrap");
  const reactivateCheck = byId("code-state-confirm-reactivation");

  dialog.classList.toggle("modal-dialog-danger", isDeactivate);
  if (summaryBox) { summaryBox.classList.toggle("is-danger", isDeactivate); }
  if (titleEl) { titleEl.textContent = pick(titleEl, titleEl.dataset.titleDeactivate, titleEl.dataset.titleReactivate); }
  if (descEl) { descEl.textContent = pick(descEl, descEl.dataset.descDeactivate, descEl.dataset.descReactivate); }
  if (submitEl) {
    submitEl.textContent = pick(submitEl, submitEl.dataset.labelDeactivate, submitEl.dataset.labelReactivate);
    submitEl.classList.toggle("danger", isDeactivate);
  }
  setField("code-state-version", trigger.dataset.version || "");
  setField("code-state-group", trigger.dataset.group || "");
  setField("code-state-code", trigger.dataset.code || "");
  setField("code-state-nameKo", trigger.dataset.nameKo || "");
  setField("code-state-nameEn", trigger.dataset.nameEn || "");
  setField("code-state-descriptionKo", trigger.dataset.descriptionKo || "");
  setField("code-state-descriptionEn", trigger.dataset.descriptionEn || "");
  setField("code-state-sortOrder", trigger.dataset.sortOrder || "");
  setField("code-state-direction", trigger.dataset.direction || "");
  setField("code-state-target", isDeactivate ? CODE_STATE.INACTIVE : CODE_STATE.ACTIVE);

  setText("code-state-summary-group", trigger.dataset.groupLabel || trigger.dataset.group || "—");
  setText("code-state-summary-code", trigger.dataset.code || "—");
  setText("code-state-summary-name", trigger.dataset.displayName || trigger.dataset.nameKo || "—");

  if (reactivateWrap) { reactivateWrap.hidden = isDeactivate; }
  if (reactivateCheck) {
    reactivateCheck.checked = false;
    reactivateCheck.required = !isDeactivate;
  }
});

/** Connects the code editor of the page: its state follows the group, the state and the attribute slots. */
export function connectCodeEditor(signal) {
  const codeGroupSelect = byId("group");
  if (!codeGroupSelect) { return; }
  codeGroupSelect.addEventListener("change", syncCodeFormState, { signal });
  byId("state")?.addEventListener("change", syncCodeFormState, { signal });
  byId("code-editor-form")?.querySelectorAll("[data-code-slot] input[data-slot-column]").forEach((input) => {
    input.addEventListener("input", syncCodeFormState, { signal });
    input.addEventListener("change", syncCodeFormState, { signal });
  });
  syncCodeFormState();
}

/**
 * A refused change of a stored code or attribute opens its dialog again as the edit it was, without a trigger: the page says
 * what was edited (data-code-action, data-attr-def-action), and the dialog has the title and the locks of an edit.
 */
export function connectRefusedEdits() {
  const attrForm = byId("attr-def-form");
  if (attrForm?.dataset.attrDefAction === "edit" && !wasKept(attrForm)) {
    setDialogTitle("modal-attr-def-title", true);
    lockDefinition(true, Boolean(attrForm.querySelector("[data-attr-def-system]")));
  }
  const codeForm = byId("code-editor-form");
  if (codeForm?.dataset.codeAction === "edit" && !wasKept(codeForm)) {
    setDialogTitle("modal-code-editor-title", true);
    lockCode(true);
    codeForm.dataset.originalState = codeForm.querySelector("[data-stored-state]")?.textContent ?? "";
    syncCodeFormState();
  }
}

/** Connects the search and the group and state filters of the codes list (Korean IME-safe); a toolbar that stays keeps its choice. */
export function connectCodeFilters(signal) {
  const codeToolbar = document.querySelector("[data-code-toolbar]");
  if (!codeToolbar) { return; }
  const searchInput = byId("code-search");
  const groupButtons = Array.from(codeToolbar.querySelectorAll("[data-filter-group]"));
  const stateButtons = Array.from(codeToolbar.querySelectorAll("[data-filter-state]"));
  const rows = Array.from(document.querySelectorAll("tr[data-code-row]"));
  const tableWrap = byId("codes-table-wrap");
  const hasCodeGrid = Boolean(tableWrap && hasWrap(tableWrap));
  const emptyNotice = byId("code-filter-empty");
  const resetBtn = byId("code-filter-reset");
  const countEl = byId("code-filter-count");
  const pressed = (buttons, attribute) => buttons.find((b) => b.getAttribute("aria-pressed") === "true")?.dataset[attribute] || EVERY;
  let activeGroup = pressed(groupButtons, "filterGroup");
  let activeState = pressed(stateButtons, "filterState");

  const matches = (text, group, state, q) => (!q || text.includes(q))
    && (activeGroup === EVERY || group === activeGroup)
    && (activeState === EVERY || state === activeState);

  function applyCodeFilters() {
    const q = (searchInput ? searchInput.value : "").trim().toLowerCase();
    let visible = 0;
    let total = rows.length;
    if (hasCodeGrid) {
      const res = applyWrapFilter(tableWrap, (meta) => matches(meta.searchText || "", meta.codeGroup, meta.codeState, q));
      if (res) {
        visible = res.visible;
        total = res.total;
      }
    } else {
      rows.forEach((row) => {
        const text = (row.dataset.searchText || row.textContent || "").toLowerCase();
        const show = matches(text, row.dataset.codeGroup, row.dataset.codeState, q);
        row.hidden = !show;
        if (show) { visible += 1; }
      });
    }
    formatCount(countEl, visible, total);
    if (tableWrap) {
      const wasHidden = tableWrap.hidden;
      tableWrap.hidden = visible === 0 && total > 0;
      if (hasCodeGrid && wasHidden && !tableWrap.hidden) {
        redrawWrap(tableWrap);
      }
    }
    if (emptyNotice) { emptyNotice.hidden = visible > 0 || total === 0; }
  }

  const press = (buttons, chosen, attribute) => buttons.forEach((b) =>
    b.setAttribute("aria-pressed", (chosen ? b === chosen : b.dataset[attribute] === EVERY) ? "true" : "false"));
  if (searchInput) { onSettledInput(searchInput, applyCodeFilters, signal); }
  groupButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      activeGroup = btn.dataset.filterGroup || EVERY;
      press(groupButtons, btn, "filterGroup");
      applyCodeFilters();
    }, { signal });
  });
  stateButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      activeState = btn.dataset.filterState || EVERY;
      press(stateButtons, btn, "filterState");
      applyCodeFilters();
    }, { signal });
  });
  if (resetBtn) {
    resetBtn.addEventListener("click", () => {
      if (searchInput) { searchInput.value = ""; }
      activeGroup = EVERY;
      activeState = EVERY;
      press(groupButtons, null, "filterGroup");
      press(stateButtons, null, "filterState");
      applyCodeFilters();
      if (searchInput) { searchInput.focus(); }
    }, { signal });
  }
  if (searchInput?.value || activeGroup !== EVERY || activeState !== EVERY) { applyCodeFilters(); }
}
