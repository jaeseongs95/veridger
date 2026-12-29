// SPDX-License-Identifier: AGPL-3.0-or-later

// The attributes of a project in its edit dialog (modal-project-edit): the dialog takes the stored values from the trigger's
// data-attrs (JSON: name -> values, and "<name>.main" -> main code); an attribute without stored values shows its default.
// Attributes shown only while a flag is on (data-show-when), and the work rules enforcement with its guard.

import { RULES_ENFORCEMENT, SWITCH } from "./states.js";
import { parseJsonObject, setField } from "./dom.js";
import { onModalOpen, setUnreadable } from "./modal.js";

// Stored attributes that cannot be read must not be replaced by defaults: the dialog says so and cannot be sent, and its
// fields are empty instead of showing the values of the project opened before.
function fillProjectAttributes(dialog, attrsJson) {
  const parsed = parseJsonObject(attrsJson, "the attributes of a project");
  setUnreadable(dialog, !parsed.ok);
  const values = parsed.ok ? parsed.value : {};
  dialog.querySelectorAll("[data-attr-name]").forEach((field) => {
    const name = field.dataset.attrName;
    const fallback = parsed.ok && field.dataset.attrDefault ? [field.dataset.attrDefault] : [];
    const list = Array.isArray(values[name]) ? values[name] : fallback;
    field.querySelectorAll("input[type=checkbox]").forEach((box) => { box.checked = list.includes(box.value); });
    field.querySelectorAll("select:not([data-attr-main]), input:not([type=checkbox]):not([type=hidden])").forEach((input) => {
      if (parsed.ok && input.tagName === "SELECT" && input.hasAttribute("data-attr-flag")) {
        input.value = list.includes(SWITCH.ON) ? SWITCH.ON : SWITCH.OFF;
      } else {
        input.value = list.length > 0 ? list[0] : "";
      }
    });
    const main = field.querySelector("[data-attr-main]");
    if (main) { main.value = values[name + ".main"] || ""; }
  });
  syncProjectAttributes(dialog);
}

function syncRulesEnforceInfo(set) {
  const field = set.querySelector("[data-attr-name='rules_enforce']");
  if (!field) { return; }
  const select = field.querySelector("select");
  const info = field.querySelector("[data-rules-enforce-info]");
  if (!select || !info) { return; }
  const dialog = set.closest("dialog");
  const verifyRequired = !dialog || dialog.dataset.verifyRequired !== "false";
  const unacked = (dialog && dialog.dataset.unackedCount) || "0";
  const checkOption = select.querySelector(`option[value='${RULES_ENFORCEMENT.CHECK}']`);
  if (checkOption) {
    checkOption.disabled = !verifyRequired;
    if (!verifyRequired && select.value === RULES_ENFORCEMENT.CHECK) { select.value = RULES_ENFORCEMENT.NONE; }
  }
  const guard = info.querySelector("[data-rules-check-guard]");
  if (guard) { guard.hidden = verifyRequired; }
  const summary = info.querySelector("[data-rules-enforce-summary]");
  // without the version of the page the sentence that the server wrote stays
  const minHook = info.dataset.minHook?.trim();
  if (summary && info.dataset.msgPattern && minHook) {
    summary.textContent = info.dataset.msgPattern
      .replace("{0}", minHook)
      .replace("{1}", unacked);
  }
  info.hidden = select.value !== RULES_ENFORCEMENT.ACK && select.value !== RULES_ENFORCEMENT.CHECK && verifyRequired;
}

// An attribute shown only while a flag is on (data-show-when) is hidden while that flag is off.
function syncProjectAttributes(root) {
  root.querySelectorAll("[data-project-attributes]").forEach((set) => {
    set.querySelectorAll("[data-show-when]").forEach((field) => {
      const flag = set.querySelector(`[data-attr-name="${CSS.escape(field.dataset.showWhen)}"] [data-attr-flag]`);
      field.hidden = flag ? flag.value !== SWITCH.ON : false;
    });
    syncRulesEnforceInfo(set);
  });
}

onModalOpen("modal-project-edit", (trigger, dialog) => {
  setField("edit-project", trigger.dataset.project);
  setField("edit-project-version", trigger.dataset.version);
  setField("edit-project-name", trigger.dataset.name);
  setField("edit-project-description", trigger.dataset.description);
  setField("edit-project-active", trigger.dataset.active || "true");
  dialog.dataset.verifyRequired = trigger.dataset.verifyRequired || "true";
  dialog.dataset.unackedCount = trigger.dataset.unackedCount || "0";
  fillProjectAttributes(dialog, trigger.dataset.attrs);
});

/** Keeps the dependent attributes of every attribute set of the page in step with the flags they depend on. */
export function connectProjectAttributes(signal) {
  document.addEventListener("change", (event) => {
    const target = event.target;
    if (!(target instanceof Element)) { return; }
    const set = target.closest("[data-project-attributes]");
    if (!set) { return; }
    // A kind whose code suggests test cases turns them on when it is checked (the owner can still turn them off).
    if (target.matches("input[type=checkbox][data-suggest-tests='true']") && target.checked) {
      const flag = set.querySelector("[data-attr-name='test_cases'] [data-attr-flag]");
      if (flag) { flag.value = SWITCH.ON; }
    }
    syncProjectAttributes(set.parentElement || set);
  }, { signal });
  syncProjectAttributes(document);
}
