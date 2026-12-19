// SPDX-License-Identifier: AGPL-3.0-or-later

// The attributes of a project in its edit dialog (modal-project-edit): the dialog takes the stored values from the trigger's
// data-attrs (JSON: name -> values, and "<name>.main" -> main code); an attribute without stored values shows its default.
// Attributes shown only while a flag is on (data-show-when), and the work rules enforcement with its guard.

import { setField } from "./dom.js";
import { onModalOpen } from "./modal.js";

// The project attributes of a JSON text: its object, or undefined (logged) when the text is no JSON or no object.
function attributesObject(attrsJson) {
  let parsed;
  try {
    parsed = JSON.parse(attrsJson);
  } catch (err) {
    if (err instanceof SyntaxError) {
      console.error("Failed to parse project attributes JSON", err);
      return undefined;
    }
    throw err;
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    console.error("Expected JSON object for project attributes");
    return undefined;
  }
  return parsed;
}

// Stored attributes that cannot be read must not be replaced by defaults: the dialog says so and cannot be sent.
function lockForUnreadableAttributes(dialog, submitBtn) {
  const body = dialog.querySelector(".modal-body");
  if (body) {
    const alertEl = document.createElement("p");
    alertEl.className = "alert alert-danger";
    alertEl.setAttribute("role", "alert");
    alertEl.dataset.attrsParseError = "true";
    alertEl.textContent = document.getElementById("navigation-status")?.dataset.loadFailed
      || "Could not load project attributes.";
    body.prepend(alertEl);
  }
  if (submitBtn) {
    submitBtn.disabled = true;
    submitBtn.dataset.attrsLocked = "true";
  }
}

function fillProjectAttributes(dialog, attrsJson) {
  dialog.querySelector("[data-attrs-parse-error]")?.remove();
  const submitBtn = dialog.querySelector('button[type="submit"]');
  if (submitBtn && submitBtn.dataset.attrsLocked === "true") {
    submitBtn.disabled = false;
    delete submitBtn.dataset.attrsLocked;
  }
  let values = {};
  if (attrsJson) {
    const parsed = attributesObject(attrsJson);
    if (parsed === undefined) {
      lockForUnreadableAttributes(dialog, submitBtn);
      return;
    }
    values = parsed;
  }
  dialog.querySelectorAll("[data-attr-name]").forEach((field) => {
    const name = field.dataset.attrName;
    const fallback = field.dataset.attrDefault ? [field.dataset.attrDefault] : [];
    const list = Array.isArray(values[name]) ? values[name] : fallback;
    field.querySelectorAll("input[type=checkbox]").forEach((box) => { box.checked = list.includes(box.value); });
    field.querySelectorAll("select:not([data-attr-main]), input:not([type=checkbox]):not([type=hidden])").forEach((input) => {
      if (input.tagName === "SELECT" && input.hasAttribute("data-attr-flag")) {
        input.value = list.includes("Y") ? "Y" : "N";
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
  const checkOption = select.querySelector("option[value='CHECK']");
  if (checkOption) {
    checkOption.disabled = !verifyRequired;
    if (!verifyRequired && select.value === "CHECK") { select.value = "NONE"; }
  }
  const guard = info.querySelector("[data-rules-check-guard]");
  if (guard) { guard.hidden = verifyRequired; }
  const summary = info.querySelector("[data-rules-enforce-summary]");
  if (summary && info.dataset.msgPattern) {
    summary.textContent = info.dataset.msgPattern
      .replace("{0}", info.dataset.minHook || "17.0.0")
      .replace("{1}", unacked);
  }
  info.hidden = select.value !== "ACK" && select.value !== "CHECK" && verifyRequired;
}

// An attribute shown only while a flag is on (data-show-when) is hidden while that flag is off.
function syncProjectAttributes(root) {
  root.querySelectorAll("[data-project-attributes]").forEach((set) => {
    set.querySelectorAll("[data-show-when]").forEach((field) => {
      const flag = set.querySelector("[data-attr-name='" + field.dataset.showWhen + "'] [data-attr-flag]");
      field.hidden = flag ? flag.value !== "Y" : false;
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
  const error = dialog.querySelector("[data-project-edit-error]");
  if (error) { error.hidden = true; }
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
      if (flag && flag.value !== "Y") { flag.value = "Y"; }
    }
    syncProjectAttributes(set.parentElement || set);
  }, { signal });
  syncProjectAttributes(document);
}
