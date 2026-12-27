// SPDX-License-Identifier: AGPL-3.0-or-later

// The permission scopes of a grant, a preset or an OAuth consent: the scope matrix with its change summary and undo, the
// group checkboxes, the provided and saved presets with the name of the choice, the warnings of the sensitive rule scopes, and
// the expiry presets.

import { formatCount, isoDaysFromNow, message, showToast } from "./dom.js";
import { openWith } from "./modal.js";

const SCOPE_CONTAINER = "[data-scope-matrix], [data-scope-picker], .oauth-project-scopes";
const SCOPE_BOXES = 'input[type="checkbox"][name="scopes"], input[type="checkbox"][name="projectScopes"]';

function tokensOf(csv) {
  return new Set((csv || "").split(",").map((s) => s.trim()).filter(Boolean));
}

function markDirty(container) {
  const dlg = container.closest("dialog.modal-dialog");
  if (dlg && dlg.open) { dlg.dataset.dirty = "true"; }
}

// The scope matrix of a grant: what the owner added and removed against the stored scopes, whether the expiry or the note
// changed, and the undo of the scopes.
function syncMatrix(form) {
  if (!form) { return; }
  const initialSet = tokensOf(form.dataset.initialScopes);
  let added = 0;
  let removed = 0;

  form.querySelectorAll("[data-scope-chip]").forEach((chip) => {
    const box = chip.querySelector('input[type="checkbox"]');
    if (!box) { return; }
    const wasChecked = initialSet.has(box.value);
    const isChecked = box.checked;
    chip.classList.toggle("is-checked", isChecked);
    chip.classList.toggle("is-adding", !wasChecked && isChecked);
    chip.classList.toggle("is-removing", wasChecked && !isChecked);
    if (!wasChecked && isChecked) { added += 1; }
    if (wasChecked && !isChecked) { removed += 1; }
  });

  const statusEl = form.querySelector("[data-matrix-status]");
  const submitBtn = form.querySelector("[data-matrix-submit]");
  const resetBtn = form.querySelector("[data-scope-reset]");
  const scopesDirty = added > 0 || removed > 0;
  const termsDirty = form.elements.expiresAt.value.trim() !== (form.dataset.initialExpires || "")
    || form.elements.note.value.trim() !== (form.dataset.initialNote || "");
  const dirty = scopesDirty || termsDirty;

  if (statusEl) {
    statusEl.toggleAttribute("data-dirty", dirty);
    statusEl.classList.toggle("muted", !dirty);
    if (!dirty) {
      statusEl.textContent = form.dataset.msgUnchanged || "No changes";
    } else {
      const parts = [];
      if (added > 0) { parts.push((form.dataset.msgAdded || "+{0}").replace("{0}", String(added))); }
      if (removed > 0) { parts.push((form.dataset.msgRemoved || "-{0}").replace("{0}", String(removed))); }
      if (termsDirty) { parts.push(form.dataset.msgTerms || "expiry or note"); }
      statusEl.textContent = (form.dataset.msgChanged || "{0}").replace("{0}", parts.join(" · "));
    }
  }
  if (submitBtn) {
    submitBtn.classList.toggle("secondary", !dirty);
  }
  if (resetBtn) {
    resetBtn.hidden = !scopesDirty;
  }
}

function scopeGroupMembers(form, group) {
  return Array.from(form.querySelectorAll(`input[name="scopes"][value^="${CSS.escape(group.dataset.scopeGroup)}_"]`));
}

function scopeTokenOf(box) {
  if (box.name === "projectScopes") {
    const sep = box.value.lastIndexOf(":");
    return sep >= 0 ? box.value.slice(sep + 1) : box.value;
  }
  return box.value;
}

// Counts the chosen permissions of a project group of the OAuth consent, so a choice shows without opening the group.
function syncOAuthProjectChosen(group) {
  const boxes = group.querySelectorAll('input[name="projectScopes"]');
  const chosen = group.querySelectorAll('input[name="projectScopes"]:checked').length;
  formatCount(group.querySelector("[data-oauth-chosen]"), chosen, boxes.length);
}

// Names the choice: the provided preset that has exactly the chosen permissions, or the number of them.
function syncPresetChoice(container) {
  const choice = container.querySelector("[data-preset-choice]");
  if (!choice) { return; }
  const chosen = Array.from(container.querySelectorAll(SCOPE_BOXES)).filter((box) => box.checked).map(scopeTokenOf);
  const same = Array.from(container.querySelectorAll("[data-scope-preset-scopes]")).find((button) => {
    const scopes = tokensOf(button.dataset.scopePresetScopes);
    return scopes.size === chosen.length && chosen.every((token) => scopes.has(token));
  });
  const text = same ? same.dataset.scopePresetName
    : chosen.length === 0 ? choice.dataset.none
      : (choice.dataset.customPattern || "{0}").replace("{0}", String(chosen.length));
  // the line is announced when it changes: the same text is not written again
  if (choice.textContent !== text) { choice.textContent = text; }
}

// Shows the warnings of the rule publish and rule propose scopes while one of them is chosen in the container.
function syncSensitiveRuleWarnings(container) {
  const hasPublish = Boolean(
    container.querySelector('input[type="checkbox"][name="scopes"][value="rule_publish"]:checked')
    || container.querySelector('input[type="checkbox"][name="projectScopes"][value$=":rule_publish"]:checked')
  );
  const hasPropose = Boolean(
    container.querySelector('input[type="checkbox"][name="scopes"][value="rule_propose"]:checked')
    || container.querySelector('input[type="checkbox"][name="projectScopes"][value$=":rule_propose"]:checked')
  );
  container.querySelectorAll("[data-rule-publish-warning]").forEach((el) => { el.hidden = !hasPublish; });
  container.querySelectorAll("[data-rule-propose-warning]").forEach((el) => { el.hidden = !hasPropose; });
}

/** Brings the group checkboxes, the name of the choice, the warnings, the counts and the matrix summary in step with the scopes. */
export function syncScopeSelection(form) {
  form.querySelectorAll("[data-scope-group]").forEach((group) => {
    const members = scopeGroupMembers(form, group);
    // a group without members is not checked: every() of nothing would say it is
    const allChecked = members.length > 0 && members.every((member) => member.checked);
    group.checked = allChecked;
    group.indeterminate = !allChecked && members.some((member) => member.checked);
  });
  syncPresetChoice(form);
  syncSensitiveRuleWarnings(form.closest("form") || form);
  if (form.classList.contains("oauth-project-scopes")) { syncOAuthProjectChosen(form); }
  if (form.hasAttribute("data-scope-matrix")) { syncMatrix(form); }
}

/** Checks exactly the scopes of {@code csv} in {@code form} and syncs it. */
export function checkScopes(form, csv) {
  const scopeSet = tokensOf(csv);
  form.querySelectorAll(SCOPE_BOXES).forEach((box) => { box.checked = scopeSet.has(scopeTokenOf(box)); });
  syncScopeSelection(form);
}

// A provided preset carries its scopes; "all" checks every scope of the form, and "none" carries no scopes.
function applyProvidedPreset(presetBtn) {
  const container = presetBtn.closest(SCOPE_CONTAINER);
  if (!container) { return; }
  if (presetBtn.dataset.scopePreset === "all") {
    container.querySelectorAll(SCOPE_BOXES).forEach((box) => { box.checked = true; });
    syncScopeSelection(container);
  } else {
    checkScopes(container, presetBtn.dataset.scopePresetScopes);
  }
  markDirty(container);
}

function applyCustomPreset(customPresetBtn) {
  const container = customPresetBtn.closest(SCOPE_CONTAINER);
  if (!container) { return; }
  const expiryTargetId = customPresetBtn.dataset.customPresetExpiryTarget;
  const expiryDaysRaw = customPresetBtn.dataset.customPresetExpiryDays;
  if (expiryTargetId && expiryDaysRaw) {
    const days = Number(expiryDaysRaw);
    const expiryInput = document.getElementById(expiryTargetId);
    if (expiryInput && Number.isFinite(days) && days > 0) {
      expiryInput.value = isoDaysFromNow(days);
    }
  }
  checkScopes(container, customPresetBtn.dataset.customPresetScopes);
  markDirty(container);
  const presetName = customPresetBtn.dataset.customPresetName || "";
  const applied = message("presetApplied", "");
  if (presetName && applied) {
    showToast(applied.replace("{0}", presetName));
  }
}

// Opens the preset editor over the grant dialog (which stays open, so its unsaved edits are kept) with its checked scopes.
function saveAsPreset(saveAsPresetBtn) {
  const sourceFormId = saveAsPresetBtn.dataset.saveAsPreset;
  const sourceForm = sourceFormId ? document.getElementById(sourceFormId) : saveAsPresetBtn.closest("form");
  if (!sourceForm || !document.getElementById("modal-preset-editor")) { return; }
  const checkedTokens = Array.from(sourceForm.querySelectorAll('input[type="checkbox"][name="scopes"]:checked'))
    .map((box) => box.value);
  openWith("modal-preset-editor",
    { presetMode: "add", presetScopes: checkedTokens.join(","), keepParent: "true" }, saveAsPresetBtn);
}

function undoMatrix(undoBtn) {
  const form = undoBtn.closest("[data-scope-matrix]");
  if (!form) { return; }
  checkScopes(form, form.dataset.initialScopes);
}

// Expiry quick presets (an instant N days ahead, or none) and the default expiry days of a preset.
function applyExpiryPreset(event) {
  const daysBtn = event.target.closest("[data-preset-days-target]");
  if (daysBtn) {
    const input = document.getElementById(daysBtn.dataset.presetDaysTarget);
    if (input) {
      input.value = daysBtn.dataset.presetDays || "";
      input.dispatchEvent(new Event("change", { bubbles: true }));
      input.focus();
    }
    return;
  }
  const btn = event.target.closest("[data-expiry-target]");
  if (!btn) { return; }
  const input = document.getElementById(btn.dataset.expiryTarget);
  if (!input) { return; }
  const days = Number(btn.dataset.expiryDays);
  input.value = !Number.isFinite(days) || days <= 0 ? "" : isoDaysFromNow(days);
  input.dispatchEvent(new Event("change", { bubbles: true }));
  input.focus();
}

/** Connects the expiry presets and the scope pickers of the page. */
export function connectScopes(signal) {
  document.addEventListener("click", applyExpiryPreset, { signal });
  document.querySelectorAll(SCOPE_CONTAINER).forEach((form) => {
    syncScopeSelection(form);
    form.addEventListener("change", (event) => {
      const changed = event.target;
      if (changed.hasAttribute("data-scope-group")) {
        scopeGroupMembers(form, changed).forEach((box) => { box.checked = changed.checked; });
      }
      syncScopeSelection(form);
    }, { signal });
    // the expiry and the note of the matrix tell at once that there is something to save
    if (form.hasAttribute("data-scope-matrix")) { form.addEventListener("input", () => syncMatrix(form), { signal }); }
  });
  document.addEventListener("click", (event) => {
    const presetBtn = event.target.closest("[data-scope-preset]");
    if (presetBtn) { applyProvidedPreset(presetBtn); return; }
    const customPresetBtn = event.target.closest("[data-custom-preset-scopes]");
    if (customPresetBtn) { applyCustomPreset(customPresetBtn); return; }
    const saveAsPresetBtn = event.target.closest("[data-save-as-preset]");
    if (saveAsPresetBtn) { saveAsPreset(saveAsPresetBtn); return; }
    const undoBtn = event.target.closest("[data-scope-reset]");
    if (undoBtn) { undoMatrix(undoBtn); }
  }, { signal });
}
